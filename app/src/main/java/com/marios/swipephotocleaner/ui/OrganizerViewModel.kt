package com.marios.swipephotocleaner.ui

import android.app.Application
import android.app.PendingIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.SortKey
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.ConsentRow
import com.marios.swipephotocleaner.data.AppDatabase
import com.marios.swipephotocleaner.data.ExcludedFolder
import com.marios.swipephotocleaner.data.asFolderRules
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.KeepReview
import com.marios.swipephotocleaner.data.MediaCatalog
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.MediaOperations
import com.marios.swipephotocleaner.data.SortProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

data class GallerySnapshot(val permissionRevision: Int, val photos: List<GalleryPhoto>)

class OrganizerViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = AppDatabase.get(application).dao()
    // Only the non-authoritative UI scope lives in preferences. Queue, Keep,
    // and all progress/Undo transactions continue to use Room.
    private val scopes = application.getSharedPreferences("sort_scopes", android.content.Context.MODE_PRIVATE)

    fun sortScope(mode: String): SortScope = SortScope(
        scopes.getStringSet("$mode:folders", emptySet()).orEmpty().toSet(),
        SortRange.entries.firstOrNull { it.name == scopes.getString("$mode:range", null) } ?: SortRange.ALL
    )

    fun saveSortScope(mode: String, scope: SortScope) {
        scopes.edit().putStringSet("$mode:folders", scope.folders.toSet())
            .putString("$mode:range", scope.range.name).apply()
        invalidateUndoForOtherMode(scope.cursorKey(mode))
    }
    private val catalog = MediaCatalog(application)
    private val operations = MediaOperations(application, dao)
    private val progressLock = Mutex() // preserve cursor order across browsing and swipes
    private val queueLock = Mutex() // serialize review edits and Android-approved media execution
    private val _working = MutableStateFlow(false)
    val working = _working.asStateFlow()

    // Null means Room has not emitted its initial authoritative list. An empty
    // list is real data, and must not be used as a loading sentinel in restored routes.
    val pairs = dao.observePairs().stateIn<List<FolderPair>?>(viewModelScope, SharingStarted.Eagerly, null)
    val pending = dao.observePending().stateIn<List<PendingDecision>?>(viewModelScope, SharingStarted.Eagerly, null)
    val exclusions = dao.observeExclusions().stateIn<List<ExcludedFolder>?>(viewModelScope, SharingStarted.Eagerly, null)
    val kept = dao.observeKept().stateIn<List<KeepReview>?>(viewModelScope, SharingStarted.Eagerly, null)

    // A retained ViewModel survives Activity recreation without stuffing a
    // potentially large Select all list into the Android saved-state Bundle.
    // Native consent's bounded URI list is separately saved by the Activity.
    val reviewSelection = mutableStateOf<Set<String>>(emptySet())

    private var galleryRefresh: Job? = null
    private val refreshGeneration = AtomicLong(0L) // suppress stale out-of-order gallery refreshes
    // Activity recreation can retain this ViewModel. Reserve a different
    // revision for every new composition/session, resume or permission result.
    private val permissionSequence = AtomicInteger(0)
    private var activePermissionRevision: Int = -1
    private val _gallerySnapshot = MutableStateFlow(GallerySnapshot(-1, emptyList()))
    val gallerySnapshot = _gallerySnapshot.asStateFlow()

    fun nextPermissionRevision(): Int = permissionSequence.incrementAndGet()

    /** Revoke the UI's gallery snapshot synchronously, without touching Room queue rows. */
    fun invalidatePhotos(permissionRevision: Int) {
        if (permissionRevision <= 0 || permissionRevision != permissionSequence.get()) return
        activePermissionRevision = permissionRevision
        refreshGeneration.incrementAndGet()
        galleryRefresh?.cancel()
        _gallerySnapshot.value = GallerySnapshot(-1, emptyList())
    }

    fun isGalleryPhotoCurrent(photo: GalleryPhoto, permissionRevision: Int): Boolean {
        val snapshot = _gallerySnapshot.value
        return permissionRevision > 0 && permissionRevision == permissionSequence.get() &&
            permissionRevision == activePermissionRevision &&
            snapshot.permissionRevision == permissionRevision && photo in snapshot.photos
    }

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    private val _undoAvailable = MutableStateFlow(false)
    val undoAvailable = _undoAvailable.asStateFlow()

    private data class LastDecision(
        val modeKey: String,
        val uri: String,
        val wasKeep: Boolean,
        val previous: SortProgress,
        val committed: SortProgress
    )
    private var undoState: LastDecision? = null

    fun refreshPhotos(permissionRevision: Int = activePermissionRevision) {
        if (permissionRevision <= 0 || permissionRevision != permissionSequence.get()) return
        if (permissionRevision != activePermissionRevision) invalidatePhotos(permissionRevision)
        val generation = refreshGeneration.incrementAndGet()
        galleryRefresh?.cancel()
        galleryRefresh = viewModelScope.launch {
            try {
                val gallery = catalog.loadPhotos()
                if (generation != refreshGeneration.get() ||
                    permissionRevision != permissionSequence.get()) return@launch
                _gallerySnapshot.value = GallerySnapshot(permissionRevision, gallery)
                // Reconciliation must not turn a revoked provider into an empty gallery.
                viewModelScope.launch {
                    try {
                        // Reconciliation must not resurrect a decision concurrently
                        // removed through Undo, Review or a system-approved batch.
                        queueLock.withLock { operations.reconcileInterrupted() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        _message.value = "Unable to reconcile pending photos: " +
                            (failure.message ?: "access error")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == refreshGeneration.get()) {
                    // Failed provider reads must never leave old gallery content
                    // actionable. Room pending decisions remain durable.
                    _gallerySnapshot.value = GallerySnapshot(-1, emptyList())
                    _message.value = "Unable to read gallery: " +
                        (failure.message ?: "access error")
                }
            }
        }
    }

    fun savePair(
        id: Long,
        leftRaw: String,
        rightRaw: String,
        showLeft: Boolean,
        showRight: Boolean,
        name: String?,
        onSaved: () -> Unit
    ) {
        val left = FolderRules.normalize(leftRaw)
        val right = FolderRules.normalize(rightRaw)
        if (left == null || right == null || FolderRules.sameDirectory(left, right)) {
            _message.value = "Choose two distinct valid destination folders."
            return
        }
        viewModelScope.launch {
            try {
                val excluded = dao.allExclusions().asFolderRules()
                val saved = dao.savePairWithOrder(
                    FolderPair(
                        id = id,
                        leftPath = left,
                        rightPath = right,
                        showLeftSource = showLeft && !FolderRules.isExcluded(left, excluded),
                        showRightSource = showRight && !FolderRules.isExcluded(right, excluded),
                        name = name?.trim()?.takeIf { it.isNotEmpty() }
                    )
                )
                if (saved == null) report("This pair no longer exists.") else onSaved()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not save pair: " + (failure.message ?: "Unknown error"))
            }
        }
    }

    fun reorderPairs(ids: List<Long>, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = try {
                dao.reorderPairs(ids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                false
            }
            if (!saved) report("Pair ordering changed. Try again.")
            onResult(saved)
        }
    }

    fun setFolderExcluded(path: String, excluded: Boolean) {
        val normalized = FolderRules.normalize(path)
        if (normalized == null) {
            _message.value = "Choose a valid folder."
            return
        }
        viewModelScope.launch {
            try {
                dao.setFolderExcluded(normalized, excluded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not update folder exclusion. Try again.")
            }
        }
    }

    suspend fun progress(modeKey: String): SortKey? = progressLock.withLock {
        dao.progressFor(modeKey)?.let { SortKey(it.anchorCaptureMs, it.anchorId, it.anchorVolume) }
    }

    fun saveProgress(modeKey: String, cursor: SortKey) {
        // Browsing is not an undoable decision; invalidate a stale swipe Undo.
        if (undoState?.modeKey == modeKey) {
            undoState = null
            _undoAvailable.value = false
        }
        viewModelScope.launch {
            progressLock.withLock {
                dao.saveProgress(SortProgress(modeKey, cursor.captureMs, cursor.id, cursor.volume))
            }
        }
    }

    fun invalidateUndoForOtherMode(modeKey: String) {
        if (undoState != null && undoState?.modeKey != modeKey) {
            undoState = null
            _undoAvailable.value = false
        }
    }

    /**
     * Queue only. A swipe never changes a file on disk.
     * For Keep/Trash, right = reviewed Keep and left = pending system trash.
     */
    fun decide(
        photo: GalleryPhoto,
        destination: String?,
        isKeepTrash: Boolean,
        right: Boolean,
        modeKey: String,
        nextCursor: SortKey,
        permissionRevision: Int,
        onResult: (Boolean) -> Unit
    ) {
        if (!isGalleryPhotoCurrent(photo, permissionRevision)) {
            _message.value = "Gallery access or photo information changed. Review the photo again."
            onResult(false)
            return
        }
        if (!isKeepTrash && (destination == null || FolderRules.sameDirectory(photo.path, destination))) {
            _message.value = "This photo is already in that destination."
            onResult(false)
            return
        }
        viewModelScope.launch {
            val accepted = try {
                queueLock.withLock {
                    progressLock.withLock progress@{
                    // The queue/progress mutexes may have suspended this action.
                    // Recheck the exact snapshot immediately before the transaction.
                    if (!isGalleryPhotoCurrent(photo, permissionRevision)) {
                        _message.value = "Gallery access or photo information changed. Review the photo again."
                        return@progress false
                    }
                    val progress = SortProgress(modeKey, nextCursor.captureMs, nextCursor.id, nextCursor.volume)
                    if (isKeepTrash && right) {
                        dao.keepAndAdvance(KeepReview(photo.uri.toString()), progress)
                    } else {
                        dao.queueAndAdvance(
                            PendingDecision(
                                photoUri = photo.uri.toString(),
                                destinationPath = if (isKeepTrash) null else destination,
                                target = if (isKeepTrash) "trash" else "folder",
                                originalPath = photo.path,
                                sourceVolume = photo.volume,
                                originalName = photo.name,
                                captureMs = photo.captureMs,
                                modifiedMs = photo.modifiedMs,
                                sourceSize = photo.size
                            ),
                            progress
                        )
                    }
                    }
                }
            } catch (failure: Exception) {
                _message.value = "Could not save decision: " + (failure.message ?: "unknown error")
                false
            }
            if (accepted) {
                undoState = LastDecision(
                    modeKey = modeKey,
                    uri = photo.uri.toString(),
                    wasKeep = isKeepTrash && right,
                    previous = SortProgress(modeKey, photo.chronologicalMs, photo.id, photo.volume),
                    committed = SortProgress(modeKey, nextCursor.captureMs, nextCursor.id, nextCursor.volume)
                )
                _undoAvailable.value = true
            } else if (_message.value == null) {
                _message.value = "This photo already has a pending decision."
            }
            onResult(accepted)
        }
    }

    fun undoLast(modeKey: String, photoUri: String, onResult: (Boolean) -> Unit) {
        val action = undoState
        if (action == null || action.modeKey != modeKey || action.uri != photoUri) {
            _message.value = "Undo is no longer available for this photo."
            onResult(false)
            return
        }
        viewModelScope.launch {
            val succeeded = try {
                queueLock.withLock {
                    if (_working.value) {
                        _message.value = "Wait for the current media operation to finish."
                        false
                    } else {
                        progressLock.withLock {
                            dao.undoAndRestore(
                                action.uri,
                                action.wasKeep,
                                action.previous,
                                action.committed
                            )
                        }
                    }
                }
            } catch (failure: Exception) {
                _message.value = "Undo failed: " + (failure.message ?: "unknown error")
                false
            }
            if (succeeded) {
                undoState = null
                _undoAvailable.value = false
            } else if (_message.value == null) {
                _message.value = "Decision is no longer safely reversible. Inspect its pending state."
            }
            onResult(succeeded)
        }
    }

    fun changeDestinations(uris: Set<String>, pathRaw: String) {
        val path = FolderRules.normalize(pathRaw)
        if (path == null) {
            _message.value = "Choose a valid destination."
            return
        }
        viewModelScope.launch {
            queueLock.withLock {
                if (_working.value) {
                    _message.value = "Wait for the current media operation to finish."
                    return@withLock
                }
                dao.allPending().filter { it.photoUri in uris }.forEach { entry ->
                    if (entry.operationState == "in_flight") {
                        _message.value = "Unverified operations cannot change destination; reconcile them first."
                    } else if (FolderRules.sameDirectory(entry.originalPath, path)) {
                        _message.value = "A selected photo is already in that destination."
                    } else {
                        dao.savePending(entry.copy(
                            target = "folder",
                            destinationPath = path,
                            expectedName = null,
                            expectedSha256 = null,
                            operationState = "pending",
                            errorMessage = null
                        ))
                    }
                }
            }
        }
    }

    fun removeDecisions(uris: Set<String>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            queueLock.withLock {
                if (_working.value) {
                    _message.value = "Wait for the current media operation to finish."
                    return@withLock
                }
                val unsafe = dao.allPending().filter { it.photoUri in uris && it.operationState == "in_flight" }
                    .map { it.photoUri }.toSet()
                if (unsafe.isNotEmpty()) _message.value = "Unverified operations remain pending and cannot be removed."
                val removable = uris - unsafe
                if (removable.isNotEmpty()) dao.removePending(removable.toList())
                if (undoState?.uri in removable) {
                    undoState = null
                    _undoAvailable.value = false
                }
            }
        }
    }

    suspend fun selectedPending(uris: Set<String>): List<PendingDecision> =
        pending.value.orEmpty().filter { it.photoUri in uris }

    suspend fun savePendingChange(item: PendingDecision) = dao.savePending(item)
    suspend fun removeCompleted(uris: List<String>) = if (uris.isNotEmpty()) dao.removePending(uris) else Unit

    suspend fun prepareTrashConsent(uris: Set<String>): PendingIntent? {
        if (uris.isEmpty() || _working.value) return null
        _working.value = true
        try {
            return queueLock.withLock {
                val queue = dao.allPending().filter { it.photoUri in uris }
                val unchanged = ConsentBatch.isUnchanged(uris, true, null,
                    queue.map { ConsentRow(it.photoUri, it.target, it.destinationPath, it.operationState) })
                if (!unchanged || !ConsentBatch.isWithinLimit(queue.size)) {
                    error("Trash selection changed or exceeds the Android batch limit.")
                }
                operations.prepareTrashRequest(queue)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _message.value = "Trash not requested; all selected photos remain pending. " +
                (error.message ?: "Photo access changed.") +
                " Remove and requeue changed photos, or restore photo access before retrying."
            return null
        } finally {
            _working.value = false
        }
    }

    fun executeApproved(uris: Set<String>, isTrash: Boolean, approvedDestination: String?) {
        if (uris.isEmpty() || _working.value) return
        // Set synchronously: another consent result cannot start an overlapping batch.
        _working.value = true
        viewModelScope.launch {
            try {
                val outcome = queueLock.withLock {
                    // The Android dialog authorizes URIs; user-facing confirmation also
                    // authorized a specific operation and folder. Recheck all three.
                    val queue = dao.allPending().filter { it.photoUri in uris }
                    val unchanged = ConsentBatch.isUnchanged(uris, isTrash, approvedDestination,
                        queue.map { ConsentRow(it.photoUri, it.target, it.destinationPath, it.operationState) })
                    if (!unchanged) {
                        _message.value = "Pending selection changed during Android confirmation. Review it again."
                        return@withLock null
                    }
                    operations.executeAfterConsent(queue, isTrash)
                }
                if (outcome != null) {
                    _message.value = "Completed " + outcome.completed + " of " + outcome.total +
                        ". " + (outcome.total - outcome.completed) + " remain pending." +
                        (outcome.lastError?.let { " " + it } ?: "")
                    refreshPhotos()
                }
            } catch (error: Exception) {
                _message.value = "Operation interrupted; queue retained: " + (error.message ?: "Unknown error")
            } finally {
                _working.value = false
            }
        }
    }

    fun report(message: String) { _message.value = message }
    fun clearMessage() { _message.value = null }
}
