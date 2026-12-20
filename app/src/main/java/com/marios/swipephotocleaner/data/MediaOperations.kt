package com.marios.swipephotocleaner.data

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.marios.swipephotocleaner.core.CollisionNames
import com.marios.swipephotocleaner.core.ConsentBatch
import com.marios.swipephotocleaner.core.ConsentRow
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.MediaSafety
import com.marios.swipephotocleaner.core.indexedDayChangedAfterMove
import com.marios.swipephotocleaner.core.mediaStoreSecondsToMillis
import java.time.ZoneId
import com.marios.swipephotocleaner.core.QueuedMediaSource
import com.marios.swipephotocleaner.core.ObservedMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

data class BatchOutcome(val completed: Int, val total: Int, val lastError: String?,
                        val dateDiscrepancies: Int = 0, val stopped: Boolean = false)

/**
 * Physical moves are performed only after Android consent returns RESULT_OK.
 * Trash requests require fresh source checks before Android performs the operation.
 * We never delete, copy, rewrite or open an output stream for an image.
 * In-flight rows survive process death and are reconciled by observation.
 */
class MediaOperations(
    private val context: Context,
    private val dao: OrganizerDao,
    private val versionFor: (String) -> String? = { mediaDatabaseVersion(context, it) },
    // No-op in production. Android instrumentation may hold this exact
    // journal-durable/pre-provider boundary for an external process kill.
    private val beforeProviderUpdate: (() -> Unit)? = null
) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val operationLock = Mutex() // serialize reconciliation and approved updates

    private data class Current(
        val volume: String,
        val path: String,
        val name: String,
        val size: Long?,
        val modifiedMs: Long?,
        val generation: Long?,
        val version: String?,
        val addedGeneration: Long?,
        val captureMs: Long?,
        val durationMs: Long?,
        val isTrashed: Boolean,
        val isPending: Boolean
    )

    private fun read(uri: Uri): Current? {
        val kind = mediaKindForUri(uri) ?: return null
        // Optional manager access must not silently expand the scoped media
        // permission during recovery or other direct row reads.
        if (android.os.Environment.isExternalStorageManager() &&
            mediaReadAccess(context, kind) != MediaAccess.FULL) return null
        val expectedId = uri.lastPathSegment?.toLongOrNull() ?: return null
        val volume = uri.pathSegments.first()
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.GENERATION_ADDED,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.IS_PENDING
        ) + if (kind == MediaKind.VIDEO) arrayOf(MediaStore.Video.Media.DURATION) else emptyArray()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val version = versionFor(volume)
        return resolver.query(uri, columns, args, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val idColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val volumeColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
            // A single returned row is not sufficient: its identity must
            // match the exact canonical URI before any approval or recovery.
            if (c.isNull(idColumn) || c.getLong(idColumn) != expectedId ||
                c.getString(volumeColumn) != volume) return@use null
            val trashedColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)
            val pendingColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_PENDING)
            // Cursor.getInt(null) returns zero; unknown publication/trash
            // flags must not be interpreted as an available live source.
            if (c.isNull(trashedColumn) || c.isNull(pendingColumn)) return@use null
            val trashed = c.getInt(trashedColumn)
            val pending = c.getInt(pendingColumn)
            if (trashed !in 0..1 || pending !in 0..1) return@use null
            val current = Current(
                volume = volume,
                path = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)),
                name = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)),
                // Cursor.getLong(null) is not evidence of zero-sized content.
                size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE).let { idx ->
                    if (c.isNull(idx)) null else c.getLong(idx).takeIf { it >= 0L }
                },
                modifiedMs = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED).let { idx ->
                    mediaStoreSecondsToMillis(if (c.isNull(idx)) null else c.getLong(idx))
                },
                generation = c.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_MODIFIED).let { idx ->
                    if (c.isNull(idx)) null else c.getLong(idx).takeIf { it > 0L }
                },
                version = version.takeIf { it == versionFor(volume) },
                addedGeneration = c.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_ADDED).let { idx ->
                    if (c.isNull(idx)) null else c.getLong(idx).takeIf { it > 0L }
                },
                captureMs = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN).let { idx ->
                    if (c.isNull(idx)) null else c.getLong(idx).takeIf { it > 0 }
                },
                durationMs = c.getColumnIndex(MediaStore.Video.Media.DURATION).let { idx ->
                    if (idx < 0 || c.isNull(idx)) null else c.getLong(idx).takeIf { it > 0 }
                },
                isTrashed = trashed == 1,
                isPending = pending == 1
            )
            // A single-item URI query must identify precisely one row.
            if (c.moveToNext()) null else current
        }
    }

    private fun sameIdentity(entry: PendingDecision, current: Current?): Boolean =
        current != null && !entry.sourceVersion.isNullOrBlank() &&
            entry.sourceVersion == current.version && entry.sourceVolume == current.volume &&
            entry.sourceAddedGeneration != null && entry.sourceAddedGeneration == current.addedGeneration

    /**
     * Validate the entire explicitly selected batch before creating the native
     * trash request. No subset is implicitly approved; rejection retains every row.
     * MediaStore exposes no atomic metadata predicate for subsequent OS consent.
     */
    suspend fun prepareTrashRequest(queue: List<PendingDecision>): PendingIntent =
        prepareConsentRequest(queue, true, null)

    suspend fun prepareConsentRequest(queue: List<PendingDecision>, trash: Boolean, destination: String?): PendingIntent =
        operationLock.withLock {
            withContext(Dispatchers.IO) {
                // Check the durable fence before even creating a system trash
                // request: Android may perform trash before returning consent.
                check(!dao.hasUnresolvedRepairJournal()) { "A previous photo repair is unresolved. Photo changes are paused until it is verified." }
                // The provider boundary independently rejects duplicate URIs,
                // oversized batches, wrong destinations and locked rows before
                // reading a single file or creating a native intent sender.
                require(ConsentBatch.isUnchanged(queue.map { it.photoUri }.toSet(), trash, destination,
                    queue.map { ConsentRow(it.photoUri, it.target, it.destinationPath, it.operationState) }
                )) { "Selection changed or exceeds the Android batch limit. Review it again." }
                for (entry in queue) {
                    val uri = Uri.parse(entry.photoUri)
                    val kind = mediaKindForUri(uri) ?: error("Invalid MediaStore row.")
                    if (trash) check(mediaReadAccess(context, kind) != MediaAccess.DENIED) { "Media access has changed." }
                    else requireFullAccess(kind)
                    val current = read(uri)
                        ?: error("Media unavailable: " + entry.originalName)
                    check(sameIdentity(entry, current)) { "Media identity changed or is unverified. Remove and requeue before continuing." }
                    check(entry.captureMs == current.captureMs) { "Indexed capture date changed. Review and requeue before continuing." }
                    val queued = QueuedMediaSource(entry.sourceVolume, entry.originalPath,
                        entry.originalName, entry.modifiedMs, entry.sourceSize, entry.sourceGeneration)
                    val observed = ObservedMediaSource(current.volume, current.path, current.name,
                        current.modifiedMs, current.isTrashed, current.size, current.isPending, current.generation)
                    val reason = if (trash) MediaSafety.rejectTrash(queued, observed)
                        else MediaSafety.rejectMove(queued, observed, requireNotNull(destination))
                    if (reason != null) error(entry.originalName + ": " +
                        (if (kind == MediaKind.VIDEO) reason.replaceFirst("Photo", "Video") else reason))
                }
                val uris = queue.map { Uri.parse(it.photoUri) }
                // Trash executes in the OS; a write request only grants access.
                if (trash) MediaStore.createTrashRequest(resolver, uris, true)
                else MediaStore.createWriteRequest(resolver, uris)
            }
        }

    /** Preserve the capture wall clock from EXIF; do not apply the device time zone. */
    private fun originalCaptureStamp(uri: Uri): String? = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            CollisionNames.exifStamp(ExifInterface(input).getAttribute(
                ExifInterface.TAG_DATETIME_ORIGINAL
            ))
        }
    }.getOrNull()

    private suspend fun sha256(uri: Uri): String = hashReadableMediaView(resolver, uri)

    // A URI-specific write grant is not full gallery read access. A limited
    // catalog could hide destination occupants, even when the source is readable.
    private fun requireFullAccess(kind: MediaKind) {
        check(mediaReadAccess(context, kind) == MediaAccess.FULL) {
            "Full ${if (kind == MediaKind.VIDEO) "video" else "photo"} access is required to check destination name collisions."
        }
    }

    private fun destinationNames(volume: String, path: String, kind: MediaKind): Set<String> {
        requireFullAccess(kind)
        val names = mutableSetOf<String>()
        // The selected collection must be fully visible. Also check the other
        // collection if accessible, without requiring unrelated permissions.
        val collections = listOf(kind) + MediaKind.entries.filter {
            it != kind && mediaReadAccess(context, it) == MediaAccess.FULL
        }
        for (collectionKind in collections) {
            resolver.query(
                mediaCollection(collectionKind, volume),
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.RELATIVE_PATH + " = ?",
                arrayOf(path),
                null
            )?.use { cursor ->
                val col = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(col)?.let { names += it.lowercase(Locale.ROOT) }
                }
            } ?: error("Cannot verify destination contents.")
            requireFullAccess(collectionKind)
        }
        requireFullAccess(kind)
        return names
    }

    private suspend fun matchedMove(item: PendingDecision, now: Current?): Boolean {
        val expected = item.expectedName ?: return false
        if (now == null || !sameIdentity(item, now) || now.isTrashed || now.isPending || now.volume != item.sourceVolume ||
            now.path != item.destinationPath || now.name != expected) return false
        val hash = item.expectedSha256 ?: return false
        val uri = Uri.parse(item.photoUri)
        return sha256(uri) == hash && read(uri) == now
    }

    private suspend fun completeMove(entry: PendingDecision, current: Current,
        receipt: BatchReceipt? = null): Boolean {
        val uri = Uri.parse(entry.photoUri)
        val kind = mediaKindForUri(uri) ?: error("Invalid MediaStore row.")
        val photo = GalleryPhoto(requireNotNull(uri.lastPathSegment?.toLongOrNull()), uri,
            current.volume, current.path, current.name, current.captureMs, current.modifiedMs,
            current.size ?: 0, current.generation, kind, current.durationMs, current.size != null,
            databaseVersion = current.version, addedGeneration = current.addedGeneration)
        val zone = ZoneId.systemDefault()
        val discrepancy = indexedDayChangedAfterMove(entry.captureMs, entry.modifiedMs,
            current.captureMs, current.modifiedMs, zone)
        // Keep a pre-move baseline even when the immediate indexed date is
        // unchanged: the provider may reindex later. Do not lose earlier
        // evidence on a second move of the same readable content/incarnation.
        val version = requireNotNull(entry.sourceVersion)
        val added = requireNotNull(entry.sourceAddedGeneration)
        val hash = requireNotNull(entry.expectedSha256)
        val prior = dao.moveDateEvidenceFor(entry.photoUri)?.takeIf {
            it.sourceVersion == version && it.sourceAddedGeneration == added && it.streamSha256 == hash &&
                (it.beforeCaptureMs != null || it.beforeModifiedMs != null)
        }
        val evidence = MoveDateEvidence(entry.photoUri, version, added, hash,
            if (prior != null) prior.beforeCaptureMs else entry.captureMs,
            if (prior != null) prior.beforeModifiedMs else entry.modifiedMs,
            current.captureMs, current.modifiedMs, prior?.zoneId ?: zone.id, System.currentTimeMillis())
        dao.completeVerifiedMove(entry.photoUri, photo.takeIf { it.hasDecisionIdentity() }?.decisionIdentity(),
            evidence, receipt?.copy(updatedAt = System.currentTimeMillis()))
        return discrepancy
    }

    /** Reconcile before a retry. Never infer success merely because a photo disappeared. */
    suspend fun reconcileInterrupted(shouldSkip: (String) -> Boolean = { false }) = operationLock.withLock {
        withContext(Dispatchers.IO) {
        dao.allPending().forEach { entry ->
            if (shouldSkip(entry.photoUri)) return@forEach
            if (!entry.operationLocked && entry.target != "trash") return@forEach
            try {
                val current = read(Uri.parse(entry.photoUri))
                if (shouldSkip(entry.photoUri)) return@forEach
                when {
                    entry.target == "trash" && current?.isTrashed == true && !current.isPending && sameIdentity(entry, current) ->
                        dao.completeVerifiedTrash(entry.photoUri)
                    entry.target == "folder" && matchedMove(entry, current) ->
                        completeMove(entry, requireNotNull(current))
                    entry.operationLocked && entry.target == "folder" &&
                        current?.volume == entry.sourceVolume && sameIdentity(entry, current) &&
                        !current.isPending && !current.isTrashed &&
                        current.path == entry.originalPath &&
                        current.name == entry.originalName &&
                        entry.expectedSha256 != null &&
                        sha256(Uri.parse(entry.photoUri)) == entry.expectedSha256 &&
                        read(Uri.parse(entry.photoUri)) == current ->
                        dao.savePending(entry.copy(
                            operationState = "pending",
                            expectedName = null,
                            expectedSha256 = null,
                            errorMessage = "Prior move did not complete. Reconfirm to retry."
                        ))
                    entry.operationLocked && entry.target == "trash" &&
                        current != null && !current.isTrashed && !current.isPending && sameIdentity(entry, current) ->
                        dao.savePending(entry.copy(
                            operationState = "pending",
                            errorMessage = "System trash was not completed. Reconfirm to retry."
                        ))
                    entry.operationLocked && !entry.archivedUnresolved ->
                        dao.savePending(entry.copy(errorMessage =
                            "Previous operation cannot be verified. Retry verification or archive the unresolved record."))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Inaccessible media are never proof of success. Keep the durable
                // state so access restoration can reconcile or require review.
                dao.savePending(entry.copy(errorMessage =
                    "Cannot verify this photo. Restore gallery access and refresh to retry verification."
                ))
            }
        }
        }
    }

    /** Archive only local records, never repeat a physical request. A missing
     * row or permission failure is not positive proof of replacement. A
     * stable, accessible, distinct provider incarnation may retire the old
     * lock, preserving its complete snapshot as non-Undo history. Caller
     * holds the global queue lock and excludes active work/consent. */
    suspend fun archiveUnresolved(expected: List<PendingDecision>, busy: () -> Boolean): Boolean =
        operationLock.withLock {
            withContext(Dispatchers.IO) {
                if (busy() || expected.isEmpty() || expected.any { !it.operationLocked }) return@withContext false
                val obsolete = mutableSetOf<String>()
                for (entry in expected) {
                    currentCoroutineContext().ensureActive()
                    if (busy() || dao.pendingFor(entry.photoUri) != entry) return@withContext false
                    val current = try { read(Uri.parse(entry.photoUri)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    if (current != null && !current.isPending && current.volume == entry.sourceVolume &&
                        !current.version.isNullOrBlank() && !entry.sourceVersion.isNullOrBlank() &&
                        current.addedGeneration != null && (entry.sourceAddedGeneration ?: 0L) > 0L &&
                        (current.version != entry.sourceVersion || current.addedGeneration != entry.sourceAddedGeneration))
                        obsolete += entry.photoUri
                }
                if (busy()) return@withContext false
                dao.archiveUnresolvedOperations(expected, obsolete)
            }
        }

    suspend fun executeAfterConsent(
        queue: List<PendingDecision>, trash: Boolean,
        batchReceipt: BatchReceipt? = null,
        stopBeforeNextMove: () -> Boolean = { false },
        onProgress: suspend (processed: Int, verified: Int) -> Unit = { _, _ -> }
    ): BatchOutcome =
        operationLock.withLock {
        withContext(Dispatchers.IO) {
            // Independently recheck after Activity consent and before any
            // local receipt/queue or physical move operation in this executor.
            check(!dao.hasUnresolvedRepairJournal()) { "A previous photo repair is unresolved. Photo changes are paused until it is verified." }
            require(batchReceipt == null ||
                (batchReceipt.isTrash == trash && batchReceipt.total == queue.size &&
                    batchReceipt.processed == 0 && batchReceipt.verified == 0 && batchReceipt.status == "running"))
            fun resultReceipt(checked: Int, verified: Int) = batchReceipt?.copy(
                processed = checked, verified = verified, updatedAt = System.currentTimeMillis())
            var done = 0
            var dateDiscrepancies = 0
            var lastError: String? = null
            var stopped = false
            for ((index, entry) in queue.withIndex()) {
                currentCoroutineContext().ensureActive()
                // The previous row and receipt callback are already durable.
                // Do not stop system-trash verification after Android consent.
                if (!trash && stopBeforeNextMove()) {
                    stopped = true
                    break
                }
                try {
                    check(!entry.archivedUnresolved) { "Archived operation requires verification." }
                    val uri = Uri.parse(entry.photoUri)
                    check(mediaKindForUri(uri) != null) { "Invalid MediaStore row." }
                    if (trash) {
                        // The Android system performed the trash request before reporting success.
                        dao.savePending(entry.copy(operationState = "in_flight"))
                        val verifiedTrash = read(uri)
                        if (verifiedTrash?.isTrashed == true && !verifiedTrash.isPending && sameIdentity(entry, verifiedTrash)) {
                            val receipt = resultReceipt(index + 1, done + 1)
                            if (receipt == null) dao.completeVerifiedTrash(entry.photoUri)
                            else dao.completeVerifiedTrashWithReceipt(entry.photoUri, receipt)
                            done++
                        } else {
                            error("System trash could not be verified.")
                        }
                    } else {
                        if (moveOne(entry, uri, resultReceipt(index + 1, done + 1))) dateDiscrepancies++
                        done++
                    }
                } catch (cancelled: CancellationException) {
                    // Preserve durable in_flight state for later reconciliation.
                    throw cancelled
                } catch (failure: Exception) {
                    val reason = failure.message
                    lastError = if (!trash && failure is IllegalArgumentException &&
                        reason?.startsWith("Changing ownership from ") == true) {
                        if (android.os.Environment.isExternalStorageManager())
                            "Android still blocks this ownership change with All files access. The item remains pending."
                        else
                            "Android blocked this ownership change. Enable All files access in Settings, refresh and reconfirm the move."
                    } else reason ?: "One or more photos could not be verified."
                    val current = dao.pendingFor(entry.photoUri)
                    val failed = current?.copy(
                        operationState = if (current.operationLocked) current.operationState else "failed",
                        errorMessage = lastError
                    )
                    val receipt = resultReceipt(index + 1, done)
                    if (receipt != null) dao.saveBatchFailureWithReceipt(failed, receipt)
                    else if (failed != null) dao.savePending(failed)
                }
                // Only report a row after its success/failure journal is durable.
                onProgress(index + 1, done)
            }
            BatchOutcome(done, queue.size, lastError, dateDiscrepancies, stopped)
        }
    }

    private suspend fun moveOne(entry: PendingDecision, uri: Uri, receipt: BatchReceipt?): Boolean {
        val kind = mediaKindForUri(uri) ?: error("Invalid MediaStore row.")
        val label = if (kind == MediaKind.VIDEO) "Video" else "Photo"
        // Fail closed on uncertain interrupted changes: only reconciliation can clear in_flight.
        if (entry.operationLocked) {
            val current = read(uri)
            if (matchedMove(entry, current)) {
                return completeMove(entry, requireNotNull(current), receipt)
            }
            error("Previous move is unverified; do not modify this photo.")
        }
        requireFullAccess(kind)
        val destination = entry.destinationPath ?: error("Destination missing.")
        val before = read(uri) ?: error("$label is unavailable or access has changed.")
        check(sameIdentity(entry, before)) { "Media identity changed or is unverified. Remove and requeue before moving." }
        if (matchedMove(entry, before)) {
            return completeMove(entry, before, receipt)
        }
        check(entry.captureMs == before.captureMs) { "Indexed capture date changed. Review and requeue before moving." }
        val rejection = MediaSafety.rejectMove(
            queued = QueuedMediaSource(
                entry.sourceVolume, entry.originalPath, entry.originalName,
                entry.modifiedMs, entry.sourceSize, entry.sourceGeneration
            ),
            observed = ObservedMediaSource(
                before.volume, before.path, before.name, before.modifiedMs,
                before.isTrashed, before.size, before.isPending, before.generation
            ),
            destination = destination
        )
        if (rejection != null) error(if (kind == MediaKind.VIDEO) rejection.replaceFirst("Photo", "Video") else rejection)
        val hash = sha256(uri)
        val occupied = destinationNames(entry.sourceVolume, destination, kind)
        val taken = if (kind == MediaKind.PHOTO) originalCaptureStamp(uri) else null
        val videoCapture = entry.captureMs?.takeIf { kind == MediaKind.VIDEO && it > 0L }
        // MediaStore DATE_MODIFIED is the pre-move filesystem last-modified fallback.
        val modified = before.modifiedMs ?: entry.modifiedMs
        if (entry.originalName.lowercase(Locale.ROOT) in occupied &&
            taken == null && videoCapture == null && modified?.takeIf { it > 0L } == null) {
            error("Cannot resolve name collision without original capture or modification date.")
        }
        val chosen = CollisionNames.pick(entry.originalName, videoCapture, modified, originalStamp = taken) {
            it.lowercase(Locale.ROOT) in occupied
        }
        val journal = entry.copy(
            expectedName = chosen,
            expectedSha256 = hash,
            operationState = "in_flight",
            errorMessage = null
        )
        dao.savePending(journal)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
            put(MediaStore.MediaColumns.DISPLAY_NAME, chosen)
        }
        // The in-flight row and content hash are already durable at this point.
        // Test-only callback defaults to null and cannot approve a move.
        beforeProviderUpdate?.invoke()
        // The source or destination may have changed while the hash, EXIF,
        // collision name and durable journal were prepared. Reject a known
        // stale plan before submitting any provider update. These observations
        // cannot make a subsequent MediaStore update atomic with external apps.
        try {
            if (read(uri) != before) error("$label metadata changed before moving. Review the selection.")
            if (sha256(uri) != hash) error("$label content changed before moving. Review the selection.")
            if (chosen.lowercase(Locale.ROOT) in destinationNames(entry.sourceVolume, destination, kind)) {
                error("Destination filename became occupied. Reconfirm to retry.")
            }
            if (read(uri) != before) error("$label metadata changed before moving. Review the selection.")
            // Recheck at the last reversible boundary, including after consent.
            requireFullAccess(kind)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // No provider write was attempted. Release this journal so the
            // pending decision remains editable, and do not infer a move.
            dao.savePending(entry.copy(
                operationState = "failed",
                expectedName = null,
                expectedSha256 = null,
                errorMessage = failure.message
            ))
            throw failure
        }
        val changed = resolver.update(uri, values, null, null)
        if (changed != 1) error("Android did not confirm a move.")
        val after = read(uri)
        if (after == null || !sameIdentity(entry, after) || after.isTrashed || after.isPending || after.path != destination || after.name != chosen ||
            after.volume != entry.sourceVolume || after.size != before.size ||
            sha256(uri) != hash || read(uri) != after) {
            error(if (kind == MediaKind.VIDEO) "Moved video could not be fully verified. Pending entry retained." else "Moved image could not be fully verified. Pending entry retained.")
        }
        return completeMove(journal, after, receipt)
    }
}
