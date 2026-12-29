package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import com.marios.swipephotocleaner.data.hasQueueIdentity
import android.app.Application
import android.app.Activity
import com.marios.swipephotocleaner.data.RepairBatchKind
import com.marios.swipephotocleaner.data.RepairBatchProgress
import android.app.PendingIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.SortKey
import com.marios.swipephotocleaner.core.SortCursor
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.SortOrder
import com.marios.swipephotocleaner.data.sortKey
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.MediaTypeFilter
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.ConsentRow
import com.marios.swipephotocleaner.data.AppDatabase
import com.marios.swipephotocleaner.data.OrganizerConfig
import com.marios.swipephotocleaner.data.ExcludedFolder
import com.marios.swipephotocleaner.data.asFolderRules
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.LocalUndoResult
import com.marios.swipephotocleaner.data.decisionIdentity
import com.marios.swipephotocleaner.data.decisionFingerprint
import com.marios.swipephotocleaner.data.hasDecisionIdentity
import com.marios.swipephotocleaner.data.matches
import com.marios.swipephotocleaner.data.matchesSource
import com.marios.swipephotocleaner.data.MediaCatalog
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.mediaKindForUri
import com.marios.swipephotocleaner.data.mediaReadAccess
import com.marios.swipephotocleaner.data.sortGallery
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.MediaOperations
import com.marios.swipephotocleaner.data.SortProgress
import com.marios.swipephotocleaner.data.preservesOtherCopies
import com.marios.swipephotocleaner.data.notifiedOperation
import com.marios.swipephotocleaner.data.localOperationResult
import com.marios.swipephotocleaner.data.OperationNotification
import com.marios.swipephotocleaner.data.QueueEditResult
import com.marios.swipephotocleaner.data.MediaBatchRuntime
import com.marios.swipephotocleaner.data.RepairConsentCoordinator
import com.marios.swipephotocleaner.data.RepairDateConsentRequest
import com.marios.swipephotocleaner.data.RepairDateBatchResult
import com.marios.swipephotocleaner.data.RepairBurstBatchReview
import com.marios.swipephotocleaner.data.RepairBurstConsentRequest
import com.marios.swipephotocleaner.data.RepairBurstBatchResult
import com.marios.swipephotocleaner.data.RepairBurstReceipt
import com.marios.swipephotocleaner.data.RepairBurstStop
import com.marios.swipephotocleaner.data.RepairHistoryItem
import com.marios.swipephotocleaner.data.repairHistoryRows
import com.marios.swipephotocleaner.core.RepairExecutionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.marios.swipephotocleaner.data.reconcileInterruptedRepairs
import com.marios.swipephotocleaner.data.recheckInterruptedRepairOnRefresh
import com.marios.swipephotocleaner.core.IndexRefreshResult
import java.time.ZoneId
import com.marios.swipephotocleaner.data.recoverableRoomRows
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

data class GallerySnapshot(
    val permissionRevision: Int,
    val photos: List<GalleryPhoto>,
    val failed: Boolean = false,
    val batchRevision: Long = 0L,
    val photoFailed: Boolean = false,
    val videoFailed: Boolean = false
) {
    private val exactPhotos = photos.toHashSet()
    fun contains(photo: GalleryPhoto): Boolean = photo in exactPhotos
}

/** Separate collection reads cannot be treated as an authoritative absence
 * when they disagree on a shared per-volume MediaStore identity. */
internal fun mergeGallerySnapshot(
    permissionRevision: Int, batchRevision: Long,
    images: List<GalleryPhoto>, videos: List<GalleryPhoto>,
    photoAccess: MediaAccess, videoAccess: MediaAccess,
    photoFailed: Boolean, videoFailed: Boolean
): GallerySnapshot {
    val all = images + videos
    val seen = HashSet<Pair<String, Long>>(all.size)
    if (all.any { !seen.add(it.volume to it.id) }) {
        // A type conversion between the two queries can expose one physical
        // row twice. Withdraw the incoherent snapshot rather than classify
        // affected pending decisions as missing/removable. Retry is explicit.
        return GallerySnapshot(permissionRevision, emptyList(), failed = true,
            batchRevision = batchRevision, photoFailed = true, videoFailed = true)
    }
    val allFailed = (photoAccess == MediaAccess.DENIED || photoFailed) &&
        (videoAccess == MediaAccess.DENIED || videoFailed) && (photoFailed || videoFailed)
    return GallerySnapshot(permissionRevision, sortGallery(all), failed = allFailed,
        batchRevision = batchRevision, photoFailed = photoFailed, videoFailed = videoFailed)
}

class OrganizerViewModel(application: Application) : AndroidViewModel(application) {
    internal val compareSession = SimilaritySession(viewModelScope)
    internal val dateRepairSession = DateRepairSession(application, viewModelScope)
    internal val sortSimilarityRoute = SortSimilarityRoute()
    internal val configTransfer = ConfigTransferSession(application, viewModelScope)
    private var appearanceState by mutableStateOf(AppearancePreferences.read(application))
    val appearance: Appearance get() = appearanceState

    fun setAppearance(choice: Appearance) {
        AppearancePreferences.write(getApplication<Application>(), choice)
        appearanceState = choice
    }
    private val database = AppDatabase.get(application)
    private val dao = database.dao()
    private val repairCoordinator = RepairConsentCoordinator(application, dao, providerReindexEnabled = true)
    internal var repairUiBusy by mutableStateOf(false)
        private set
    private var datePreparationSequence = 0L
    internal var datePreparation by mutableStateOf<DateRepairPreparation?>(null)
        private set
    internal fun cancelDatePreparation(attemptId: Long) {
        datePreparation = datePreparation?.requestCancel(attemptId)
    }

    internal var burstUngroupOutcome by mutableStateOf<BurstUngroupUiOutcome?>(null)
        private set

    internal fun dismissBurstUngroupOutcome() { burstUngroupOutcome = null }

    internal var repairProgress by mutableStateOf<RepairBatchProgress?>(null)
        private set
    internal fun requestRepairStop(attemptId: String) {
        repairProgress = repairProgress?.requestStop(attemptId)
    }
    private fun repairStopRequested(attemptId: String): Boolean =
        repairProgress?.let { it.attemptId == attemptId && it.stopRequested } == true
    private fun canRequestRepairStop(attemptId: String): Boolean =
        repairProgress?.let { it.attemptId == attemptId && it.canStop } == true
    private fun recordRepairVerified(attemptId: String) {
        repairProgress = repairProgress?.recordVerified(attemptId)
    }
    private fun clearRepairProgress(attemptId: String?) {
        if (repairProgress?.attemptId == attemptId) repairProgress = null
    }
    // Only the non-authoritative UI scope lives in preferences. Queue, Keep,
    // and all progress/Undo transactions continue to use Room.
    private val scopes = application.getSharedPreferences("sort_scopes", android.content.Context.MODE_PRIVATE)
    private val _scopeSavingModes = MutableStateFlow<Set<String>>(emptySet())
    val scopeSavingModes = _scopeSavingModes.asStateFlow()
    private val _scopeRevision = MutableStateFlow(0L)
    val scopeRevision = _scopeRevision.asStateFlow()

    fun sortScope(mode: String): SortScope? = try {
        val savedRange = scopes.getString("$mode:range", null)
        val savedType = scopes.getString("$mode:mediaType", null)
        SortScope(
            scopes.getStringSet("$mode:folders", emptySet()).orEmpty().toSet(),
            if (savedRange == null) SortRange.ALL else SortRange.valueOf(savedRange),
            if (savedType == null) MediaTypeFilter.PHOTOS else MediaTypeFilter.valueOf(savedType),
            SortOrder.valueOf(scopes.getString("$mode:order", "NEWEST") ?: "NEWEST"),
            scopes.getLong("$mode:periodStart", Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE },
            scopes.getLong("$mode:periodEnd", Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE },
            scopes.getBoolean("$mode:includeSubfolders", false),
            scopes.getBoolean("$mode:noAlbumsSelected", false),
            scopes.getBoolean("$mode:allExcept", false)
        ).normalized()
    } catch (failure: Exception) {
        report("Could not read the saved source filter. Retry before sorting.")
        null
    }

    fun saveSortScope(mode: String, scope: SortScope, onResult: (Boolean) -> Unit) {
        if (mode in _scopeSavingModes.value) {
            onResult(false)
            return
        }
        _scopeSavingModes.update { it + mode }
        viewModelScope.launch {
            val previous = sortScope(mode)
            val saved = if (previous == null) false else try {
                withContext(Dispatchers.IO) {
                    fun persist(value: SortScope) = scopes.edit()
                        .putStringSet("$mode:folders", value.folders.toSet())
                        .putString("$mode:range", value.range.name)
                        .putString("$mode:mediaType", value.mediaType.name)
                        .putString("$mode:order", value.order.name)
                        .putLong("$mode:periodStart", value.periodStart ?: Long.MIN_VALUE)
                        .putLong("$mode:periodEnd", value.periodEnd ?: Long.MIN_VALUE)
                        .putBoolean("$mode:includeSubfolders", value.includeSubfolders)
                        .putBoolean("$mode:noAlbumsSelected", value.noAlbumsSelected)
                        .putBoolean("$mode:allExcept", value.allExcept).commit()
                    if (persist(scope.normalized())) true else {
                        // SharedPreferences changes memory even on disk failure.
                        // Restore the old filter best-effort and keep the UI unchanged.
                        persist(previous)
                        false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                false
            }
            if (!saved) report("Could not save the source filter. Try again.")
            else if (previous != scope.normalized()) sortSimilarityRoute.retire(mode)
            // A re-entered Sort must re-read the actual value even if saving failed.
            _scopeRevision.update { it + 1 }
            _scopeSavingModes.update { it - mode }
            onResult(saved)
        }
    }
    private val catalog = MediaCatalog(application)
    private val operations = MediaOperations(application, dao)
    private val progressLock = Mutex() // preserve cursor order across browsing and swipes
    private val queueLock = MediaBatchRuntime.queueLock // shared across Activity/service
    private val _working = MediaBatchRuntime.busy
    val working = _working.asStateFlow()
    internal val moveStop = MediaBatchRuntime.moveStop
    fun requestMoveStop(batchId: String) { MediaBatchRuntime.requestMoveStop(batchId) }
    val mediaRevision = MediaBatchRuntime.mediaRevision
    internal val indexCompletionPending = MediaBatchRuntime.indexCompletionPending
    private val _pairSaving = MutableStateFlow(false)
    val pairSaving = _pairSaving.asStateFlow()
    private val _reviewEditing = MutableStateFlow(false)
    val reviewEditing = _reviewEditing.asStateFlow()
    private val _storageFaults = MutableStateFlow<Set<String>>(emptySet())
    val storageFaults = _storageFaults.asStateFlow()

    // A failed Room collection must withdraw the stale list, not crash the
    // ViewModel or turn unknown data into a real, actionable empty queue.
    private fun <T> observeSafely(name: String, source: Flow<T>) =
        recoverableRoomRows(source, onFault = { failed ->
            _storageFaults.update { if (failed) it + name else it - name }
        }).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val decisions = observeSafely("decision snapshot", database.observeDecisionSnapshots())
    // Only Home's Start/Continue labels depend on these keys. Cursor reads
    // and Undo/decision writes still validate in Room under the existing locks.
    val progressKeys = observeSafely("sort progress", dao.observeProgressKeys().distinctUntilChanged())
    val pairs = observeSafely("pairs", dao.observePairs())
    val destinationAliases = observeSafely("destination aliases", dao.observeDestinationAliases())
    val exclusions = observeSafely("exclusions", dao.observeExclusions())
    val batchReceipts = observeSafely("batch receipt", dao.observeBatchReceipt())
    val operationHistory = observeSafely("operation history", dao.observeOperationHistory())
    // Read-only history is collected only while the dialog is visible.
    // Its query failure must not disable unrelated queue/gallery operations.
    val repairHistory = recoverableRoomRows(database.observeRepairHistory(), onFault = {})
    val repairRecoveryPending = observeSafely("repair journal",
        dao.observeUnresolvedRepairJournal().distinctUntilChanged())

    // A retained ViewModel survives Activity recreation without stuffing a
    // potentially large Select all list into the Android saved-state Bundle.
    // Native consent's bounded URI list is separately saved by the Activity.
    val reviewSelection = mutableStateOf<Map<String, String>>(emptyMap())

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
        return mediaKindForUri(photo.uri) == photo.kind &&
            mediaReadAccess(getApplication<Application>(), photo.kind) != MediaAccess.DENIED &&
            permissionRevision > 0 && permissionRevision == permissionSequence.get() &&
            permissionRevision == activePermissionRevision &&
            snapshot.permissionRevision == permissionRevision &&
            snapshot.batchRevision == MediaBatchRuntime.mediaRevision.value && snapshot.contains(photo)
    }

    /** Revalidate the provider as well as the active permission/batch snapshot.
     * A failure may be an external edit or a revoked read grant. Refresh only
     * the still-active revision; do not reactivate an older permission token. */
    private suspend fun verifyDecisionSource(photo: GalleryPhoto, revision: Int): Boolean {
        if (!isGalleryPhotoCurrent(photo, revision)) return false
        val current = try { catalog.matchesCurrent(photo) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        if (!current) refreshPhotos(revision)
        return current && isGalleryPhotoCurrent(photo, revision)
    }

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _successMessage = MutableStateFlow<String?>(null)
    val successMessage = _successMessage.asStateFlow()
    private var successTimeout: Job? = null
    // Only the last batch-owned failure may be retired by a newer successful
    // batch. Independent UI/recovery errors must not be cleared by success.
    private var batchFailureMessage: String? = null

    private fun reportSuccess(message: String) {
        successTimeout?.cancel()
        _successMessage.value = message
        successTimeout = viewModelScope.launch {
            delay(5_000)
            _successMessage.value = null
        }
    }

    fun clearSuccess() {
        successTimeout?.cancel()
        _successMessage.value = null
    }

    init {
        // Hidden Sort owners must not keep an obsolete pair or a newly
        // excluded input. A failed Room read is not an authoritative empty list.
        viewModelScope.launch {
            pairs.filterNotNull().collect { sortSimilarityRoute.reconcilePairs(it) }
        }
        viewModelScope.launch {
            exclusions.filterNotNull().collect { rows ->
                val rules = rows.asFolderRules()
                sortSimilarityRoute.invalidateUnavailable { FolderRules.isExcluded(it.path, rules) }
            }
        }
        OperationNotification.clearInterrupted(application)
        val initialResultId = MediaBatchRuntime.result.value?.id
        viewModelScope.launch {
            MediaBatchRuntime.result.filterNotNull().collect { result ->
                if (result.id == initialResultId) return@collect
                if (result.success) {
                    batchFailureMessage?.let { _message.compareAndSet(it, null) }
                    batchFailureMessage = null
                    reportSuccess(result.message)
                } else {
                    clearSuccess()
                    report(result.message)
                    batchFailureMessage = result.message
                }
                if (activePermissionRevision > 0) {
                    invalidatePhotos(activePermissionRevision)
                    refreshPhotos()
                }
            }
        }
        viewModelScope.launch {
            try {
                MediaBatchRuntime.markInterruptedIfIdle(dao)
                if (!reconcileInterruptedRepairs(application, dao))
                    report("A previous photo repair is unresolved. Photo changes are paused until it is verified.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("Unable to read the last operation status. Pending decisions are retained.")
            }
        }
    }

    fun dismissBatchReceipt(batchId: String) {
        viewModelScope.launch {
            try {
                queueLock.withLock {
                    val receipt = dao.lastBatchReceipt()
                    if (receipt?.batchId == batchId && receipt.status != "running") {
                        dao.clearBatchReceipt(batchId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("Unable to dismiss the last operation status. Try again.")
            }
        }
    }

    fun markConsentPending(uris: Set<String>) { MediaBatchRuntime.awaitingConsent.value = uris.toSet() }
    fun clearConsentPending() { MediaBatchRuntime.awaitingConsent.value = emptySet() }

    /** Ask once in the context of initiating an operation, not at app launch. */
    fun shouldPromptForOperationNotifications(): Boolean = try {
        val preferences = getApplication<Application>().getSharedPreferences(
            "operation_notifications", android.content.Context.MODE_PRIVATE)
        if (preferences.getBoolean("asked", false)) false
        else {
            preferences.edit().putBoolean("asked", true).apply()
            true
        }
    } catch (_: Exception) {
        false // Notification preferences must not block media operations.
    }

    private var userRefreshRevision: Int? = null
    fun markUserRefresh(revision: Int) { userRefreshRevision = revision }

    fun refreshPhotos(permissionRevision: Int = activePermissionRevision) {
        if (permissionRevision <= 0 || permissionRevision != permissionSequence.get()) return
        if (permissionRevision != activePermissionRevision) invalidatePhotos(permissionRevision)
        val generation = refreshGeneration.incrementAndGet()
        val batchRevision = MediaBatchRuntime.mediaRevision.value
        galleryRefresh?.cancel()
        val userInitiated = userRefreshRevision == permissionRevision
        userRefreshRevision = null
        galleryRefresh = viewModelScope.launch {
            notifiedOperation(getApplication<Application>(), "Refreshing gallery",
                { result: String -> result }, enabled = userInitiated) { notice ->
            try {
                val app = getApplication<Application>()
                val photoAccess = mediaReadAccess(app, MediaKind.PHOTO)
                val videoAccess = mediaReadAccess(app, MediaKind.VIDEO)
                // A query error in one authorized collection must not fabricate
                // an empty catalog or invalidate a readable different kind.
                suspend fun read(access: MediaAccess, loader: suspend () -> List<GalleryPhoto>): Pair<List<GalleryPhoto>, Boolean> {
                    if (access == MediaAccess.DENIED) return emptyList<GalleryPhoto>() to false
                    return try { loader() to false }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList<GalleryPhoto>() to true }
                }
                notice.progress("Reading photos")
                val (images, photoFailed) = read(photoAccess, catalog::loadPhotos)
                notice.progress("Reading videos")
                val (videos, videoFailed) = read(videoAccess, catalog::loadVideos)
                val readySnapshot = withContext(Dispatchers.Default) {
                    mergeGallerySnapshot(permissionRevision, batchRevision, images, videos,
                        photoAccess, videoAccess, photoFailed, videoFailed)
                }
                if (generation != refreshGeneration.get() ||
                    permissionRevision != permissionSequence.get() ||
                    batchRevision != MediaBatchRuntime.mediaRevision.value ||
                    photoAccess != mediaReadAccess(app, MediaKind.PHOTO) ||
                    videoAccess != mediaReadAccess(app, MediaKind.VIDEO)) return@notifiedOperation "Gallery changed · refresh superseded"
                // Retained read-only owners may be hidden. Withdraw only scans
                // whose exact input lost an item in an authoritative collection.
                fun missing(photo: GalleryPhoto): Boolean {
                    val readable = when (photo.kind) {
                        MediaKind.PHOTO -> photoAccess != MediaAccess.DENIED && !readySnapshot.photoFailed
                        MediaKind.VIDEO -> videoAccess != MediaAccess.DENIED && !readySnapshot.videoFailed
                    }
                    return readable && !readySnapshot.contains(photo)
                }
                compareSession.invalidateUnavailable(::missing)
                sortSimilarityRoute.invalidateUnavailable(::missing)
                dateRepairSession.invalidateUnavailable(::missing)
                _gallerySnapshot.value = readySnapshot
                // Reconciliation must not turn a revoked provider into an empty gallery.
                viewModelScope.launch {
                    try {
                        // A previous repair may have been fenced at startup
                        // because original access was unavailable. The existing
                        // explicit Refresh / Retry verification can re-observe
                        // that exact journal, but never retry a provider write.
                        // A normal resume/observer refresh cannot start this.
                        if (userInitiated && !readySnapshot.photoFailed && photoAccess == MediaAccess.FULL) {
                            fun recoveryCurrent(): Boolean =
                                generation == refreshGeneration.get() &&
                                    permissionRevision == permissionSequence.get() &&
                                    batchRevision == MediaBatchRuntime.mediaRevision.value &&
                                    !repairUiBusy && _storageFaults.value.isEmpty() &&
                                    mediaReadAccess(app, MediaKind.PHOTO) == MediaAccess.FULL &&
                                    app.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                                        android.content.pm.PackageManager.PERMISSION_GRANTED
                            val checked = recheckInterruptedRepairOnRefresh(app, dao, ::recoveryCurrent)
                            // A returned-index or rename check publishes its own process
                            // result and renews the catalog revision. Do not
                            // overwrite that result or schedule another recheck.
                            if (recoveryCurrent()) when (checked) {
                                true -> reportSuccess("No unresolved photo repair remains.")
                                false -> report("Previous photo repair remains unresolved. No new file changes requested.")
                                null -> Unit
                            }
                        }
                        // Reconciliation must not resurrect a decision concurrently
                        // removed through Undo, Review or a system-approved batch.
                        notifiedOperation(getApplication<Application>(), "Verifying pending media",
                            { verified: Boolean -> if (verified) "Verification finished · review pending for unresolved items" else "Verification deferred" },
                            enabled = userInitiated) {
                        queueLock.withLock {
                            // A returning Android trash dialog may already have
                            // changed MediaStore. Do not consume its exact rows
                            // before the approved callback can verify its batch.
                            if (!_working.value) {
                                operations.reconcileInterrupted { uri ->
                                    _working.value || uri in MediaBatchRuntime.awaitingConsent.value
                                }
                                true
                            } else false
                        }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        _message.value = "Unable to reconcile pending photos: " +
                            (failure.message ?: "access error")
                    }
                }
                if (readySnapshot.photoFailed || readySnapshot.videoFailed) "Gallery refreshed with unavailable media"
                else "${readySnapshot.photos.size} accessible items"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (generation == refreshGeneration.get()) {
                    // Failed provider reads must never leave old gallery content
                    // actionable. Room pending decisions remain durable.
                    _gallerySnapshot.value = GallerySnapshot(permissionRevision, emptyList(),
                        failed = true, batchRevision = batchRevision, photoFailed = true, videoFailed = true)
                    _message.value = "Unable to read gallery: " +
                        (failure.message ?: "access error")
                }
                "Gallery refresh failed"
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
        leftAlias: String?,
        rightAlias: String?,
        onSaved: () -> Unit
    ) {
        val resolved = FolderRules.resolveDestinations(leftRaw, rightRaw)
        if (resolved == null) {
            _message.value = "Choose one valid folder or two distinct valid folders."
            return
        }
        val (left, right) = resolved
        if (!OrganizerConfig.validPath(left) || !OrganizerConfig.validPath(right) ||
            !OrganizerConfig.validAliasDraft(leftAlias) || !OrganizerConfig.validAliasDraft(rightAlias)) {
            report("Folder paths must be at most 1024 characters and folder names at most 200.")
            return
        }
        val single = FolderRules.sameDirectory(left, right)
        val fromRight = single && leftRaw.isBlank()
        val leftSource = if (fromRight) showRight else showLeft
        val rightSource = if (single) leftSource else showRight
        val firstAlias = if (fromRight) rightAlias else leftAlias
        val secondAlias = if (single) null else rightAlias
        if (!_pairSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val excluded = dao.allExclusions().asFolderRules()
                val effectiveLeft = leftSource && !FolderRules.isExcluded(left, excluded)
                val effectiveRight = rightSource && !FolderRules.isExcluded(right, excluded)
                val saved = dao.savePairAndAliases(
                    FolderPair(
                        id = id,
                        leftPath = left,
                        rightPath = right,
                        showLeftSource = effectiveLeft,
                        showRightSource = effectiveRight
                    ), firstAlias, secondAlias
                )
                if (saved == null) report("This pair no longer exists.")
                else {
                    // Do not reveal a stale empty Home between the transaction and
                    // the Room observer publication. Never retry an already saved insert.
                    val observed = withTimeoutOrNull(5_000) {
                        pairs.filterNotNull().first { rows -> rows.any {
                            it.id == saved && it.leftPath == left && it.rightPath == right &&
                                it.showLeftSource == effectiveLeft && it.showRightSource == effectiveRight
                        } }
                    }
                    val aliasesObserved = withTimeoutOrNull(5_000) {
                        destinationAliases.filterNotNull().first { rows ->
                            val names = rows.associate { it.pathKey to it.name }
                            fun matches(path: String, draft: String?): Boolean {
                                if (draft == null) return true
                                val value = draft.trim().takeIf { it.isNotBlank() && it != path.trimEnd('/').substringAfterLast('/') }
                                return names[FolderRules.directoryKey(path)] == value
                            }
                            matches(left, firstAlias) && (single || matches(right, secondAlias))
                        }
                    }
                    if (observed == null || aliasesObserved == null) report("Pair saved. The list is still refreshing.")
                    onSaved()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not save pair: " + (failure.message ?: "Unknown error"))
            } finally {
                _pairSaving.value = false
            }
        }
    }

    fun removePair(pair: FolderPair, leftCount: Int, rightCount: Int, onRemoved: () -> Unit) {
        if (_working.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty() ||
            "pair:${pair.id}" in _scopeSavingModes.value || !_pairSaving.compareAndSet(false, true)) {
            report("Wait for the current operation to finish.")
            return
        }
        viewModelScope.launch {
            try {
                val removed = queueLock.withLock {
                    progressLock.withLock {
                        if (_working.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty() ||
                            "pair:${pair.id}" in _scopeSavingModes.value) false
                        else dao.removePairIfUnchanged(pair, leftCount, rightCount)
                    }
                }
                if (removed) {
                    sortSimilarityRoute.retire("pair:${pair.id}")
                    withTimeoutOrNull(5_000) { pairs.filterNotNull().first { rows -> rows.none { it.id == pair.id } } }
                    onRemoved()
                } else report("Pair or pending photos changed. Review the current details and try again.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not remove pair. No media operation was requested.")
            } finally { _pairSaving.value = false }
        }
    }

    fun reorderPairs(ids: List<Long>, onResult: (Boolean) -> Unit) {
        if (!_pairSaving.compareAndSet(false, true)) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val saved = try {
                dao.reorderPairs(ids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                false
            } finally { _pairSaving.value = false }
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
        if (_working.value) {
            report("Wait for the current media operation to finish.")
            return
        }
        viewModelScope.launch {
            try {
                // A folder rule is part of the Swipe approval boundary.
                // Serialize edits with local decisions and provider operations.
                queueLock.withLock {
                    if (_working.value) report("Wait for the current media operation to finish.")
                    else dao.setFolderExcluded(normalized, excluded)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not update folder exclusion. Try again.")
            }
        }
    }

    suspend fun progress(modeKey: String): Result<SortKey?> = try {
        Result.success(progressLock.withLock {
            dao.progressFor(modeKey)?.let { SortKey(it.anchorCaptureMs, it.anchorId, it.anchorVolume) }
        })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private suspend fun modeStillExists(modeKey: String): Boolean {
        if (modeKey == "keep-trash" || modeKey.startsWith("keep-trash:")) return true
        val id = modeKey.takeIf { it.startsWith("pair:") }?.substringAfter("pair:")?.substringBefore(':')?.toLongOrNull()
        return id != null && dao.pairFor(id) != null
    }

    fun saveProgress(modeKey: String, photo: GalleryPhoto, permissionRevision: Int,
                     order: SortOrder = SortOrder.NEWEST, atEnd: Boolean = false, onResult: (Boolean) -> Unit) {
        fun rejectStale(): Boolean {
            report("Gallery access or photo information changed. Review the photo again.")
            return false
        }
        fun rejectBusy(): Boolean {
            report("Wait for the current media operation to finish.")
            return false
        }
        if (_working.value) {
            onResult(rejectBusy())
            return
        }
        if (!isGalleryPhotoCurrent(photo, permissionRevision)) {
            onResult(rejectStale())
            return
        }
        viewModelScope.launch {
            val saved = try {
                // Use the same lock order as Sort/Undo and Date Repair. An
                // index refresh must not acquire a new cursor dependency after
                // checking hasDateRefreshConflict, even during navigation.
                queueLock.withLock {
                    progressLock.withLock progress@{
                        if (_working.value) return@progress rejectBusy()
                        if (!isGalleryPhotoCurrent(photo, permissionRevision) || !modeStillExists(modeKey))
                            return@progress rejectStale()
                        val cursor = if (atEnd) SortCursor.END else photo.sortKey(order)
                        dao.saveProgress(SortProgress(modeKey, cursor.captureMs, cursor.id, cursor.volume))
                        true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not save the sorting position. Try again.")
                false
            }
            onResult(saved)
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
        order: SortOrder = SortOrder.NEWEST,
        onResult: (Boolean) -> Unit
    ) {
        if (_working.value) {
            report("Wait for the current media operation to finish.")
            onResult(false)
            return
        }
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
                    if (_working.value || photo.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                            !isGalleryPhotoCurrent(photo, permissionRevision) || !modeStillExists(modeKey)) {
                        _message.value = "Gallery access or photo information changed. Review the photo again."
                        return@progress false
                    }
                    val rules = dao.allExclusions().asFolderRules()
                    if (FolderRules.isExcluded(photo.path, rules)) return@progress false
                    if (!isKeepTrash) {
                        val pairId = modeKey.substringAfter("pair:", "").substringBefore(':').toLongOrNull()
                            ?: return@progress false
                        val pair = dao.pairFor(pairId) ?: return@progress false
                        if (pair.destinationForSwipe(right) != destination ||
                            !FolderRules.isVisibleSource(photo.path, pair.leftPath, pair.rightPath,
                                pair.showLeftSource, pair.showRightSource, rules)) return@progress false
                    }
                    val progress = SortProgress(modeKey, nextCursor.captureMs, nextCursor.id, nextCursor.volume)
                    val action = if (isKeepTrash && right) "keep" else if (isKeepTrash) "trash" else "folder"
                    saveLocalDecision(photo, action, destination, modeKey, progress, order, permissionRevision)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _message.value = "Could not save decision: " + (failure.message ?: "unknown error")
                false
            }
            if (!accepted && _message.value == null) {
                _message.value = "This media already has a local decision or its identity is unavailable."
            }
            onResult(accepted)
        }
    }

    /** Classify exactly the visible burst members, with one journal transaction
     * and one durable cursor write. Provider operations still require Review. */
    fun decideBurst(photos: List<GalleryPhoto>, destination: String?, isKeepTrash: Boolean,
        right: Boolean, modeKey: String, nextCursor: SortKey, permissionRevision: Int,
        order: SortOrder, onResult: (Boolean) -> Unit) {
        if (photos.size < 2 || photos.map { it.uri }.distinct().size != photos.size ||
            com.marios.swipephotocleaner.data.burstGroups(photos).singleOrNull()?.photos?.toSet() != photos.toSet()) {
            onResult(false); return
        }
        val action = if (isKeepTrash && right) "keep" else if (isKeepTrash) "trash" else "folder"
        viewModelScope.launch {
            val saved = notifiedOperation(getApplication<Application>(), "Saving burst decisions", ::localOperationResult) {
            try {
                queueLock.withLock {
                    progressLock.withLock {
                        val rules = dao.allExclusions().asFolderRules()
                        val pair = if (isKeepTrash) null else modeKey.substringAfter("pair:", "")
                            .substringBefore(':').toLongOrNull()?.let { dao.pairFor(it) }
                        if (_working.value || !modeStillExists(modeKey) ||
                            (!isKeepTrash && (pair == null || destination == null || pair.destinationForSwipe(right) != destination)) ||
                            photos.any { photo ->
                                photo.kind != MediaKind.PHOTO || !photo.hasDecisionIdentity() ||
                                    (action != "keep" && !photo.hasQueueIdentity()) ||
                                    photo.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                                    FolderRules.isExcluded(photo.path, rules) ||
                                    (pair != null && (!FolderRules.isVisibleSource(photo.path, pair.leftPath, pair.rightPath,
                                        pair.showLeftSource, pair.showRightSource, rules) ||
                                        FolderRules.sameDirectory(photo.path, destination!!))) ||
                                    !verifyDecisionSource(photo, permissionRevision)
                            } || photos.any { !isGalleryPhotoCurrent(it, permissionRevision) }
                        ) false else {
                            val batch = java.util.UUID.randomUUID().toString()
                            val progress = SortProgress(modeKey, nextCursor.captureMs, nextCursor.id, nextCursor.volume)
                            // The representative is inserted last so Undo first restores the cursor.
                            val (events, items) = (photos.drop(1) + photos.first()).map { photo ->
                                val (event, item) = buildLocalDecision(photo, action, destination, modeKey,
                                    progress.takeIf { photo == photos.first() }, order)
                                event.copy(decisionBatchId = batch) to item
                            }.unzip()
                            dao.recordDecisionSet(events, items.filterNotNull())
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            }
            if (!saved) report("Burst access, identity or decision changed. No photos were classified.")
            onResult(saved)
        }
    }

    /** Called while holding queueLock and progressLock. Compare and Sort
     * share the same transaction; comparison deliberately supplies no cursor. */
    private suspend fun saveLocalDecision(photo: GalleryPhoto, action: String,
        destination: String?, modeKey: String?, cursor: SortProgress?, order: SortOrder,
        permissionRevision: Int): Boolean {
        if (!photo.hasDecisionIdentity()) {
            report("Media identity is incomplete. Refresh the gallery and try again.")
            return false
        }
        if (action in listOf("folder", "trash") && !photo.hasQueueIdentity()) {
            report("Media size or modification time is unavailable. Refresh before queuing a physical operation.")
            return false
        }
        // Home observes provider changes, but Sort deliberately keeps its
        // active deck stable. A cached snapshot alone cannot authorize even
        // a local classification of a file changed by another application.
        if (!verifyDecisionSource(photo, permissionRevision)) {
            report("Gallery access or media information changed. Review the media again.")
            return false
        }
        val (event, item) = buildLocalDecision(photo, action, destination, modeKey, cursor, order)
        return dao.recordDecision(event, item)
    }

    private fun buildLocalDecision(photo: GalleryPhoto, action: String, destination: String?,
        modeKey: String?, cursor: SortProgress?, order: SortOrder = SortOrder.NEWEST): Pair<DecisionEvent, PendingDecision?> {
        val now = System.currentTimeMillis()
        val item = if (action == "folder" || action == "trash") PendingDecision(
            photoUri = photo.uri.toString(), destinationPath = if (action == "folder") destination else null,
            target = action, originalPath = photo.path, sourceVolume = photo.volume,
            originalName = photo.name, captureMs = photo.captureMs,
            modifiedMs = photo.modifiedMs?.takeIf { it > 0L },
            sourceSize = photo.size.takeIf { photo.sizeKnown && it > 0L }, queuedAt = now,
            sourceGeneration = photo.generation?.takeIf { it > 0L },
            sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration
        ) else null
        return DecisionEvent(
            photoUri = photo.uri.toString(), identity = photo.decisionIdentity(), action = action,
            expectedQueue = item?.decisionFingerprint(), modeKey = modeKey,
            previousCaptureMs = if (modeKey == null) null else photo.sortKey(order).captureMs,
            previousId = if (modeKey == null) null else photo.id,
            previousVolume = if (modeKey == null) null else photo.volume,
            expectedCaptureMs = cursor?.anchorCaptureMs, expectedId = cursor?.anchorId,
            expectedVolume = cursor?.anchorVolume, createdAt = now
        ) to item
    }

    fun defer(photo: GalleryPhoto, modeKey: String, next: SortKey, permissionRevision: Int,
              order: SortOrder = SortOrder.NEWEST, onResult: (Boolean) -> Unit) = localAction(photo, "defer", null, permissionRevision,
        modeKey, SortProgress(modeKey, next.captureMs, next.id, next.volume), order, onResult)

    suspend fun readLastReview(base: String): Result<Long?> = try {
        Result.success(dao.lastReviewedAt(base))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    /** Explicit local action, no permission consent or file operation here. */
    fun localAction(photo: GalleryPhoto, action: String, destination: String?, permissionRevision: Int,
                    modeKey: String? = null, cursor: SortProgress? = null,
                    order: SortOrder = SortOrder.NEWEST, onResult: (Boolean) -> Unit) {
        val path = destination?.let(FolderRules::normalize)
        if (action !in listOf("keep", "defer", "trash", "folder") ||
            (action == "folder" && (path == null || FolderRules.sameDirectory(photo.path, path)))) {
            report("Choose another valid destination.")
            onResult(false); return
        }
        viewModelScope.launch {
            val saved = try {
                queueLock.withLock {
                    progressLock.withLock {
                        val rules = dao.allExclusions().asFolderRules()
                        val pairVisible = if (action == "trash" && modeKey?.startsWith("pair:") == true) {
                            val pair = modeKey.substringAfter("pair:").substringBefore(':')
                                .toLongOrNull()?.let { dao.pairFor(it) }
                            pair != null && FolderRules.isVisibleSource(photo.path, pair.leftPath, pair.rightPath,
                                pair.showLeftSource, pair.showRightSource, rules)
                        } else true
                        if (_working.value || photo.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                            !isGalleryPhotoCurrent(photo, permissionRevision) ||
                            (modeKey != null && !modeStillExists(modeKey)) || !pairVisible ||
                            FolderRules.isExcluded(photo.path, rules)) false
                        else saveLocalDecision(photo, action, path, modeKey, cursor, order, permissionRevision)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (!saved) report("Decision not saved: media, exclusions, access or pending state changed.")
            onResult(saved)
        }
    }

    fun comparisonAction(photos: List<GalleryPhoto>, action: String, destination: String?,
                         permissionRevision: Int, expectedPending: Map<String, PendingDecision>,
                         expectedReviews: Map<String, DecisionEvent>, onResult: (Boolean) -> Unit,
                         enforceSwipeExclusions: Boolean = true) {
        val path = destination?.let(FolderRules::normalize)
        if (photos.isEmpty() || action !in listOf("keep", "defer", "trash", "folder") ||
            photos.map { it.uri }.distinct().size != photos.size ||
            (action == "folder" && (path == null || photos.any { FolderRules.sameDirectory(it.path, path) }))) {
            report("Choose accessible media and a different valid destination.")
            onResult(false); return
        }
        viewModelScope.launch {
            val saved = notifiedOperation(getApplication<Application>(), "Saving comparison decisions", ::localOperationResult) {
            try {
                queueLock.withLock {
                    progressLock.withLock {
                        val rules = dao.allExclusions().asFolderRules()
                        val snapshot = _gallerySnapshot.value
                        if (_working.value || photos.any { it.uri.toString() in MediaBatchRuntime.awaitingConsent.value } || photos.any {
                            it.kind != MediaKind.PHOTO || !snapshot.contains(it) || !it.hasDecisionIdentity() ||
                                (action in listOf("folder", "trash") && !it.hasQueueIdentity()) ||
                                (enforceSwipeExclusions && FolderRules.isExcluded(it.path, rules)) ||
                                expectedPending[it.uri.toString()]?.matchesSource(it) == false
                        } || !isGalleryPhotoCurrent(photos.first(), permissionRevision) ||
                            photos.any { !verifyDecisionSource(it, permissionRevision) } ||
                            photos.any { !isGalleryPhotoCurrent(it, permissionRevision) ||
                                it.uri.toString() in MediaBatchRuntime.awaitingConsent.value } ||
                            _working.value) false
                        else {
                            val (events, items) = photos.map {
                                buildLocalDecision(it, action, path, null, null)
                            }.unzip()
                            dao.correctDecisionSet(events, items.filterNotNull(), expectedPending, expectedReviews,
                                includedSourcePaths = photos.associate { it.uri.toString() to it.path },
                                enforceSwipeExclusions = enforceSwipeExclusions)
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            }
            if (!saved) report("Selection, access or decision changed. Nothing was queued; inspect the selected photos.")
            onResult(saved)
        }
    }

    /** Existing explicit two-folder choices preserve their exact pair scope. */
    fun decideDuplicateFolders(pair: com.marios.swipephotocleaner.data.DuplicateFolderPair,
        keepFirst: Boolean, keepSecond: Boolean, permissionRevision: Int,
        expectedPending: Map<String, PendingDecision>, expectedReviews: Map<String, DecisionEvent>,
        onResult: (Boolean) -> Unit, enforceSwipeExclusions: Boolean = true) {
        val proposed = pair.decisions(keepFirst, keepSecond)
        saveDuplicateDecisions(proposed, permissionRevision,
            expectedPending, expectedReviews, onResult, pair = pair,
            enforceSwipeExclusions = enforceSwipeExclusions) { resolver ->
            com.marios.swipephotocleaner.data.verifiedDuplicateSets(resolver, pair)
        }
    }

    /** File/priority choices must retain at least one original in each touched set. */
    fun decideExactDuplicates(plan: com.marios.swipephotocleaner.data.DuplicateKeepPlan,
        permissionRevision: Int, expectedPending: Map<String, PendingDecision>,
        expectedReviews: Map<String, DecisionEvent>, onResult: (Boolean) -> Unit,
        enforceSwipeExclusions: Boolean = true) {
        val frozen = try {
            com.marios.swipephotocleaner.data.DuplicateKeepPlan(
                plan.sets.map { com.marios.swipephotocleaner.data.ExactDuplicateSet(it.copies.toList()) },
                plan.keepUris.toSet())
        } catch (_: IllegalArgumentException) {
            report("Invalid duplicate selection. No decision was saved.")
            onResult(false)
            return
        }
        saveDuplicateDecisions(frozen.decisions, permissionRevision, expectedPending, expectedReviews,
            onResult, enforceSwipeExclusions = enforceSwipeExclusions) { resolver ->
            com.marios.swipephotocleaner.data.verifiedExactDuplicatePlan(resolver, frozen)
        }
    }

    /** Shared atomic local mixed decision; no provider write or consent. */
    private fun saveDuplicateDecisions(decisions: Map<GalleryPhoto, String>, permissionRevision: Int,
        expectedPending: Map<String, PendingDecision>, expectedReviews: Map<String, DecisionEvent>,
        onResult: (Boolean) -> Unit,
        pair: com.marios.swipephotocleaner.data.DuplicateFolderPair? = null,
        enforceSwipeExclusions: Boolean,
        verifyBytes: suspend (android.content.ContentResolver) -> List<com.marios.swipephotocleaner.data.VerifiedOriginalSet>?) {
        viewModelScope.launch {
            val saved = notifiedOperation(getApplication<Application>(), "Verifying duplicate decisions", ::localOperationResult) {
            try {
                queueLock.withLock {
                    progressLock.withLock {
                        val rules = dao.allExclusions().asFolderRules()
                        val photos = decisions.keys
                        val context = getApplication<Application>()
                        fun originalGranted() = context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        val initiallyGranted = originalGranted()
                        val outside = pair?.canonicalSets.orEmpty().flatten().filter { it !in photos }
                        val usableOutside = mutableSetOf<GalleryPhoto>()
                        for (photo in outside) {
                            val row = dao.pendingFor(photo.uri.toString())
                            if (row == null && photo.uri.toString() !in MediaBatchRuntime.awaitingConsent.value &&
                                (!enforceSwipeExclusions || !FolderRules.isExcluded(photo.path, rules)) &&
                                verifyDecisionSource(photo, permissionRevision)) usableOutside += photo
                        }
                        var verified: List<com.marios.swipephotocleaner.data.VerifiedOriginalSet>? = null
                        if (_working.value || photos.isEmpty() ||
                            pair?.preservesOtherCopies(decisions) { it in usableOutside } == false ||
                            photos.map { it.uri }.distinct().size != photos.size ||
                            decisions.values.any { it != "keep" && it != "trash" } || photos.any {
                                !it.hasDecisionIdentity() ||
                                    (decisions[it] == "trash" && !it.hasQueueIdentity()) ||
                                    it.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                                    (enforceSwipeExclusions && FolderRules.isExcluded(it.path, rules)) ||
                                    expectedPending[it.uri.toString()]?.matchesSource(it) == false ||
                                    !verifyDecisionSource(it, permissionRevision)
                            } || verifyBytes(context.contentResolver).also { verified = it } == null ||
                            photos.any { !verifyDecisionSource(it, permissionRevision) } ||
                            usableOutside.any { !verifyDecisionSource(it, permissionRevision) } ||
                            (initiallyGranted && !originalGranted()) ||
                            _working.value ||
                            photos.any { !isGalleryPhotoCurrent(it, permissionRevision) ||
                                it.uri.toString() in MediaBatchRuntime.awaitingConsent.value } ||
                            outside.any { !isGalleryPhotoCurrent(it, permissionRevision) } ||
                            pair?.preservesOtherCopies(decisions) { it in usableOutside &&
                                it.uri.toString() !in MediaBatchRuntime.awaitingConsent.value } == false
                        ) false else {
                            val batch = java.util.UUID.randomUUID().toString()
                            val (events, items) = decisions.map { (photo, action) ->
                                val (event, item) = buildLocalDecision(photo, action, null, null, null)
                                event.copy(decisionBatchId = batch) to item
                            }.unzip()
                            val dateEvidence = com.marios.swipephotocleaner.data.duplicateDateEvidence(
                                requireNotNull(verified), decisions, usableOutside, java.time.ZoneId.systemDefault(),
                                System.currentTimeMillis())
                            val evidenceUris = dateEvidence.map { it.photoUri }.toSet()
                            val consent = MediaBatchRuntime.awaitingConsent.value
                            val requiredOutsideSurvivors = pair?.canonicalSets.orEmpty().mapNotNull { whole ->
                                val touched = whole.filter { it in decisions }
                                if (whole.size == touched.size || touched.any { decisions[it] == "keep" }) null
                                else whole.filter { it !in decisions && it in usableOutside &&
                                    it.uri.toString() !in consent }
                                    .associate { it.uri.toString() to it.path }
                            }
                            dao.correctDecisionSet(events, items.filterNotNull(), expectedPending, expectedReviews,
                                photos.associate { it.uri.toString() to it.path }, dateEvidence,
                                usableOutside.filter { it.uri.toString() in evidenceUris }
                                     .associate { it.uri.toString() to it.path }, requiredOutsideSurvivors,
                                enforceSwipeExclusions = enforceSwipeExclusions)
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            }
            if (!saved) report("Duplicate files, access or decisions changed. No decision was saved.")
            onResult(saved)
        }
    }

    fun revisit(photo: GalleryPhoto, permissionRevision: Int, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = try {
                queueLock.withLock {
                    if (_working.value || photo.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                        !verifyDecisionSource(photo, permissionRevision)) false
                    else dao.revisitReview(photo.uri.toString(), photo.decisionIdentity())
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (!success) report("Review state changed or media is unavailable.")
            onResult(success)
        }
    }

    fun revisitProcessed(photo: GalleryPhoto, base: String, permissionRevision: Int, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = try {
                queueLock.withLock {
                    progressLock.withLock {
                        if (_working.value || photo.uri.toString() in MediaBatchRuntime.awaitingConsent.value ||
                            !modeStillExists(base) || !verifyDecisionSource(photo, permissionRevision)) false
                        else dao.revisitProcessed(photo.uri.toString(), photo.decisionIdentity(), base)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (!success) report("Processed state changed or media is unavailable.")
            onResult(success)
        }
    }

    fun undoLast(event: DecisionEvent, permissionRevision: Int, onResult: (LocalUndoResult) -> Unit) {
        viewModelScope.launch {
            val result = notifiedOperation(getApplication<Application>(), "Undoing local decisions", { result: LocalUndoResult -> if (result == LocalUndoResult.STALE || result == LocalUndoResult.UNAVAILABLE) "Undo unavailable" else "Undo completed" }) {
            try {
                queueLock.withLock {
                    progressLock.withLock {
                        if (_working.value || event.photoUri in MediaBatchRuntime.awaitingConsent.value) LocalUndoResult.UNAVAILABLE
                        else {
                            val available = _gallerySnapshot.value.photos.associateBy { it.uri.toString() }
                            suspend fun verified(candidate: DecisionEvent): String? {
                                val photo = available[candidate.photoUri]
                                return if (candidate.photoUri in MediaBatchRuntime.awaitingConsent.value ||
                                    dao.pendingFor(candidate.photoUri)?.operationLocked == true ||
                                    photo == null || !candidate.matches(photo) ||
                                    !verifyDecisionSource(photo, permissionRevision)) null else photo.decisionIdentity()
                            }
                            val members = event.decisionBatchId?.let { dao.activeDecisionBatch(it) } ?: listOf(event)
                            if (members.isEmpty() || members.first().id != event.id) LocalUndoResult.STALE
                            else {
                                val identities = members.associate { it.id to verified(it) }
                                if (identities.values.any { it == null }) LocalUndoResult.UNAVAILABLE
                                else {
                                    val newer = dao.newerActiveEvents(event.id)
                                    val unavailable = mutableSetOf<Long>()
                                    for (group in newer.groupBy { it.decisionBatchId ?: "single:${it.id}" }.values) {
                                        val complete = group.first().decisionBatchId?.let { dao.activeDecisionBatch(it) } ?: group
                                        if (complete.any { verified(it) == null }) unavailable += group.map { it.id }
                                    }
                                    if (event.decisionBatchId == null)
                                        dao.undoRecorded(event.id, identities[event.id], unavailable)
                                    else dao.undoDecisionBatch(event.decisionBatchId,
                                        identities.mapValues { it.value!! }, unavailable)
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LocalUndoResult.UNAVAILABLE }
            }
            when (result) {
                LocalUndoResult.STALE -> report("That local decision has changed; it cannot be undone.")
                LocalUndoResult.UNAVAILABLE -> report("Undo unavailable: media access, identity or an active operation prevents reversal.")
                else -> Unit
            }
            onResult(result)
        }
    }

    private fun editReview(uris: Set<String>, change: suspend () -> QueueEditResult,
                           onResult: (Boolean) -> Unit) {
        if (uris.isEmpty() || _working.value || _reviewEditing.value ||
            uris.any { it in MediaBatchRuntime.awaitingConsent.value }) {
            report("Wait for the current operation, or select photos first.")
            onResult(false)
            return
        }
        _reviewEditing.value = true
        viewModelScope.launch {
            val success = notifiedOperation(getApplication<Application>(), "Updating pending decisions", ::localOperationResult) {
            try {
                queueLock.withLock {
                    if (_working.value || uris.any { it in MediaBatchRuntime.awaitingConsent.value }) {
                        report("Wait for the current media operation to finish.")
                        false
                    } else {
                        when (change()) {
                            QueueEditResult.APPLIED -> true
                            QueueEditResult.SELECTION_CHANGED -> {
                                report("Selection changed or includes an unverified photo. Nothing changed; review the list.")
                                false
                            }
                            QueueEditResult.SAME_DESTINATION -> {
                                report("A selected photo is already in that folder. Nothing changed; adjust your selection.")
                                false
                            }
                            QueueEditResult.INVALID_DESTINATION -> {
                                report("Choose a valid destination. Nothing changed.")
                                false
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("Could not save the Review changes. Nothing changed; try again.")
                false
            } finally {
                _reviewEditing.value = false
            }
            }
            onResult(success)
        }
    }

    internal fun importConfiguration(config: OrganizerConfig, onResult: (ConfigImportCompletion?) -> Unit) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val result = notifiedOperation(context, "Importing configuration",
                { result: ConfigImportCompletion? -> result?.notificationSummary ?: "Import not saved" }) {
                val choice = Appearance.entries.firstOrNull { it.name == config.appearance }
                    ?: return@notifiedOperation null
                val rows = try {
                    queueLock.withLock {
                        if (_working.value || _pairSaving.value || _reviewEditing.value) null
                        else dao.importConfiguration(config)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (rows == null) return@notifiedOperation null
                // Room has committed. A separate preference failure must not
                // imply that the additive rows rolled back or leave the dialog busy.
                val saved = try {
                    withContext(Dispatchers.IO) { AppearancePreferences.writeChecked(context, choice) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (saved) appearanceState = choice
                ConfigImportCompletion(rows, saved)
            }
            if (result == null) report("Configuration could not be imported. Existing data remains.")
            else if (!result.appearanceSaved) report(result.message)
            onResult(result)
        }
    }

    fun archiveUnresolvedOperations(rows: List<PendingDecision>) {
        val uris = rows.map { it.photoUri }.toSet()
        editReview(uris, {
            val archived = operations.archiveUnresolved(rows) {
                _working.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty()
            }
            if (archived) QueueEditResult.APPLIED else QueueEditResult.SELECTION_CHANGED
        }) { success ->
            if (success) report("Unresolved records archived locally. No files changed. Archived locks are retained until verification.")
        }
    }

    fun changeDestinations(uris: Set<String>, pathRaw: String, expected: List<PendingDecision>? = null, onResult: (Boolean) -> Unit = {}) =
        editReview(uris, { reversibleReviewChange(uris, "folder", pathRaw, expected) }, onResult)

    fun changeToTrash(uris: Set<String>, expected: List<PendingDecision>? = null, onResult: (Boolean) -> Unit = {}) =
        editReview(uris, { reversibleReviewChange(uris, "trash", null, expected) }, onResult)

    fun keepPending(uris: Set<String>, revision: Int, expected: List<PendingDecision>? = null, onResult: (Boolean) -> Unit = {}) =
        editReview(uris, {
            val rows = dao.allPending().filter { it.photoUri in uris }
            val current = _gallerySnapshot.value.photos.associateBy { it.uri.toString() }
            val photos = rows.mapNotNull { row ->
                current[row.photoUri]?.takeIf { photo ->
                    isGalleryPhotoCurrent(photo, revision) && photo.hasDecisionIdentity() &&
                        row.matchesSource(photo)
                }
            }
            if (rows.size != uris.size || (expected != null && rows.toSet() != expected.toSet()) || photos.size != rows.size ||
                photos.any { !verifyDecisionSource(it, revision) } ||
                photos.any { !isGalleryPhotoCurrent(it, revision) }) QueueEditResult.SELECTION_CHANGED
            else dao.keepSelected(rows, photos.map { buildLocalDecision(it, "keep", null, null, null).first })
        }, onResult)

    fun removeDecisions(uris: Set<String>, expected: List<PendingDecision>? = null) =
        editReview(uris, { reversibleReviewChange(uris, "remove", null, expected) }, {})

    /** Explicit queue-only cleanup. Absence is not a physical deletion
     * receipt; a changed or in-flight record must never be silently removed. */
    fun removeUnavailableDecisions(expected: List<PendingDecision>, revision: Int) {
        val uris = expected.map { it.photoUri }.toSet()
        editReview(uris, {
            val snapshot = _gallerySnapshot.value
            val current = revision > 0 && revision == activePermissionRevision &&
                revision == permissionSequence.get() && snapshot.permissionRevision == revision &&
                snapshot.batchRevision == MediaBatchRuntime.mediaRevision.value
            val photos = if (current) snapshot.photos.associateBy { it.uri.toString() } else emptyMap()
            val app = getApplication<Application>()
            if (expected.size != uris.size || expected.any { row ->
                    val kind = mediaKindForUri(android.net.Uri.parse(row.photoUri))
                    val permission = kind?.let { mediaReadAccess(app, it) } ?: MediaAccess.DENIED
                    reviewAvailability(row, permission, current,
                        if (kind == MediaKind.VIDEO) snapshot.videoFailed else snapshot.photoFailed,
                        pendingPhoto(row, photos) != null) != ReviewAvailability.UNAVAILABLE
                }) QueueEditResult.SELECTION_CHANGED
            else dao.removeSelected(uris, expected)
        }) { saved ->
            if (saved) report("Removed ${uris.size} unavailable pending entries. No files were changed.")
        }
    }

    /** Local correction only. Restore exact predecessors on Undo. Legacy or
     * inaccessible rows may be removed as metadata, but cannot be retargeted. */
    private suspend fun reversibleReviewChange(uris: Set<String>, action: String, rawPath: String?, expected: List<PendingDecision>?): QueueEditResult {
        val path = if (action == "folder") rawPath?.let(FolderRules::normalize)
            ?: return QueueEditResult.INVALID_DESTINATION else null
        val rows = dao.allPending().filter { it.photoUri in uris }
        if (rows.size != uris.size || (expected != null && rows.toSet() != expected.toSet()) || rows.any { it.operationLocked })
            return QueueEditResult.SELECTION_CHANGED
        if (path != null && rows.any { FolderRules.sameDirectory(it.originalPath, path) })
            return QueueEditResult.SAME_DESTINATION
        val changed = rows.filter { action == "remove" || it.target != action || it.destinationPath != path }
        if (changed.isEmpty()) return QueueEditResult.APPLIED
        val revision = activePermissionRevision
        val available = _gallerySnapshot.value.photos.associateBy { it.uri.toString() }
        val verified = changed.mapNotNull { row ->
            available[row.photoUri]?.takeIf { row.matchesSource(it) && it.hasDecisionIdentity() &&
                verifyDecisionSource(it, revision) }?.let { row to it }
        }
        if (verified.size != changed.size) {
            if (action == "remove" && verified.isEmpty()) return dao.removeSelected(uris, rows)
            return QueueEditResult.SELECTION_CHANGED
        }
        if (verified.any { (_, photo) -> !isGalleryPhotoCurrent(photo, revision) })
            return QueueEditResult.SELECTION_CHANGED
        val (events, items) = verified.map { (row, photo) ->
            val corrected = if (action == "remove" && dao.priorKeepForPending(row.photoUri) != null) "keep" else action
            buildLocalDecision(photo, corrected, path, null, null)
        }.unzip()
        return if (dao.correctDecisionSet(events, items.filterNotNull(), changed.associateBy { it.photoUri }, emptyMap()))
            QueueEditResult.APPLIED else QueueEditResult.SELECTION_CHANGED
    }

    suspend fun selectedPending(uris: Set<String>): List<PendingDecision> =
        decisions.value?.pending.orEmpty().filter { it.photoUri in uris }

    suspend fun prepareTrashConsent(uris: Set<String>, fingerprints: Map<String, String>): PendingIntent? =
        prepareConsent(uris, true, null, fingerprints)

    suspend fun prepareConsent(uris: Set<String>, trash: Boolean, destination: String?, fingerprints: Map<String, String>): PendingIntent? {
        if (!ConsentBatch.isWithinLimit(uris.size) || !_working.compareAndSet(false, true)) {
            report("Cannot request Android consent for this selection. Wait for the current operation or review the batch.")
            return null
        }
        try {
            return notifiedOperation(getApplication<Application>(), "Checking selected media",
                { _: PendingIntent -> "Selection checked · waiting for Android result" }) {
                queueLock.withLock {
                val queue = dao.allPending().filter { it.photoUri in uris }
                val unchanged = ConsentBatch.isUnchanged(uris, trash, destination,
                    queue.map { ConsentRow(it.photoUri, it.target, it.destinationPath, it.operationState) })
                if (!unchanged || !ConsentBatch.sameSnapshots(fingerprints, queue.associate { it.photoUri to it.decisionFingerprint() })) {
                    error("Selection changed or exceeds the Android batch limit.")
                }
                operations.prepareConsentRequest(queue, trash, destination)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _message.value = "Android consent not requested; all selected photos remain pending. " +
                (error.message ?: "Photo access changed.") +
                " Refreshing media availability. Review the remaining available entries before retrying."
            refreshPhotos()
            return null
        } finally {
            _working.value = false
        }
    }

    fun executeApproved(uris: Set<String>, isTrash: Boolean, approvedDestination: String?, fingerprints: Map<String, String>) {
        if (uris.isEmpty() || _working.value) {
            report("Android returned a result, but the operation could not start. Review pending media; do not assume files are unchanged.")
            if (isTrash) refreshPhotos()
            return
        }
        // Start while the approved Activity is visible, passing temporary URI
        // grants to a private service. No persistent job can replay a consent.
        val id = MediaBatchRuntime.launch(getApplication<Application>(), uris, isTrash, approvedDestination, fingerprints)
        if (id == null) {
            if (!_working.value) report("Unable to start operation. Review pending photos and reconfirm.")
            return
        }
        // Every current/recreated ViewModel observes the process-wide result.
        // Its media revision withdraws any pre-operation snapshot immediately.
    }

    private fun repairAccessCurrent(): Boolean {
        val context = getApplication<Application>()
        return repairUiCapability(context) &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            _storageFaults.value.isEmpty() && !_reviewEditing.value && !_pairSaving.value &&
            MediaBatchRuntime.awaitingConsent.value.isEmpty()
    }

    /** Preview only: read exact collision-safe names, never request consent. */
    internal suspend fun previewBurstUngroup(photos: List<GalleryPhoto>, revision: Int): RepairBurstBatchReview? {
        val chosen = photos.toList()
        fun current() = repairRecoveryPending.value == false && repairAccessCurrent() && !repairUiBusy && !_working.value &&
            chosen.isNotEmpty() && chosen.all { isGalleryPhotoCurrent(it, revision) }
        if (!current()) return null
        val review = repairCoordinator.previewBurstBatch(chosen) ?: return null
        return review.takeIf { current() && it.photos == chosen && it.valid() }
    }

    /** Exact confirmed filename review. As with Date, the Activity owns
     * request/result and cancellation, not a persisted ViewModel job. */
    internal fun ungroupSelectedBurst(review: RepairBurstBatchReview, revision: Int,
        activityScope: CoroutineScope, stillOnRoute: () -> Boolean,
        requestConsent: suspend (PendingIntent) -> Int) {
        val context = getApplication<Application>()
        // Observe access continuity even when the current grant is denied.
        fun live() = stillOnRoute() && repairAccessCurrent()
        fun current() = live() && repairRecoveryPending.value == false && review.valid() &&
            review.photos.all { isGalleryPhotoCurrent(it, revision) }
        activityScope.launch(Dispatchers.Main.immediate) {
            if (repairRecoveryPending.value != false) {
                report("Photo changes are paused until the previous repair is verified.")
                return@launch
            }
            if (repairUiBusy || _working.value || !current()) {
                report("Burst selection or access changed. Review frames again.")
                return@launch
            }
            repairUiBusy = true
            burstUngroupOutcome = null
            var request: RepairBurstConsentRequest? = null
            var outcome: RepairBurstBatchResult? = null
            var historyRows = emptyList<RepairHistoryItem>()
            var executionEntered = false
            var consentCode: Int? = null
            try {
                val prepared = repairCoordinator.requestBurstBatch(review, ::current)
                if (prepared == null) {
                    report("Burst evidence changed. No rename requested; review again.")
                    return@launch
                }
                request = prepared
                if (!current()) return@launch
                currentCoroutineContext().ensureActive()
                val rows = repairHistoryRows(prepared.owner, RepairBatchKind.BURST, review.batch.steps.map { it.plan })
                dao.insertRepairHistory(rows)
                historyRows = rows
                if (!current()) return@launch
                val code = requestConsent(prepared.intent)
                consentCode = code
                if (code == Activity.RESULT_OK)
                    check(dao.markRepairHistoryExecuting(prepared.owner, System.currentTimeMillis()) == rows.size)
                var checked = 0
                if (code == Activity.RESULT_OK)
                    repairProgress = RepairBatchProgress(prepared.owner, RepairBatchKind.BURST, review.photos.size)
                outcome = notifiedOperation(context, "Renaming selected burst frames",
                    { result: RepairBurstBatchResult -> result.completionMessage() },
                    onCancel = if (code == Activity.RESULT_OK) ({ requestRepairStop(prepared.owner) }) else null,
                    actionLabel = "Stop after current",
                    actionAvailable = { canRequestRepairStop(prepared.owner) }) { notice ->
                    notice.progress("Checking reviewed frames", 0, review.photos.size)
                    executionEntered = code == Activity.RESULT_OK
                    repairCoordinator.completeBurstBatch(prepared, code, stillReviewed = ::live,
                        onVerified = {
                            checked++
                            recordRepairVerified(prepared.owner)
                            notice.progress("Verifying renamed frames", checked, review.photos.size)
                        }, onFinished = { outcome = it },
                        stopBeforeNext = { repairStopRequested(prepared.owner) })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("Burst rename stopped. Review the current gallery and any unresolved recovery record.")
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    try {
                        request?.let { repairCoordinator.cancelBurstBatch(it) }
                    } finally {
                        val final = outcome ?: request?.let {
                            RepairBurstBatchResult(review.photos.map { photo ->
                                RepairBurstReceipt(photo.uri.toString(),
                                    RepairExecutionResult.UNRESOLVED.takeIf { executionEntered })
                            }, if (consentCode != null && consentCode != Activity.RESULT_OK)
                                RepairBurstStop.CONSENT_DENIED_OR_CANCELLED else RepairBurstStop.INTERRUPTED)
                        }
                        try {
                            dao.finishRepairHistory(historyRows, outcome?.receipts?.map { it.photoUri },
                                outcome?.receipts?.map { it.result?.name ?: "NOT_ATTEMPTED" },
                                if (consentCode != null && consentCode != Activity.RESULT_OK) "CONSENT_DENIED_OR_CANCELLED"
                                else outcome?.stop?.name ?: "INTERRUPTED",
                                executionEntered, System.currentTimeMillis())
                        } catch (_: Exception) {
                            report("Burst operation history could not be finalized; consult the repair journal.")
                        }
                        if (final != null) burstUngroupOutcome = BurstUngroupUiOutcome.from(review, final)
                        clearRepairProgress(request?.owner)
                        repairUiBusy = false
                    }
                }
            }
        }
    }

    /** Activity-scoped repair UI integration. The old scanner-only path
     * is no longer reachable from the screen. Missing capability/launcher
     * refuses before touching any session or provider. */
    internal fun refreshSelectedDates(approval: DateRefreshApproval, revision: Int,
        activityScope: CoroutineScope? = null, stillOnRoute: () -> Boolean = { false },
        requestConsent: (suspend (PendingIntent) -> Int)? = null) {
        val context = getApplication<Application>()
        if (!repairUiCapability(context)) {
            report("Date Repair is preview only. No dates were changed.")
            return
        }
        if (activityScope == null || requestConsent == null) {
            report("Photo repair requires a live Activity confirmation.")
            return
        }
        fun liveAccess(): Boolean = stillOnRoute() && repairAccessCurrent() &&
            mediaReadAccess(context, MediaKind.VIDEO) == approval.input.videoAccess &&
            ZoneId.systemDefault() == approval.scan.zone
        // Compare the current authoritative gallery, not only a later Compose
        // invalidation effect. Cache the set comparison per published snapshot.
        val albumScope = SortScope(folders = dateRepairSession.folders,
            noAlbumsSelected = dateRepairSession.noAlbums, allExcept = dateRepairSession.allExcept)
        var checkedSnapshot: GallerySnapshot? = null
        var scopeMatches = false
        fun snapshotMatchesReview(): Boolean {
            val snapshot = _gallerySnapshot.value
            if (snapshot !== checkedSnapshot) {
                scopeMatches = approval.input.matchesCurrentDateScope(albumScope, snapshot.photos)
                checkedSnapshot = snapshot
            }
            return scopeMatches && !snapshot.photoFailed &&
                (approval.input.videoAccess == MediaAccess.DENIED || !snapshot.videoFailed)
        }
        fun reviewCurrent(): Boolean = liveAccess() && repairRecoveryPending.value == false &&
            dateRepairSession.scan.result === approval.scan && dateRepairSession.approval() == approval &&
            approval.rows.all { isGalleryPhotoCurrent(it.photo, revision) } && snapshotMatchesReview()
        activityScope.launch(Dispatchers.Main.immediate) {
            if (repairRecoveryPending.value != false) {
                report("Photo changes are paused until the previous repair is verified.")
                return@launch
            }
            if (repairUiBusy || _working.value || !reviewCurrent()) {
                report("Date selection or access changed. Review the current scan again.")
                return@launch
            }
            repairUiBusy = true
            val preparation = DateRepairPreparation(++datePreparationSequence, approval.rows.size)
            datePreparation = preparation
            fun preparationLive(): Boolean = datePreparation?.let {
                it.attemptId == preparation.attemptId && !it.cancelRequested
            } == true && liveAccess()
            fun preparationCurrent(): Boolean = preparationLive() && reviewCurrent()
            // The foreground observer is intentionally paused during a media
            // operation. A published snapshot alone cannot detect an addition
            // in a different directory while preparing this batch. Re-read the
            // actual accessible collections before launching native consent.
            suspend fun freshScopeMatches(): Boolean {
                if (!preparationCurrent()) return false
                val photos = catalog.loadPhotos()
                if (!preparationCurrent()) return false
                val videos = if (approval.input.videoAccess == MediaAccess.DENIED) emptyList()
                    else catalog.loadVideos()
                val matches = withContext(Dispatchers.Default) {
                    approval.input.matchesCurrentDateScope(albumScope, photos + videos)
                }
                return matches && preparationCurrent()
            }
            fun preparationRefused(message: String) {
                report(if (datePreparation?.cancelRequested == true)
                    "Date repair preparation cancelled. No repair requested." else message)
            }
            var request: RepairDateConsentRequest? = null
            var started = false
            var executionEntered = false
            var outcome = DateRefreshOutcome(approval.rows.map { it.photo })
            var historyRows = emptyList<RepairHistoryItem>()
            var finalBatch: RepairDateBatchResult? = null
            try {
                val review = repairCoordinator.previewDateBatch(approval.rows, approval.scan.zone,
                    ::preparationCurrent)
                if (review == null || !preparationCurrent()) {
                    preparationRefused("Selected photos could not all be verified. No repair requested; rescan and review again.")
                    return@launch
                }
                val prepared = repairCoordinator.requestDateBatch(review, ::preparationCurrent)
                if (prepared == null) {
                    preparationRefused("Date selection or evidence changed. No repair requested.")
                    return@launch
                }
                request = prepared
                val scopeStillCurrent = try { freshScopeMatches() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (!scopeStillCurrent) {
                    preparationRefused("Gallery scope changed or could not be verified. No repair requested; rescan and review again.")
                    return@launch
                }
                if (!preparationCurrent() || !dateRepairSession.beginRefresh(approval)) {
                    preparationRefused("Date selection changed. Review the current scan again.")
                    return@launch
                }
                started = true
                datePreparation = null
                // A normal resume invalidates the catalog revision, not this
                // exact consumed approval. The port re-reads live provider
                // identity, metadata, journal, grants and time zone before use.
                fun active(): Boolean = liveAccess() && dateRepairSession.isActiveRefresh(approval)
                currentCoroutineContext().ensureActive()
                val rows = repairHistoryRows(prepared.owner, RepairBatchKind.DATE, review.reviews.map { it.plan })
                dao.insertRepairHistory(rows)
                historyRows = rows
                if (!active()) return@launch
                val code = requestConsent(prepared.intent)
                if (code == Activity.RESULT_OK) {
                    check(dao.markRepairHistoryExecuting(prepared.owner, System.currentTimeMillis()) == rows.size)
                    repairProgress = RepairBatchProgress(prepared.owner, RepairBatchKind.DATE, approval.rows.size)
                }
                val result = notifiedOperation(context, "Repairing indexed capture dates",
                    { batch: RepairDateBatchResult -> batch.completionMessage() },
                    onCancel = if (code == Activity.RESULT_OK) ({ requestRepairStop(prepared.owner) }) else null,
                    actionLabel = "Stop after current",
                    actionAvailable = { canRequestRepairStop(prepared.owner) }) { notice ->
                    notice.progress("Checking reviewed photos", 0, approval.rows.size)
                    executionEntered = code == Activity.RESULT_OK
                    repairCoordinator.completeDateBatch(prepared, code, stillReviewed = ::active,
                        onVerified = { receipt ->
                            val photo = outcome.requested.single { it.uri.toString() == receipt.photoUri }
                            outcome = outcome.record(photo, IndexRefreshResult.VERIFIED)
                            dateRepairSession.updateRefresh(outcome)
                            recordRepairVerified(prepared.owner)
                            notice.progress("Checking indexed capture dates", outcome.checked, outcome.total)
                        },
                        onFinished = { batch -> finalBatch = batch; outcome = outcome.withBatchResult(batch) },
                        stopBeforeNext = { repairStopRequested(prepared.owner) })
                }
                finalBatch = result
                outcome = outcome.withBatchResult(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("Date repair stopped. Review the current gallery and any unresolved recovery record.")
            } finally {
                // Activity destruction/cancellation must release only the
                // matching unconsumed request; active journal intents stay fenced.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    try {
                        request?.let { repairCoordinator.cancelDateBatch(it) }
                    } finally {
                        try {
                            dao.finishRepairHistory(historyRows, finalBatch?.receipts?.map { it.photoUri },
                                finalBatch?.receipts?.map { it.result?.name ?: "NOT_ATTEMPTED" },
                                finalBatch?.stop?.name ?: "INTERRUPTED", executionEntered, System.currentTimeMillis())
                        } catch (_: Exception) {
                            report("Date repair history could not be finalized; consult the repair journal.")
                        }
                        if (started) dateRepairSession.finishRefresh(outcome.interrupted(executionEntered))
                        if (datePreparation?.attemptId == preparation.attemptId) datePreparation = null
                        clearRepairProgress(request?.owner)
                        repairUiBusy = false
                    }
                }
            }
        }
    }

    fun report(message: String) {
        batchFailureMessage = null
        _message.value = message
    }
    fun clearMessage() {
        batchFailureMessage = null
        _message.value = null
    }
}
