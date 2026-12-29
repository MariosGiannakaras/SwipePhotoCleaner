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
import com.marios.swipephotocleaner.core.distinctRepairFileIdentities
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

/** Fixed diagnostic labels only, emitted by disposable debug builds. No
 * URI, path, timestamp, metadata, exception message or authorization data.
 * Diagnostics must never alter a repair result or request another read. */
internal inline fun logDateBatchDiagnostic(context: Context, message: () -> String) {
    try {
        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            android.util.Log.i("SPC_DATE_BATCH", message())
    } catch (_: Exception) {
        // Best effort; a diagnostic failure cannot affect the repair.
    }
}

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

/** Exact approved Date reindex reviews only: no timestamp fallback, no
 * manual-day mutation, no inferred instant or duplicate physical file. */
internal class RepairDateBatchReview internal constructor(reviews: List<RepairReview>, val zone: ZoneId) {
    val reviews = reviews.toList()

    fun valid(): Boolean {
        if (reviews.size !in 1..MAX_DATE_REPAIR_BATCH ||
            reviews.any { !it.plan.providerReindex || it.dateZone != zone || !it.valid() } ||
            reviews.map { it.photo.uri }.toSet().size != reviews.size ||
            !distinctRepairFileIdentities(reviews.map { it.plan.before }) ||
            reviews.map { it.plan.before.volume to it.plan.before.version }.toSet().size != 1) return false
        // Every selected item in one directory must refer to the same
        // original inventory, not observations from different catalog epochs.
        return reviews.groupBy { it.plan.before.absolutePath.substringBeforeLast('/') }
            .values.all { group -> group.map { it.snapshot.inventory }.distinct().size == 1 }
    }
}

internal class RepairDateConsentRequest internal constructor(
    val intent: PendingIntent, internal val owner: String, internal val review: RepairDateBatchReview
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

/** Single in-memory review/consent lifecycle, shared with physical Move/Trash
 * reservation. Never persist or replay a request after Activity/process loss.
 * The visible Activity must deliver its actual result and keep its grant
 * alive until completion. The provider reindex path is opt-in by the
 * calling workflow; exact evidence and native consent are always required. */
internal class RepairConsentCoordinator(
    private val context: Context,
    private val dao: OrganizerDao,
    private val providerReindexEnabled: Boolean = false,
    private val timestampWriter: (suspend (RepairFileEvidence, Long) -> Boolean)? = null
) {
    private val reader = RepairInventoryReader(context)
    private var pending: RepairConsentRequest? = null
    private var pendingBurst: RepairBurstConsentRequest? = null
    private var pendingDate: RepairDateConsentRequest? = null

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

    /** Gather exactly the eligible rows from the explicitly reviewed scan.
     * Reject a partially unavailable or mixed selection instead of silently
     * dropping it. No provider write or consent during this preview. */
    suspend fun previewDateBatch(rows: List<DateRepairRow>, zone: ZoneId,
        stillReviewed: () -> Boolean = { true }): RepairDateBatchReview? {
        val selected = rows.toList()
        if (!providerReindexEnabled || zone != ZoneId.systemDefault() ||
            selected.size !in 1..MAX_DATE_REPAIR_BATCH ||
            selected.map { it.photo.uri }.toSet().size != selected.size ||
            selected.any { it.indexProtected || !it.hasIndexRefreshEvidence() }) return null
        val reviews = ArrayList<RepairReview>(selected.size)
        for (row in selected) {
            currentCoroutineContext().ensureActive()
            if (!isReviewCurrent(stillReviewed)) return null
            reviews += previewDate(row, zone) ?: return null
        }
        if (!isReviewCurrent(stillReviewed)) return null
        return RepairDateBatchReview(reviews, zone).takeIf { it.valid() && zone == ZoneId.systemDefault() }
    }

    private suspend fun freshDateBatch(review: RepairDateBatchReview,
        stillReviewed: (() -> Boolean)? = null): Boolean {
        if (!providerReindexEnabled || review.zone != ZoneId.systemDefault() ||
            !review.valid() || dao.hasUnresolvedRepairJournal()) return false
        for (item in review.reviews) {
            currentCoroutineContext().ensureActive()
            if (stillReviewed != null && !isReviewCurrent(stillReviewed)) return false
            if (!freshReview(item)) return false
        }
        return review.zone == ZoneId.systemDefault()
    }

    suspend fun previewBurst(photo: GalleryPhoto): RepairReview? = previewBurst(photo) {}

    // Fixed diagnostic labels from the same read-only attempt, not a second
    // provider observation. Production callers keep the no-op observer.
    private suspend fun previewBurst(photo: GalleryPhoto,
        onRefusal: (String) -> Unit): RepairReview? {
        fun refused(reason: String): RepairReview? {
            onRefusal(reason)
            return null
        }
        val sequence = BurstNames.parse(photo.name)?.takeIf { it.sequence.startsWith("samsung:") }
            ?: return refused("name")
        val snapshot = reader.snapshot(photo.uri, protectBurstPeers = true) ?: return refused("inventory")
        val peers = snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
            .filter { it.sequence == sequence.sequence }
        if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1)
            return refused("group")
        val target = RepairMutationPolicy.ungroupName(photo.name,
            snapshot.inventory.diskNames + snapshot.inventory.indexedNames.values) ?: return refused("target")
        val metadata = RepairReindexMetadata.read(context, photo.uri) ?: return refused("metadata")
        val peersMetadata = RepairReindexMetadata.readFiles(context, snapshot.inventory.protectedPeers)
            ?: return refused("peer-metadata")
        val review = RepairReview(photo, snapshot, RepairRecoveryPlan(snapshot.file, targetName = target),
            renameMetadata = metadata, renamePeers = peersMetadata)
        if (!review.valid()) return refused("review")
        return review.takeIf { freshReview(it, onRefusal) }
    }

    /** Gather all selected original reviews before any member is renamed.
     * The common batch proof refuses mixed/stale groups and collision drift. */
    suspend fun previewBurstBatch(photos: List<GalleryPhoto>): RepairBurstBatchReview? =
        previewBurstBatch(photos) {}

    internal suspend fun previewBurstBatch(photos: List<GalleryPhoto>,
        onRefusal: (String) -> Unit): RepairBurstBatchReview? {
        fun refused(reason: String): RepairBurstBatchReview? {
            onRefusal(reason)
            return null
        }
        val selected = photos.toList()
        if (selected.size !in 1..RepairBurstBatch.MAX_SELECTED ||
            selected.map { it.uri }.toSet().size != selected.size) return refused("selection")
        val steps = ArrayList<RepairBurstStep>(selected.size)
        val metadata = linkedMapOf<String, RepairReindexMetadata>()
        for ((index, photo) in selected.withIndex()) {
            val review = previewBurst(photo) { onRefusal("item-$index:$it") } ?: return null
            steps += RepairBurstStep(review.plan, review.snapshot)
            val observed = review.renamePeers + (photo.uri.toString() to
                (review.renameMetadata ?: return refused("missing-reviewed-metadata")))
            for ((key, value) in observed) {
                val previous = metadata.put(key, value)
                if (previous != null && previous != value) return refused("cross-item-metadata")
            }
        }
        val batch = RepairBurstBatch.create(steps) ?: return refused("batch-plan")
        val result = RepairBurstBatchReview(selected, batch, metadata)
        return if (result.valid()) result else refused("batch-review")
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

    private suspend fun freshReview(review: RepairReview, onRefusal: (String) -> Unit = {}): Boolean {
        fun refused(reason: String): Boolean {
            onRefusal(reason)
            return false
        }
        if (!review.valid()) return refused("fresh-review")
        if (dao.hasUnresolvedRepairJournal()) return refused("fresh-journal")
        if (dao.hasDateRefreshConflict(review.plan.before.uri, review.plan.before.rowId, review.plan.before.volume))
            return refused("fresh-conflict")
        if (review.dateZone != null) {
            if (review.dateZone != ZoneId.systemDefault()) return refused("fresh-zone")
            val row = DateRepairReader(context).scan(listOf(review.photo), DateRepairScope(),
                review.dateZone, includeHistory = false) { _, _ -> }.rows.singleOrNull()
                ?: return refused("fresh-date-row")
            if (row.status != DateMetadataStatus.READ ||
                indexRefreshTarget(row.assessment, row.xmpIncomplete) != review.plan.targetCaptureMs)
                return refused("fresh-date-target")
        } else {
            // Validate independently of a possibly forged or stale review.
            val sequence = BurstNames.parse(review.photo.name) ?: return refused("fresh-name")
            val peers = review.snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
                .filter { it.sequence == sequence.sequence }
            if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1 ||
                RepairMutationPolicy.ungroupName(review.photo.name, review.snapshot.inventory.diskNames +
                    review.snapshot.inventory.indexedNames.values) != review.plan.targetName)
                return refused("fresh-group-target")
        }
        if (review.plan.targetName != null) {
            if (RepairReindexMetadata.read(context, review.photo.uri) != review.renameMetadata)
                return refused("fresh-metadata")
            if (!RepairReindexMetadata.stillExact(context, review.renamePeers)) return refused("fresh-peer-metadata")
        }
        if (review.plan.providerReindex && (!providerReindexEnabled ||
            RepairReindexMetadata.read(context, review.photo.uri) != review.reindexMetadata))
            return refused("fresh-reindex-metadata")
        if (reader.snapshot(review.photo.uri, review.plan.before,
                protectBurstPeers = review.plan.targetName != null) != review.snapshot) return refused("fresh-inventory")
        if (review.plan.providerReindex &&
            RepairReindexMetadata.read(context, review.photo.uri) != review.reindexMetadata)
            return refused("fresh-final-reindex")
        if (review.plan.targetName != null) {
            if (RepairReindexMetadata.read(context, review.photo.uri) != review.renameMetadata)
                return refused("fresh-final-metadata")
            if (!RepairReindexMetadata.stillExact(context, review.renamePeers))
                return refused("fresh-final-peer-metadata")
        }
        return true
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
            if (pending != null || pendingBurst != null || pendingDate != null ||
                (review.plan.providerReindex && !providerReindexEnabled) ||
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
        if (pending != null || pendingBurst != null || pendingDate != null ||
            !isReviewCurrent(stillReviewed)) return@withLock null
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

    /** One native request for the entire exact selected Date batch. A stale
     * or duplicate result cannot consume or release a different request. */
    suspend fun requestDateBatch(review: RepairDateBatchReview,
        stillReviewed: () -> Boolean): RepairDateConsentRequest? = MediaBatchRuntime.queueLock.withLock {
        currentCoroutineContext().ensureActive()
        val current = { review.zone == ZoneId.systemDefault() && stillReviewed() }
        if (pending != null || pendingBurst != null || pendingDate != null || !providerReindexEnabled ||
            !review.valid() || !isReviewCurrent(current)) return@withLock null
        val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock null
        try {
            if (!MediaBatchRuntime.ownsIndexReservation(owner) ||
                !freshDateBatch(review, current) || !isReviewCurrent(current)) return@withLock null
            currentCoroutineContext().ensureActive()
            val intent = MediaStore.createWriteRequest(context.contentResolver, review.reviews.map { it.photo.uri })
            currentCoroutineContext().ensureActive()
            RepairDateConsentRequest(intent, owner, review).also { pendingDate = it }
        } finally {
            if (pendingDate?.owner != owner)
                MediaBatchRuntime.finish(owner, "Date repair was not requested. Review again.")
        }
    }

    /** Consume only the live exact request, retaining the reservation through
     * all native writes and the final read-only terminal proof. The callback
     * is provisional per-item progress; the returned result is authoritative.
     * No retry or fallback after an uncertain item. */
    suspend fun completeDateBatch(request: RepairDateConsentRequest, resultCode: Int,
        stillReviewed: () -> Boolean, onVerified: suspend (RepairDateReceipt) -> Unit = {},
        onFinished: (RepairDateBatchResult) -> Unit = {},
        stopBeforeNext: () -> Boolean = { false }): RepairDateBatchResult =
        withRepairCompletionLock(MediaBatchRuntime.queueLock, { cancelDateBatch(request) }) withLock@ {
            val review = request.review
            val uris = review.reviews.map { it.photo.uri.toString() }
            if (pendingDate !== request) return@withLock RepairDateBatchResult(
                uris.map { RepairDateReceipt(it, null) }, RepairDateBatchStop.REFUSED)
            pendingDate = null
            val batch = RepairDateBatchExecution(uris, if (resultCode == Activity.RESULT_OK)
                RepairDateBatchStop.REFUSED else RepairDateBatchStop.CONSENT_DENIED_OR_CANCELLED)
            val ports = arrayOfNulls<RepairAndroidPort>(uris.size)
            val current = { providerReindexEnabled && review.zone == ZoneId.systemDefault() && stillReviewed() }
            suspend fun currentItem(index: Int): Boolean {
                fun refused(reason: String): Boolean {
                    logDateBatchDiagnostic(context) { "item=$index current=$reason" }
                    return false
                }
                if (!MediaBatchRuntime.ownsIndexReservation(request.owner)) return refused("reservation")
                if (!hasWriteGrant(review.reviews[index])) return refused("grant")
                if (!isReviewCurrent(current)) return refused("review")
                return true
            }
            try {
                batch.run(
                    preflight = {
                        resultCode == Activity.RESULT_OK && isReviewCurrent(current) &&
                            MediaBatchRuntime.ownsIndexReservation(request.owner) &&
                            review.reviews.all { hasWriteGrant(it) } && freshDateBatch(review) &&
                            isReviewCurrent(current) && review.reviews.all { hasWriteGrant(it) }
                    },
                    current = { currentItem(it) },
                    beforeItem = { index ->
                        freshReview(review.reviews[index]) { reason ->
                            logDateBatchDiagnostic(context) { "item=$index before=$reason" }
                        }
                    },
                    execute = { index ->
                        val item = review.reviews[index]
                        val port = RepairAndroidPort(context, dao, request.owner, item.plan,
                            consentLive = { hasWriteGrant(item) }, reviewStillCurrent = current,
                            reindexMetadata = item.reindexMetadata, reindexReviewed = item.snapshot,
                            journalOperationId = repairHistoryJournalId(request.owner, index))
                        ports[index] = port
                        executeRepairPlan(item.plan, item.snapshot, port).also { result ->
                            logDateBatchDiagnostic(context) { "item=$index execute=${result.name} ${port.dateDiagnosticState()}" }
                        }
                    },
                    verifyTerminal = { index ->
                        (ports[index]?.verifiedReindexReturn() != null).also { verified ->
                            logDateBatchDiagnostic(context) { "item=$index terminal=$verified" }
                        }
                    },
                    onVerified = { receipt ->
                        withContext(Dispatchers.Main.immediate) { onVerified(receipt) }
                    },
                    stopBeforeNext = stopBeforeNext)
            } finally {
                val outcome = batch.outcome()
                logDateBatchDiagnostic(context) {
                    "stop=${outcome.stop.name} results=" +
                        outcome.receipts.joinToString(",") { it.result?.name ?: "NOT_ATTEMPTED" }
                }
                MediaBatchRuntime.finish(request.owner, outcome.completionMessage(), outcome.allVerified)
                // Publish the exact partial/uncertain result even if the
                // Activity's execution scope was cancelled. No provider work.
                withContext(NonCancellable + Dispatchers.Main.immediate) { onFinished(outcome) }
            }
        }

    suspend fun cancelDateBatch(request: RepairDateConsentRequest) {
        withContext(NonCancellable) {
            MediaBatchRuntime.queueLock.withLock {
                if (pendingDate !== request) return@withLock
                pendingDate = null
                MediaBatchRuntime.finish(request.owner, "Date repair cancelled. No write requested.")
            }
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
        stillReviewed: () -> Boolean, onVerified: suspend (RepairBurstReceipt) -> Unit = {},
        onFinished: (RepairBurstBatchResult) -> Unit = {},
        stopBeforeNext: () -> Boolean = { false }): RepairBurstBatchResult =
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
        var finalPort: RepairAndroidPort? = null
        suspend fun currentSelection(): Boolean =
            withContext(Dispatchers.Main.immediate) { stillReviewed() }
        try {
            if (resultCode != Activity.RESULT_OK) {
                stop = RepairBurstStop.CONSENT_DENIED_OR_CANCELLED
                return@withLock result()
            }
            if (!currentSelection() ||
                !MediaBatchRuntime.ownsIndexReservation(request.owner) ||
                review.photos.any { !hasWriteGrant(it.uri) } || !freshBatch(review) ||
                !currentSelection() || review.photos.any { !hasWriteGrant(it.uri) }) return@withLock result()
            for ((index, photo) in review.photos.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (stopBeforeNext()) {
                    stop = RepairBurstStop.USER_STOPPED
                    return@withLock result()
                }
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
                currentCoroutineContext().ensureActive()
                // Stop omits further items; it never changes the reviewed
                // selection/grant or the currently executing durable intent.
                if (stopBeforeNext()) {
                    stop = RepairBurstStop.USER_STOPPED
                    return@withLock result()
                }
                activeIndex = index
                val port = RepairAndroidPort(context, dao, request.owner, step.plan,
                    consentLive = { hasWriteGrant(photo.uri) }, reviewStillCurrent = stillReviewed,
                    renameReviewed = step.reviewed,
                    renameMetadata = expectedMetadata[photo.uri.toString()],
                    renamePeers = expectedMetadata - photo.uri.toString(),
                    renamePeerFiles = state.trackedFiles - photo.uri.toString(),
                    journalOperationId = repairHistoryJournalId(request.owner, index))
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
                finalPort = port
                if (index != receipts.lastIndex)
                    withContext(Dispatchers.Main.immediate) { onVerified(receipts[index]) }
            }
            // The final progress callback is not the final proof. Re-observe
            // the entire tracked set, directory and last durable return once
            // more, with no subsequent write or progress callback. A failed
            // group proof cannot identify which provisional receipt drifted.
            val exact = verifyCompletedBurstReceipts(receipts, beforeProof = {
                withContext(Dispatchers.Main.immediate) { onVerified(receipts.last()) }
            }) {
                val state = review.batch.stateAfter(completed) ?: return@verifyCompletedBurstReceipts false
                val last = finalPort?.verifiedRenameReturn() ?: return@verifyCompletedBurstReceipts false
                state.next == null && last.first == completed.lastOrNull() &&
                    last.second == expectedMetadata[last.first.file.uri] &&
                    MediaBatchRuntime.ownsIndexReservation(request.owner) &&
                    liveBatchSnapshot(state, last.first, review.batch.steps.last().plan.before) &&
                    RepairReindexMetadata.stillExact(context, expectedMetadata) &&
                    MediaBatchRuntime.ownsIndexReservation(request.owner)
            }
            stop = if (exact) RepairBurstStop.COMPLETE else RepairBurstStop.EVIDENCE_CHANGED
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
            withContext(NonCancellable + Dispatchers.Main.immediate) { onFinished(outcome) }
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
                    renameMetadata = review.renameMetadata, renamePeers = review.renamePeers,
                    timestampReviewed = review.snapshot.takeIf { review.plan.temporaryMtimeMs != null })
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
