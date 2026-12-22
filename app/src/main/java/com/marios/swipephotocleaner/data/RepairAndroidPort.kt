package com.marios.swipephotocleaner.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.RepairExecutionPort
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairObservation
import com.marios.swipephotocleaner.core.observeRepair
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.RepairSnapshot
import com.marios.swipephotocleaner.core.reindexEvidenceFingerprint
import com.marios.swipephotocleaner.core.matchesReturnedReindex
import com.marios.swipephotocleaner.core.renameReceiptPeerUris
import com.marios.swipephotocleaner.core.renameReturnedReceipt
import com.marios.swipephotocleaner.core.renameReceiptFits
import com.marios.swipephotocleaner.core.timestampTransitionMatches
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

/** Android adapter for the journaled execution policy. The caller must own
 * queueLock for the entire attempt and a process-local index reservation.
 * No URI grant is acquired here; the supplied proof must be live. A date
 * mtime writer is injected rather than silently using an unverified path
 * write for another application's file. Every write remains subject to
 * the reviewed plan, live grant and durable journal. */
internal class RepairAndroidPort(
    private val context: Context,
    private val dao: OrganizerDao,
    private val owner: String,
    private val plan: RepairRecoveryPlan,
    private val consentLive: () -> Boolean,
    private val reviewStillCurrent: () -> Boolean,
    private val writeMtime: (suspend (RepairFileEvidence, Long) -> Boolean)? = null,
    private val reindexMetadata: RepairReindexMetadata? = null,
    private val reindexReviewed: RepairSnapshot? = null,
    private val renameReviewed: RepairSnapshot? = null,
    // Checks tracked collision files outside this frame's own peer set.
    // These are never renamed by this port; the same proof is valid after
    // the selected item returns and before its durable terminal receipt.
    private val otherRenameFilesExact: (suspend () -> Boolean)? = null,
    private val renameMetadata: RepairReindexMetadata? = null,
    private val renamePeers: Map<String, RepairReindexMetadata> = emptyMap(),
    private val timestampReviewed: RepairSnapshot? = null,
    private val renamePeerFiles: Map<String, RepairFileEvidence> = renameReviewed?.inventory?.protectedPeers.orEmpty(),
    journalOperationId: String? = null
) : RepairExecutionPort {
    private val id = journalOperationId ?: UUID.randomUUID().toString()
    private val uri = Uri.parse(plan.before.uri)
    private val inventory = RepairInventoryReader(context)
    private val resolver = context.contentResolver
    private var prepared = false
    private var preparedSnapshot: RepairSnapshot? = null
    private var timestampStageSnapshot: RepairSnapshot? = null
    // Exact row produced by this attempt, not a later adopted database row.
    private var expectedJournal: RepairJournalEntry? = null
    // In-memory only; the durable journal is the cross-process replay fence.
    // All access is serialized by the caller's global queue lock.
    private val attemptedStages = mutableSetOf<String>()
    private val returnedStages = mutableSetOf<String>()
    private var returnedRename: RepairSnapshot? = null
    private var returnedRenameMetadata: RepairReindexMetadata? = null
    private var returnedReindex: RepairSnapshot? = null
    private val reindexFingerprint = reindexReviewed?.let { reviewed ->
        reindexMetadata?.takeIf { it.matchesFile(plan.before) }?.let { metadata ->
            if (reviewed.file == plan.before)
                reindexEvidenceFingerprint(plan, reviewed.inventory, metadata.values) else null
        }
    }

    // Future UI callers may read main-thread selection state. Never treat a
    // stale review as fresh solely because Android still holds a URI grant.
    override suspend fun initialReviewCurrent(): Boolean =
        withContext(Dispatchers.Main.immediate) { reviewStillCurrent() }

    override suspend fun authorized(): Boolean =
        plan.valid() && MediaBatchRuntime.ownsIndexReservation(owner) && consentLive() &&
            mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (if (plan.providerReindex) reindexFingerprint != null && reindexMetadata?.matchesFile(plan.before) == true &&
                reindexReviewed?.file == plan.before && reindexReviewed.inventory.validFor(plan.before)
             else if (plan.targetName != null) renameReviewed?.file == plan.before &&
                 renameReviewed.inventory.expectedAfter(plan) != null &&
                 renameMetadata?.matchesFile(plan.before) == true &&
                 renamePeers.size <= 127 && plan.before.uri !in renamePeers &&
                 renameReviewed.inventory.protectedPeers.all { (key, file) -> renamePeers[key]?.matchesFile(file) == true } &&
                 renamePeerFiles.keys == renamePeers.keys &&
                 renameReviewed.inventory.protectedPeers.all { (key, file) -> renamePeerFiles[key] == file } &&
                 renamePeerFiles.all { (key, file) -> renamePeers[key]?.matchesFile(file) == true }
             else writeMtime != null && timestampReviewed?.file == plan.before &&
                 timestampReviewed.inventory.validFor(plan.before)) &&
            !dao.hasDateRefreshConflict(plan.before.uri, plan.before.rowId, plan.before.volume)

    override suspend fun snapshot(): RepairSnapshot? {
        if (plan.providerReindex && (reindexMetadata == null ||
            RepairReindexMetadata.read(context, uri) != reindexMetadata)) {
            logDateBatchDiagnostic(context) { "port snapshot=metadata-before" }
            return null
        }
        val observed = inventory.snapshot(uri, plan.before, protectBurstPeers = plan.targetName != null) { reason ->
            if (plan.providerReindex) logDateBatchDiagnostic(context) { "port snapshot=$reason" }
        } ?: return null
        if (plan.providerReindex && (reindexMetadata?.matchesFile(observed.file) != true ||
            RepairReindexMetadata.read(context, uri) != reindexMetadata)) {
            logDateBatchDiagnostic(context) { "port snapshot=metadata-after" }
            return null
        }
        return observed
    }

    private suspend fun outsideRenameFilesCurrent(): Boolean {
        if (otherRenameFilesExact?.invoke() == false) return false
        val local = renameReviewed?.inventory?.protectedPeers.orEmpty()
        val reader = RepairEvidenceReader(context)
        for ((key, file) in renamePeerFiles) {
            if (key !in local && reader.read(Uri.parse(key)) != file) return false
        }
        return true
    }

    private fun returnedRenameReceipt(): String? {
        val returned = returnedRename ?: return null
        val metadata = returnedRenameMetadata ?: return null
        return renameReturnedReceipt(plan, returned, renamePeerFiles,
            (renamePeers + (uri.toString() to metadata)).mapValues { it.value.values })
    }

    override suspend fun prepare(): Boolean {
        if (prepared || !initialReviewCurrent() || !authorized()) return false
        // Bind the exact untouched directory at preparation, not a later
        // observation after an intent or provider side effect.
        val before = snapshot() ?: return false
        if (before.file != plan.before || before.inventory.expectedAfter(plan) == null ||
            (plan.targetName != null && (before != renameReviewed ||
                RepairReindexMetadata.read(context, uri) != renameMetadata ||
                !RepairReindexMetadata.stillExact(context, renamePeers) || !outsideRenameFilesCurrent() ||
                !renameReceiptFits(plan, before, renamePeerFiles,
                    (renamePeers + (uri.toString() to (renameMetadata ?: return false))).mapValues { it.value.values }))) ||
            (plan.providerReindex && before != reindexReviewed) ||
            (plan.temporaryMtimeMs != null && before != timestampReviewed) ||
            !initialReviewCurrent() || !authorized()) return false
        val now = System.currentTimeMillis()
        val entry = RepairJournalEntry.prepared(id, plan, now, reindexFingerprint)
        return dao.prepareRepairJournal(entry).also { inserted ->
            prepared = inserted
            if (inserted) {
                preparedSnapshot = before
                if (plan.temporaryMtimeMs != null) timestampStageSnapshot = before
                expectedJournal = entry
            }
        }
    }

    override suspend fun advance(from: String, to: String): Boolean {
        if (!prepared) return false
        val current = expectedJournal ?: return false
        if (dao.repairJournalFor(id) != current || current.plan() != plan || current.stage != from ||
            current.reindexEvidenceFingerprint != reindexFingerprint) return false
        if (to != "UNCHANGED" && (!authorized() ||
                (from == "PREPARED" && !initialReviewCurrent()))) return false
        if (to == "UNCHANGED" && (from != "PREPARED" ||
                attemptedStages.isNotEmpty() || snapshot() != preparedSnapshot ||
                (plan.targetName != null && (RepairReindexMetadata.read(context, uri) != renameMetadata ||
                    !RepairReindexMetadata.stillExact(context, renamePeers) || !outsideRenameFilesCurrent())))) return false
        if (from in setOf("TOUCH_INTENT", "FIRST_SCAN_INTENT", "RESTORE_INTENT",
                "RESTORE_SCAN_INTENT", "RENAME_INTENT", "REINDEX_INTENT") &&
            to != "UNRESOLVED" && from !in returnedStages) return false
        var renameEvidence: String? = null
        if (plan.targetName != null && (to == "RENAME_RETURNED" || to == "VERIFIED")) {
            val returned = returnedRename ?: return false
            val metadata = returnedRenameMetadata ?: return false
            if ((to == "RENAME_RETURNED" && from != "RENAME_INTENT") ||
                (to == "VERIFIED" && from != "RENAME_RETURNED") ||
                RepairReindexMetadata.read(context, uri) != metadata ||
                snapshot() != returned || RepairReindexMetadata.read(context, uri) != metadata ||
                !RepairReindexMetadata.stillExact(context, renamePeers) ||
                !outsideRenameFilesCurrent() || !authorized()) return false
            val proof = returnedRenameReceipt() ?: return false
            if (to == "RENAME_RETURNED") renameEvidence = proof
            else if (current.renameReturnedEvidence != proof) return false
        }
        // A successful timestamp writer or exact scanner callback does not
        // itself prove the new indexed/physical state. Independently bind
        // every forward transition to the observation from this attempt.
        var nextTimestampSnapshot: RepairSnapshot? = null
        if (plan.temporaryMtimeMs != null && to != "UNCHANGED" && to != "UNRESOLVED") {
            val reviewed = timestampReviewed ?: return false
            val previous = timestampStageSnapshot ?: return false
            val observed = snapshot() ?: return false
            if (!timestampTransitionMatches(plan, reviewed, previous, observed, from, to) || !authorized()) return false
            nextTimestampSnapshot = observed
        }
        var generation: Long? = null
        if (plan.providerReindex && (to == "REINDEX_RETURNED" || to == "VERIFIED")) {
            val returned = returnedReindex ?: return false
            if (snapshot() != returned || !authorized()) return false
            if (to == "REINDEX_RETURNED") generation = returned.file.generation
            else if (current.reindexReturnedGeneration != returned.file.generation) return false
        }
        val now = maxOf(current.updatedAtMs, System.currentTimeMillis())
        return dao.advanceRepairJournal(id, from, to, now, generation, expectedRow = current,
            returnedRenameEvidence = renameEvidence)
            .also { advanced ->
                if (advanced) {
                    expectedJournal = current.copy(stage = to, updatedAtMs = now,
                        reindexReturnedGeneration = generation ?: current.reindexReturnedGeneration,
                        renameReturnedEvidence = renameEvidence ?: current.renameReturnedEvidence)
                    if (nextTimestampSnapshot != null) timestampStageSnapshot = nextTimestampSnapshot
                }
            }
    }

    private suspend fun exactIntent(expected: RepairFileEvidence, stage: String): RepairSnapshot? {
        currentCoroutineContext().ensureActive()
        val entry = expectedJournal ?: return null
        if (!prepared || stage in attemptedStages || entry.plan() != plan || entry.stage != stage ||
            entry.reindexEvidenceFingerprint != reindexFingerprint ||
            entry.reindexReturnedGeneration != null || entry.renameReturnedEvidence != null ||
            dao.unresolvedRepairJournals() != listOf(entry) || !authorized()) return null
        val observed = snapshot() ?: return null
        val before = preparedSnapshot ?: return null
        return observed.takeIf { it.file == expected && it.inventory == before.inventory &&
            (plan.temporaryMtimeMs == null || it == timestampStageSnapshot) && authorized() }
    }

    private suspend fun beginAttempt(stage: String): Boolean {
        currentCoroutineContext().ensureActive()
        val entry = expectedJournal ?: return false
        if (entry.stage != stage || !authorized() ||
            dao.unresolvedRepairJournals() != listOf(entry)) return false
        currentCoroutineContext().ensureActive()
        return attemptedStages.add(stage)
    }

    override suspend fun setMtime(expected: RepairFileEvidence, millis: Long): Boolean =
        withContext(Dispatchers.IO) {
            val writer = writeMtime ?: return@withContext false
            val stage = when (millis) {
                plan.temporaryMtimeMs -> "TOUCH_INTENT"
                plan.before.mtimeMs -> "RESTORE_INTENT"
                else -> return@withContext false
            }
            if (plan.providerReindex || plan.targetName != null ||
                exactIntent(expected, stage) == null) return@withContext false
            if (stage == "TOUCH_INTENT" && (!initialReviewCurrent() || !authorized())) return@withContext false
            if (!beginAttempt(stage)) return@withContext false
            writer(expected, millis).also { if (it) returnedStages.add(stage) }
        }

    override suspend fun rename(expected: RepairFileEvidence, name: String): Boolean =
        withContext(Dispatchers.IO) {
            if (name != plan.targetName || expected != plan.before) return@withContext false
            val stage = "RENAME_INTENT"
            if (!outsideRenameFilesCurrent()) return@withContext false
            val current = exactIntent(expected, stage) ?: return@withContext false
            val finalInventory = current.inventory.expectedAfter(plan) ?: return@withContext false
            val metadata = renameMetadata ?: return@withContext false
            if (current != renameReviewed || !initialReviewCurrent() || !authorized() ||
                !RepairReindexMetadata.stillExact(context, renamePeers) ||
                RepairReindexMetadata.read(context, uri) != metadata ||
                !outsideRenameFilesCurrent() ||
                !initialReviewCurrent() || !authorized() || !beginAttempt(stage)) return@withContext false
            // Only DISPLAY_NAME of the exact approved row; never a direct
            // filesystem rename, replacement, copy or delete fallback.
            val count = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            }, null, null)
            val immediate = snapshot()
            val immediateMetadata = RepairReindexMetadata.read(context, uri)
            val immediatePeersExact = RepairReindexMetadata.stillExact(context, renamePeers) &&
                outsideRenameFilesCurrent()
            delay(1_500)
            val settled = snapshot()
            val settledMetadata = RepairReindexMetadata.read(context, uri)
            if (count != 1 || immediate == null || immediate != settled ||
                immediateMetadata == null || immediateMetadata != settledMetadata ||
                !immediateMetadata.matchesFile(immediate.file) || !immediatePeersExact ||
                !RepairReindexMetadata.stillExact(context, renamePeers) || !outsideRenameFilesCurrent() ||
                !metadata.matchesRename(immediateMetadata, expected.name, name) ||
                immediate.inventory != finalInventory ||
                observeRepair(plan, immediate.file, scannerMayBeOutstanding = false) !=
                    RepairObservation.INTENDED_STATE_OBSERVED || !authorized()) return@withContext false
            returnedRename = immediate
            returnedRenameMetadata = immediateMetadata
            returnedStages.add(stage)
            true
        }

    /** Only this live port's exact observed successful return plus its own
     * durable terminal journal can extend an approved batch. Not a replay or
     * current-provider proof; the batch caller independently re-reads state. */
    suspend fun verifiedRenameReturn(): Pair<RepairSnapshot, RepairReindexMetadata>? {
        if (plan.targetName == null || "RENAME_INTENT" !in returnedStages) return null
        val returned = returnedRename ?: return null
        val metadata = returnedRenameMetadata ?: return null
        if (RepairReindexMetadata.read(context, uri) != metadata ||
            !RepairReindexMetadata.stillExact(context, renamePeers) || !outsideRenameFilesCurrent()) return null
        val entry = dao.repairJournalFor(id) ?: return null
        return (returned to metadata).takeIf { entry == expectedJournal && entry.stage == "VERIFIED" && entry.plan() == plan &&
            entry.reindexEvidenceFingerprint == null && entry.reindexReturnedGeneration == null &&
            entry.renameReturnedEvidence != null && entry.renameReturnedEvidence == returnedRenameReceipt() }
    }

    /** Read-only exact receipt from this port's own successful reindex.
     * Used after each Date batch item and again after later selected writes.
     * No grant acquisition or replay; an absent or drifted row is not success. */
    suspend fun verifiedReindexReturn(): RepairSnapshot? {
        fun refused(reason: String): RepairSnapshot? {
            logDateBatchDiagnostic(context) { "port terminal=$reason" }
            return null
        }
        if (!plan.providerReindex || "REINDEX_INTENT" !in returnedStages ||
            !MediaBatchRuntime.ownsIndexReservation(owner)) return refused("not-returned-or-reservation")
        val returned = returnedReindex ?: return refused("missing-return")
        val entry = expectedJournal ?: return refused("missing-journal")
        val metadata = reindexMetadata ?: return refused("missing-metadata")
        if (entry.stage != "VERIFIED" || entry.plan() != plan ||
            entry.reindexEvidenceFingerprint != reindexFingerprint ||
            entry.reindexReturnedGeneration != returned.file.generation) return refused("journal-contract")
        if (dao.repairJournalFor(id) != entry) return refused("journal-before")
        if (snapshot() != returned) return refused("snapshot-drift")
        if (!matchesReturnedReindex(plan, entry.reindexEvidenceFingerprint, entry.reindexReturnedGeneration,
                returned, metadata.values, scannerMayBeOutstanding = MediaBatchRuntime.indexCompletionPending.value))
            return refused("returned-proof")
        if (dao.repairJournalFor(id) != entry) return refused("journal-after")
        if (!MediaBatchRuntime.ownsIndexReservation(owner)) return refused("reservation-lost")
        return returned
    }

    /** In-memory stage names/booleans only, no additional provider or Room read. */
    fun dateDiagnosticState(): String =
        "journal=${expectedJournal?.stage ?: "NONE"} attempted=${"REINDEX_INTENT" in attemptedStages} returned=${"REINDEX_INTENT" in returnedStages}"

    /** Single already-published row update. Keep the durable intent on
     * failure, exception, cancellation or any uncertain readback. Never
     * switch to timestamp mutation or retry. This is opt-in diagnostics only. */
    override suspend fun reindex(expected: RepairFileEvidence): Boolean =
        withContext(Dispatchers.IO) {
            fun refused(reason: String): Boolean {
                logDateBatchDiagnostic(context) { "port reindex=$reason" }
                return false
            }
            if (!plan.providerReindex || expected != plan.before) return@withContext refused("plan")
            val stage = "REINDEX_INTENT"
            val before = exactIntent(expected, stage) ?: return@withContext refused("exact-intent")
            if (before != reindexReviewed || before.file != expected ||
                reindexEvidenceFingerprint(plan, before.inventory, requireNotNull(reindexMetadata).values) !=
                    reindexFingerprint) return@withContext refused("reviewed-evidence")
            if (!initialReviewCurrent()) return@withContext refused("review")
            if (!authorized()) return@withContext refused("authorization")
            if (!beginAttempt(stage)) return@withContext refused("attempt")
            val count = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            if (count != 1) return@withContext refused("provider-count")
            val generation = RepairEvidenceReader(context).awaitReindexReadiness(
                uri, expected, requireNotNull(plan.targetCaptureMs)) { reason ->
                logDateBatchDiagnostic(context) { "port readiness=$reason" }
            } ?: return@withContext refused("return-not-quiet")
            if (!authorized()) return@withContext refused("authorization-before-proof")
            val first = snapshot() ?: return@withContext refused("first-proof-missing")
            if (first.inventory != before.inventory) return@withContext refused("inventory")
            if (!matchesReturnedReindex(plan, reindexFingerprint, generation,
                    first, requireNotNull(reindexMetadata).values, scannerMayBeOutstanding = false))
                return@withContext refused("returned-proof")
            delay(1_500)
            val settled = snapshot()
            if (first != settled) return@withContext refused("settled-drift")
            if (!authorized()) return@withContext refused("authorization-after")
            returnedReindex = first
            returnedStages.add(stage)
            true
        }

    override suspend fun scan(expected: RepairFileEvidence): Boolean =
        withContext(Dispatchers.IO) {
            val stage = when (expected.mtimeMs) {
                plan.temporaryMtimeMs -> "FIRST_SCAN_INTENT"
                plan.before.mtimeMs -> "RESTORE_SCAN_INTENT"
                else -> return@withContext false
            }
            if (plan.providerReindex || plan.targetName != null ||
                exactIntent(expected, stage) == null || !beginAttempt(stage)) return@withContext false
            val callback = withTimeoutOrNull(20_000L) {
                suspendCancellableCoroutine<Pair<String?, Uri?>?> { continuation ->
                    if (!continuation.isActive) return@suspendCancellableCoroutine
                    val token = MediaBatchRuntime.beginIndexRequest(owner)
                    if (token == null) {
                        continuation.resume(null)
                        return@suspendCancellableCoroutine
                    }
                    val delivered = AtomicBoolean(false)
                    // Even a synchronous exception might follow dispatch.
                    // Keep the reservation until actual callback or process
                    // death; the durable intent then fences future operations.
                    MediaScannerConnection.scanFile(context, arrayOf(expected.absolutePath), null) { path, result ->
                        if (delivered.compareAndSet(false, true)) {
                            MediaBatchRuntime.completeIndexRequest(owner, token)
                            if (continuation.isActive) continuation.resume(path to result)
                        }
                    }
                }
            }
            (callback?.first == expected.absolutePath && callback.second == uri)
                .also { if (it) returnedStages.add(stage) }
        }
}

/** PREPARED is the only stage provably preceding a possible write. Recover
 * it read-only after restart, never automatically resume a touched file or
 * infer scanner completion. Caller holds the same global queueLock. */
internal suspend fun closeUnstartedRepair(context: Context, dao: OrganizerDao,
    entry: RepairJournalEntry, stillCurrent: () -> Boolean = { true }): Boolean {
    if (!stillCurrent() || entry.stage != "PREPARED" || !entry.permitsTransition("UNCHANGED") ||
        MediaBatchRuntime.busy.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty() ||
        dao.unresolvedRepairJournals() != listOf(entry)) return false
    val current = RepairEvidenceReader(context).read(Uri.parse(entry.photoUri))
    if (current != entry.plan().before || !stillCurrent() ||
        MediaBatchRuntime.busy.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty()) return false
    currentCoroutineContext().ensureActive()
    return dao.closeObservedUnstartedRepair(entry, maxOf(entry.updatedAtMs, System.currentTimeMillis()))
}

/** Opt-in read-only recovery of a previously returned provider reindex.
 * REINDEX_RETURNED records a successful synchronous call and two exact
 * observations. An intent, legacy row, changed generation, hidden owner,
 * missing permission or possible outstanding scanner stays unresolved.
 * Startup may invoke this read-only route after exact singleton selection.
 * No URI grant, provider update, scan, timestamp write, retry or rollback. */
internal suspend fun reconcileReturnedReindex(context: Context, dao: OrganizerDao,
    entry: RepairJournalEntry, stillCurrent: () -> Boolean = { true }): Boolean = MediaBatchRuntime.queueLock.withLock {
    val plan = entry.plan()
    if (!stillCurrent() || entry.stage != "REINDEX_RETURNED" || !entry.permitsTransition("VERIFIED") ||
        !plan.providerReindex || MediaBatchRuntime.indexCompletionPending.value ||
        dao.unresolvedRepairJournals() != listOf(entry)) return@withLock false
    val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock false
    var closed = false
    try {
        suspend fun ready(): Boolean = stillCurrent() && MediaBatchRuntime.ownsIndexReservation(owner) &&
            mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            dao.unresolvedRepairJournals() == listOf(entry) &&
            dao.repairJournalFor(entry.operationId) == entry &&
            !dao.hasDateRefreshConflict(entry.photoUri, entry.sourceRowId, entry.volume) &&
            stillCurrent()
        val uri = Uri.parse(entry.photoUri)
        val reader = RepairInventoryReader(context)
        suspend fun observation(): Pair<RepairSnapshot, RepairReindexMetadata>? {
            if (!ready()) return null
            val metadata = RepairReindexMetadata.read(context, uri) ?: return null
            val snapshot = reader.snapshot(uri, plan.before) ?: return null
            if (!metadata.matchesFile(snapshot.file) ||
                RepairReindexMetadata.read(context, uri) != metadata || !ready() ||
                !matchesReturnedReindex(plan, entry.reindexEvidenceFingerprint, entry.reindexReturnedGeneration,
                    snapshot, metadata.values, scannerMayBeOutstanding = MediaBatchRuntime.indexCompletionPending.value))
                return null
            return snapshot to metadata
        }
        val first = observation() ?: return@withLock false
        delay(1_500)
        val second = observation() ?: return@withLock false
        if (first != second || !ready()) return@withLock false
        currentCoroutineContext().ensureActive()
        closed = dao.closeObservedReturnedReindex(entry, maxOf(entry.updatedAtMs, System.currentTimeMillis()))
        closed
    } finally {
        MediaBatchRuntime.finish(owner, if (closed) "Previous photo repair verified in Android MediaStore."
            else "Previous photo repair remains unresolved.", closed)
    }
}

/** Same-incarnation read-only recovery of a previously returned rename.
 * The durable proof binds every selected/collision peer, including outside
 * the current frame's peer scope. Never rename, replay, grant or infer a
 * successful operation from an intent or a changed mount. */
internal suspend fun reconcileReturnedRename(context: Context, dao: OrganizerDao,
    entry: RepairJournalEntry, stillCurrent: () -> Boolean = { true }): Boolean = MediaBatchRuntime.queueLock.withLock {
    val plan = entry.plan()
    if (!stillCurrent() || entry.stage != "RENAME_RETURNED" || !entry.permitsTransition("VERIFIED") ||
        MediaBatchRuntime.indexCompletionPending.value || dao.unresolvedRepairJournals() != listOf(entry))
        return@withLock false
    val peerUris = renameReceiptPeerUris(plan, entry.renameReturnedEvidence) ?: return@withLock false
    val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock false
    var closed = false
    try {
        suspend fun ready(): Boolean = stillCurrent() && MediaBatchRuntime.ownsIndexReservation(owner) &&
            mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            dao.unresolvedRepairJournals() == listOf(entry) && dao.repairJournalFor(entry.operationId) == entry &&
            !dao.hasDateRefreshConflict(entry.photoUri, entry.sourceRowId, entry.volume) && stillCurrent()
        val uri = Uri.parse(entry.photoUri)
        val reader = RepairInventoryReader(context)
        val evidenceReader = RepairEvidenceReader(context)
        suspend fun observation(): String? {
            if (!ready()) return null
            val snapshot = reader.snapshot(uri, plan.before, protectBurstPeers = true) ?: return null
            if (!peerUris.containsAll(snapshot.inventory.protectedPeers.keys)) return null
            val peers = snapshot.inventory.protectedPeers.toMutableMap()
            for (key in peerUris - peers.keys) {
                currentCoroutineContext().ensureActive()
                peers[key] = evidenceReader.read(Uri.parse(key)) ?: return null
            }
            val metadata = RepairReindexMetadata.readFiles(context, peers + (entry.photoUri to snapshot.file))
                ?: return null
            val proof = renameReturnedReceipt(plan, snapshot, peers, metadata.mapValues { it.value.values })
            if (proof != entry.renameReturnedEvidence ||
                reader.snapshot(uri, plan.before, protectBurstPeers = true) != snapshot ||
                !RepairReindexMetadata.stillExact(context, metadata)) return null
            for (key in peerUris - snapshot.inventory.protectedPeers.keys)
                if (evidenceReader.read(Uri.parse(key)) != peers[key]) return null
            return proof?.takeIf { ready() }
        }
        val first = observation() ?: return@withLock false
        delay(1_500)
        val second = observation() ?: return@withLock false
        if (first != second || !ready()) return@withLock false
        currentCoroutineContext().ensureActive()
        closed = dao.closeObservedReturnedRename(entry, maxOf(entry.updatedAtMs, System.currentTimeMillis()))
        closed
    } finally {
        MediaBatchRuntime.finish(owner, if (closed) "Previous burst rename verified in Android MediaStore."
            else "Previous photo repair remains unresolved.", closed)
    }
}

/** Startup reconciliation is not a new operation or an authorization to write
 * media. A multiple-row journal is inconsistent and stays fenced. Never hold
 * queueLock while calling returned repair recovery (it acquires that lock
 * and rechecks the exact durable row itself). A true result means only that
 * no unresolved repair remains, not that any particular mutation succeeded. */
internal suspend fun reconcileInterruptedRepairs(context: Context, dao: OrganizerDao,
    expected: RepairJournalEntry? = null, stillCurrent: () -> Boolean = { true }): Boolean {
    val returned = MediaBatchRuntime.queueLock.withLock {
        if (!stillCurrent()) return@withLock null
        val entry = dao.unresolvedRepairJournals().singleOrNull() ?: return@withLock null
        if (!stillCurrent() || (expected != null && entry != expected)) return@withLock null
        when (entry.stage) {
            "PREPARED" -> {
                closeUnstartedRepair(context, dao, entry, stillCurrent)
                null
            }
            "REINDEX_RETURNED", "RENAME_RETURNED" -> entry
            else -> null
        }
    }
    if (returned != null) {
        if (returned.stage == "RENAME_RETURNED") reconcileReturnedRename(context, dao, returned, stillCurrent)
        else reconcileReturnedReindex(context, dao, returned, stillCurrent)
    }
    return MediaBatchRuntime.queueLock.withLock { !dao.hasUnresolvedRepairJournal() }
}

/** An explicit fresh gallery/verification request may re-observe one existing
 * recoverable row after access is restored. Never adopt a replacement row
 * or repeat a provider operation. Null means no eligible recheck was started;
 * false means the journal remains fenced. Ordinary observer/resume refreshes
 * must not schedule this entry point. */
internal suspend fun recheckInterruptedRepairOnRefresh(context: Context, dao: OrganizerDao,
    stillCurrent: () -> Boolean): Boolean? {
    val entry = MediaBatchRuntime.queueLock.withLock {
        if (!stillCurrent() || MediaBatchRuntime.busy.value ||
            MediaBatchRuntime.awaitingConsent.value.isNotEmpty()) return null
        val unresolved = dao.unresolvedRepairJournals()
        if (!stillCurrent() || unresolved.isEmpty()) return null
        unresolved.singleOrNull()?.takeIf {
            it.stage == "PREPARED" || it.stage == "REINDEX_RETURNED" || it.stage == "RENAME_RETURNED"
        } ?: return false
    }
    return reconcileInterruptedRepairs(context, dao, expected = entry, stillCurrent = stillCurrent)
}
