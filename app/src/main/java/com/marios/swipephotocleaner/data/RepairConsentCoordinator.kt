package com.marios.swipephotocleaner.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.BurstNames
import com.marios.swipephotocleaner.core.RepairBurstBatch
import com.marios.swipephotocleaner.core.RepairBurstBatchState
import com.marios.swipephotocleaner.core.RepairBurstStep
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairMutationPolicy
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.RepairSnapshot
import com.marios.swipephotocleaner.core.executeRepairPlan
import com.marios.swipephotocleaner.core.indexRefreshTarget
import com.marios.swipephotocleaner.core.reindexEvidenceFingerprint
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

/** Immutable exact single-frame review. A review is not consent or a
 * persistent grant. Missing original time or unsupported peers fail closed. */
internal data class RepairReview(
    val photo: GalleryPhoto, val snapshot: RepairSnapshot,
    val plan: RepairRecoveryPlan, val dateZone: ZoneId? = null,
    val reindexMetadata: RepairReindexMetadata? = null,
    val renameMetadata: RepairReindexMetadata? = null,
    val renamePeers: Map<String, RepairReindexMetadata> = emptyMap()
) {
    fun valid(): Boolean = plan.valid() && plan.before == snapshot.file &&
        snapshot.file.matchesReviewed(photo) && snapshot.inventory.expectedAfter(plan) != null &&
        ((plan.targetName == null) == (dateZone != null)) &&
        (if (plan.providerReindex) reindexMetadata?.let {
            it.matchesFile(plan.before) &&
                reindexEvidenceFingerprint(plan, snapshot.inventory, it.values) != null
        } == true else reindexMetadata == null) &&
        (if (plan.targetName != null) renameMetadata?.matchesFile(plan.before) == true &&
            renamePeers.keys == snapshot.inventory.protectedPeers.keys &&
            snapshot.inventory.protectedPeers.all { (key, file) -> renamePeers[key]?.matchesFile(file) == true }
        else renameMetadata == null && renamePeers.isEmpty())
}

internal class RepairConsentRequest internal constructor(
    val intent: PendingIntent, internal val owner: String, internal val review: RepairReview
)

/** Original, immutable selection; the batch planner never adds a frame. */
internal class RepairBurstBatchReview internal constructor(
    photos: List<GalleryPhoto>, val batch: RepairBurstBatch,
    metadata: Map<String, RepairReindexMetadata>
) {
    val photos: List<GalleryPhoto> = photos.toList()
    val metadata: Map<String, RepairReindexMetadata> = metadata.toMap()

    fun valid(): Boolean = photos.size == batch.steps.size &&
        batch.stateAfter(emptyList())?.let { initial ->
            metadata.keys == initial.trackedFiles.keys &&
                initial.trackedFiles.all { (key, file) -> metadata[key]?.matchesFile(file) == true }
        } == true &&
        photos.zip(batch.steps).all { (photo, step) ->
            RepairReview(photo, step.reviewed, step.plan,
                renameMetadata = metadata[photo.uri.toString()],
                renamePeers = metadata.filterKeys { it in step.reviewed.inventory.protectedPeers }).valid()
        }
}

internal class RepairBurstConsentRequest internal constructor(
    val intent: PendingIntent, internal val owner: String, internal val review: RepairBurstBatchReview
)

internal enum class RepairBurstStop {
    COMPLETE, REFUSED, REVIEW_CHANGED, ITEM_STOPPED, EVIDENCE_CHANGED, INTERRUPTED
}

/** A null result means NOT_RUN, never success or an inferred rollback. */
internal data class RepairBurstReceipt(val photoUri: String, val result: RepairExecutionResult?) {
    /** A terminal journal is necessary but not sufficient for a batch receipt.
     * Remain unresolved until independent post-item proof succeeds. */
    suspend fun verifyTerminal(proof: suspend () -> Boolean): RepairBurstReceipt {
        check(result == RepairExecutionResult.UNRESOLVED)
        return if (proof()) copy(result = RepairExecutionResult.VERIFIED) else this
    }
}

internal data class RepairBurstBatchResult(val receipts: List<RepairBurstReceipt>, val stop: RepairBurstStop) {
    val allVerified: Boolean get() = stop == RepairBurstStop.COMPLETE && receipts.isNotEmpty() &&
        receipts.all { it.result == RepairExecutionResult.VERIFIED }

    /** A partial or interrupted batch is not a successful operation.
     * An unresolved frame may already have changed; never report it as
     * untouched or eligible for an automatic retry. */
    fun completionMessage(): String {
        val verified = receipts.count { it.result == RepairExecutionResult.VERIFIED }
        val unresolved = receipts.count { it.result == RepairExecutionResult.UNRESOLVED }
        val notStarted = receipts.size - verified - unresolved
        return if (allVerified)
            "Selected burst frames verified in Android MediaStore: $verified of ${receipts.size}."
        else "Burst ungroup stopped. Verified $verified of ${receipts.size}; " +
            "unresolved $unresolved, not started $notStarted."
    }
}

/** Single in-memory review/consent lifecycle, shared with physical Move/Trash
 * reservation. Never persist or replay a request after Activity/process loss.
 * The visible Activity must deliver its actual result and keep its grant
 * alive until completion. UI integration and production date writer remain
 * gated pending actual foreign-UID diagnostic evidence. */
internal class RepairConsentCoordinator(
    private val context: Context,
    private val dao: OrganizerDao,
    private val providerReindexEnabled: Boolean = false,
    private val timestampWriter: (suspend (RepairFileEvidence, Long) -> Boolean)? = null
) {
    private val reader = RepairInventoryReader(context)
    private var pending: RepairConsentRequest? = null
    private var pendingBurst: RepairBurstConsentRequest? = null

    suspend fun previewDate(row: DateRepairRow, zone: ZoneId): RepairReview? {
        val expected = indexRefreshTarget(row.assessment, row.xmpIncomplete) ?: return null
        if (row.indexProtected || row.status != DateMetadataStatus.READ ||
            zone != ZoneId.systemDefault()) return null
        val snapshot = reader.snapshot(row.photo.uri) ?: return null
        val file = snapshot.file
        val reindexMetadata = if (providerReindexEnabled) {
            RepairReindexMetadata.read(context, row.photo.uri) ?: return null
        } else null
        val mtime = if (providerReindexEnabled) null else {
            RepairMutationPolicy.temporaryScanMtime(file.mtimeMs, file.modifiedMs,
                System.currentTimeMillis()) ?: return null
        }
        val review = RepairReview(row.photo, snapshot,
            RepairRecoveryPlan(file, targetCaptureMs = expected, temporaryMtimeMs = mtime), zone, reindexMetadata)
        return review.takeIf { it.valid() && freshReview(it) }
    }

    suspend fun previewBurst(photo: GalleryPhoto): RepairReview? {
        val sequence = BurstNames.parse(photo.name)?.takeIf { it.sequence.startsWith("samsung:") }
            ?: return null
        val snapshot = reader.snapshot(photo.uri, protectBurstPeers = true) ?: return null
        val peers = snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
            .filter { it.sequence == sequence.sequence }
        if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1)
            return null
        val target = RepairMutationPolicy.ungroupName(photo.name,
            snapshot.inventory.diskNames + snapshot.inventory.indexedNames.values) ?: return null
        val metadata = RepairReindexMetadata.read(context, photo.uri) ?: return null
        val peersMetadata = RepairReindexMetadata.readFiles(context, snapshot.inventory.protectedPeers) ?: return null
        val review = RepairReview(photo, snapshot, RepairRecoveryPlan(snapshot.file, targetName = target),
            renameMetadata = metadata, renamePeers = peersMetadata)
        return review.takeIf { it.valid() && freshReview(it) }
    }

    /** Gather all selected original reviews before any member is renamed.
     * The common batch proof refuses mixed/stale groups and collision drift. */
    suspend fun previewBurstBatch(photos: List<GalleryPhoto>): RepairBurstBatchReview? {
        val selected = photos.toList()
        if (selected.size !in 1..RepairBurstBatch.MAX_SELECTED ||
            selected.map { it.uri }.toSet().size != selected.size) return null
        val steps = ArrayList<RepairBurstStep>(selected.size)
        val metadata = linkedMapOf<String, RepairReindexMetadata>()
        for (photo in selected) {
            val review = previewBurst(photo) ?: return null
            steps += RepairBurstStep(review.plan, review.snapshot)
            val observed = review.renamePeers + (photo.uri.toString() to (review.renameMetadata ?: return null))
            for ((key, value) in observed) {
                val previous = metadata.put(key, value)
                if (previous != null && previous != value) return null
            }
        }
        val batch = RepairBurstBatch.create(steps) ?: return null
        return RepairBurstBatchReview(selected, batch, metadata).takeIf { it.valid() }
    }

    private suspend fun freshBatch(review: RepairBurstBatchReview): Boolean {
        if (!review.valid() || review.batch.stateAfter(emptyList()) == null ||
            dao.hasUnresolvedRepairJournal()) return false
        for ((photo, step) in review.photos.zip(review.batch.steps)) {
            if (!freshReview(RepairReview(photo, step.reviewed, step.plan,
                    renameMetadata = review.metadata[photo.uri.toString()],
                    renamePeers = review.metadata.filterKeys { it in step.reviewed.inventory.protectedPeers }))) return false
        }
        return true
    }

    /** Outside the current per-frame peer scope, protect the union of the
     * original batch's collision candidates as well. A live snapshot checks
     * the selected row, its related peers and complete directory separately. */
    private suspend fun otherTrackedExact(state: RepairBurstBatchState, snapshot: RepairSnapshot): Boolean {
        val covered = snapshot.inventory.protectedPeers + (snapshot.file.uri to snapshot.file)
        if (covered.any { (uri, evidence) -> state.trackedFiles[uri] != evidence }) return false
        val evidenceReader = RepairEvidenceReader(context)
        for ((uri, evidence) in state.trackedFiles) {
            if (uri !in covered && evidenceReader.read(Uri.parse(uri)) != evidence) return false
        }
        return true
    }

    private suspend fun liveBatchSnapshot(state: RepairBurstBatchState, snapshot: RepairSnapshot,
        original: RepairFileEvidence): Boolean =
        otherTrackedExact(state, snapshot) &&
            reader.snapshot(Uri.parse(original.uri), original, protectBurstPeers = true) == snapshot

    private suspend fun freshReview(review: RepairReview): Boolean {
        if (!review.valid() || dao.hasUnresolvedRepairJournal() ||
            dao.hasDateRefreshConflict(review.plan.before.uri, review.plan.before.rowId, review.plan.before.volume))
            return false
        if (review.dateZone != null) {
            if (review.dateZone != ZoneId.systemDefault()) return false
            val row = DateRepairReader(context).scan(listOf(review.photo), DateRepairScope(),
                review.dateZone, includeHistory = false) { _, _ -> }.rows.singleOrNull() ?: return false
            if (row.status != DateMetadataStatus.READ ||
                indexRefreshTarget(row.assessment, row.xmpIncomplete) != review.plan.targetCaptureMs) return false
        } else {
            // Validate independently of a possibly forged or stale review.
            val sequence = BurstNames.parse(review.photo.name) ?: return false
            val peers = review.snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
                .filter { it.sequence == sequence.sequence }
            if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1 ||
                RepairMutationPolicy.ungroupName(review.photo.name, review.snapshot.inventory.diskNames +
                    review.snapshot.inventory.indexedNames.values) != review.plan.targetName) return false
        }
        if (review.plan.targetName != null &&
            (RepairReindexMetadata.read(context, review.photo.uri) != review.renameMetadata ||
                !RepairReindexMetadata.stillExact(context, review.renamePeers))) return false
        if (review.plan.providerReindex && (!providerReindexEnabled ||
            RepairReindexMetadata.read(context, review.photo.uri) != review.reindexMetadata)) return false
        return reader.snapshot(review.photo.uri, review.plan.before,
            protectBurstPeers = review.plan.targetName != null) == review.snapshot &&
            (!review.plan.providerReindex ||
                RepairReindexMetadata.read(context, review.photo.uri) == review.reindexMetadata) &&
            (review.plan.targetName == null ||
                (RepairReindexMetadata.read(context, review.photo.uri) == review.renameMetadata &&
                    RepairReindexMetadata.stillExact(context, review.renamePeers)))
    }

    private suspend fun isReviewCurrent(stillReviewed: () -> Boolean): Boolean =
        withContext(Dispatchers.Main.immediate) { stillReviewed() }

    // Date interpretation depends on the reviewed device time zone. A system
    // change while the native consent dialog is open invalidates the review;
    // check again at the adapter's last pre-write boundary on Main.
    private fun currentSingleReview(review: RepairReview, stillReviewed: () -> Boolean): Boolean =
        (review.dateZone == null || review.dateZone == ZoneId.systemDefault()) && stillReviewed()

    /** Caller must have explicitly confirmed this exact review. Reserve before
     * returning the OS request, never authorize from the request itself. */
    suspend fun request(review: RepairReview, stillReviewed: () -> Boolean): RepairConsentRequest? =
        MediaBatchRuntime.queueLock.withLock {
            currentCoroutineContext().ensureActive()
            val current = { currentSingleReview(review, stillReviewed) }
            if (pending != null || pendingBurst != null || (review.plan.providerReindex && !providerReindexEnabled) ||
                (review.dateZone != null && !review.plan.providerReindex && timestampWriter == null) ||
                !isReviewCurrent(current)) return@withLock null
            val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock null
            try {
                if (!MediaBatchRuntime.ownsIndexReservation(owner) ||
                    !freshReview(review) || !isReviewCurrent(current)) return@withLock null
                currentCoroutineContext().ensureActive()
                val intent = MediaStore.createWriteRequest(context.contentResolver, listOf(review.photo.uri))
                currentCoroutineContext().ensureActive()
                RepairConsentRequest(intent, owner, review).also { pending = it }
            } finally {
                if (pending?.owner != owner)
                    MediaBatchRuntime.finish(owner, "Photo repair was not requested. Review again.")
            }
        }

    /** Exactly the approved selected URI list, never the tracked peer set.
     * The same process-local operation reservation spans the whole attempt. */
    suspend fun requestBurstBatch(review: RepairBurstBatchReview,
        stillReviewed: () -> Boolean): RepairBurstConsentRequest? = MediaBatchRuntime.queueLock.withLock {
        currentCoroutineContext().ensureActive()
        if (pending != null || pendingBurst != null || !isReviewCurrent(stillReviewed)) return@withLock null
        val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock null
        try {
            if (!MediaBatchRuntime.ownsIndexReservation(owner) ||
                !freshBatch(review) || !isReviewCurrent(stillReviewed)) return@withLock null
            currentCoroutineContext().ensureActive()
            val intent = MediaStore.createWriteRequest(context.contentResolver, review.photos.map { it.uri })
            currentCoroutineContext().ensureActive()
            RepairBurstConsentRequest(intent, owner, review).also { pendingBurst = it }
        } finally {
            if (pendingBurst?.owner != owner)
                MediaBatchRuntime.finish(owner, "Burst ungroup was not requested. Review again.")
        }
    }

    private fun hasWriteGrant(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun hasWriteGrant(review: RepairReview): Boolean = hasWriteGrant(review.photo.uri)

    /** Each step must have a successful durable terminal receipt before
     * its returned snapshot may extend the expected batch state. No resume,
     * rollback or retry on refusal, cancellation, external change or failure.
     * stillReviewed binds the immutable approved selection (not the changing
     * catalog names of members this attempt already verified). */
    suspend fun completeBurstBatch(request: RepairBurstConsentRequest, resultCode: Int,
        stillReviewed: () -> Boolean, onVerified: (RepairBurstReceipt) -> Unit = {}): RepairBurstBatchResult =
        withRepairCompletionLock(MediaBatchRuntime.queueLock, { cancelBurstBatch(request) }) withLock@ {
        val review = request.review
        val receipts = review.photos.map { RepairBurstReceipt(it.uri.toString(), null) }.toMutableList()
        var stop = RepairBurstStop.REFUSED
        fun result() = RepairBurstBatchResult(receipts.toList(), stop)
        if (pendingBurst !== request) return@withLock result()
        pendingBurst = null
        var activeIndex: Int? = null
        val completed = ArrayList<RepairSnapshot>(receipts.size)
        val expectedMetadata = review.metadata.toMutableMap()
        suspend fun currentSelection(): Boolean =
            withContext(Dispatchers.Main.immediate) { stillReviewed() }
        try {
            if (resultCode != Activity.RESULT_OK || !currentSelection() ||
                !MediaBatchRuntime.ownsIndexReservation(request.owner) ||
                review.photos.any { !hasWriteGrant(it.uri) } || !freshBatch(review) ||
                !currentSelection() || review.photos.any { !hasWriteGrant(it.uri) }) return@withLock result()
            for ((index, photo) in review.photos.withIndex()) {
                if (!currentSelection() || !MediaBatchRuntime.ownsIndexReservation(request.owner) ||
                    !hasWriteGrant(photo.uri)) {
                    stop = RepairBurstStop.REVIEW_CHANGED
                    return@withLock result()
                }
                val state = review.batch.stateAfter(completed)
                val step = state?.next
                if (state == null || step == null || step.plan.before.uri != photo.uri.toString() ||
                    !step.reviewed.file.matchesReviewed(photo) ||
                    dao.hasUnresolvedRepairJournal() ||
                    dao.hasDateRefreshConflict(step.plan.before.uri, step.plan.before.rowId, step.plan.before.volume) ||
                    !liveBatchSnapshot(state, step.reviewed, step.plan.before) ||
                    !RepairReindexMetadata.stillExact(context, expectedMetadata)) {
                    stop = RepairBurstStop.EVIDENCE_CHANGED
                    return@withLock result()
                }
                activeIndex = index
                val port = RepairAndroidPort(context, dao, request.owner, step.plan,
                    consentLive = { hasWriteGrant(photo.uri) }, reviewStillCurrent = stillReviewed,
                    renameReviewed = step.reviewed,
                    renameMetadata = expectedMetadata[photo.uri.toString()],
                    renamePeers = expectedMetadata - photo.uri.toString(),
                    otherRenameFilesExact = { otherTrackedExact(state, step.reviewed) })
                val executed = executeRepairPlan(step.plan, step.reviewed, port)
                if (executed != RepairExecutionResult.VERIFIED) {
                    receipts[index] = RepairBurstReceipt(photo.uri.toString(), executed)
                    activeIndex = null
                    stop = RepairBurstStop.ITEM_STOPPED
                    return@withLock result()
                }
                // A durable per-item terminal is not yet a verified batch
                // receipt. Keep the active item unresolved through readback,
                // including exceptions/cancellation, and never retry it.
                receipts[index] = RepairBurstReceipt(photo.uri.toString(), RepairExecutionResult.UNRESOLVED)
                receipts[index] = receipts[index].verifyTerminal {
                    val returned = port.verifiedRenameReturn() ?: return@verifyTerminal false
                    completed += returned.first
                    expectedMetadata[photo.uri.toString()] = returned.second
                    val after = review.batch.stateAfter(completed) ?: return@verifyTerminal false
                    liveBatchSnapshot(after, returned.first, step.plan.before) &&
                        RepairReindexMetadata.stillExact(context, expectedMetadata)
                }
                activeIndex = null
                if (receipts[index].result != RepairExecutionResult.VERIFIED) {
                    stop = RepairBurstStop.EVIDENCE_CHANGED
                    return@withLock result()
                }
                // Report only after actual terminal journal and independent
                // post-item proof. An invalidated review stops later items.
                withContext(Dispatchers.Main.immediate) { onVerified(receipts[index]) }
            }
            stop = if (review.batch.stateAfter(completed)?.let { it.next == null } == true)
                RepairBurstStop.COMPLETE else RepairBurstStop.EVIDENCE_CHANGED
            result()
        } catch (cancelled: CancellationException) {
            activeIndex?.let { index ->
                receipts[index] = receipts[index].copy(result = RepairExecutionResult.UNRESOLVED)
            }
            stop = RepairBurstStop.INTERRUPTED
            throw cancelled
        } catch (_: Exception) {
            activeIndex?.let { index ->
                receipts[index] = receipts[index].copy(result = RepairExecutionResult.UNRESOLVED)
            }
            stop = RepairBurstStop.INTERRUPTED
            result()
        } finally {
            val outcome = result()
            MediaBatchRuntime.finish(request.owner, outcome.completionMessage(), outcome.allVerified)
        }
    }

    suspend fun cancelBurstBatch(request: RepairBurstConsentRequest) {
        // Activity destruction may call this from an already cancelled scope.
        // Release only an unconsumed request; an active attempt owns its fence.
        withContext(NonCancellable) {
            MediaBatchRuntime.queueLock.withLock {
                if (pendingBurst !== request) return@withLock
                pendingBurst = null
                MediaBatchRuntime.finish(request.owner, "Burst ungroup cancelled. No write requested.")
            }
        }
    }

    /** Call from the actual Activity result while the exact granting Activity
     * remains alive. Cancellation consumes the token. A stale/duplicate result
     * cannot release another request or authorize any provider operation. */
    suspend fun complete(request: RepairConsentRequest, resultCode: Int,
        stillReviewed: () -> Boolean): RepairExecutionResult =
        withRepairCompletionLock(MediaBatchRuntime.queueLock, { cancel(request) }) withLock@ {
            if (pending !== request) return@withLock RepairExecutionResult.REFUSED
            pending = null
            val review = request.review
            val current = { currentSingleReview(review, stillReviewed) }
            var result = RepairExecutionResult.REFUSED
            try {
                if (resultCode != Activity.RESULT_OK || !isReviewCurrent(current) ||
                    !MediaBatchRuntime.ownsIndexReservation(request.owner) ||
                    !hasWriteGrant(review) || !freshReview(review) ||
                    !isReviewCurrent(current) || !hasWriteGrant(review)) return@withLock result
                val port = RepairAndroidPort(context, dao, request.owner, review.plan,
                    consentLive = { hasWriteGrant(review) }, reviewStillCurrent = current,
                    writeMtime = timestampWriter,
                    reindexMetadata = review.reindexMetadata.takeIf { providerReindexEnabled },
                    reindexReviewed = review.snapshot.takeIf { review.plan.providerReindex },
                    renameReviewed = review.snapshot.takeIf { review.plan.targetName != null },
                    renameMetadata = review.renameMetadata, renamePeers = review.renamePeers)
                result = executeRepairPlan(review.plan, review.snapshot, port)
                result
            } catch (cancelled: CancellationException) {
                result = RepairExecutionResult.UNRESOLVED
                throw cancelled
            } catch (_: Exception) {
                result = RepairExecutionResult.UNRESOLVED
                result
            } finally {
                val message = when (result) {
                    RepairExecutionResult.REFUSED -> "Photo repair was not started. Review again."
                    RepairExecutionResult.UNCHANGED -> "Photo repair was not started. File unchanged."
                    RepairExecutionResult.VERIFIED -> "Selected photo repair verified in Android MediaStore."
                    RepairExecutionResult.UNRESOLVED -> "Photo repair could not be verified. Photo changes are paused if recovery is required."
                }
                MediaBatchRuntime.finish(request.owner, message, result == RepairExecutionResult.VERIFIED)
            }
        }

    suspend fun cancel(request: RepairConsentRequest) {
        withContext(NonCancellable) {
            MediaBatchRuntime.queueLock.withLock {
                if (pending !== request) return@withLock
                pending = null
                MediaBatchRuntime.finish(request.owner, "Photo repair cancelled. No write requested.")
            }
        }
    }
}
