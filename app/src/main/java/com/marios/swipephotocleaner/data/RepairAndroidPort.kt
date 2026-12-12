package com.marios.swipephotocleaner.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.RepairExecutionPort
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.RepairSnapshot
import com.marios.swipephotocleaner.core.RepairObservation
import com.marios.swipephotocleaner.core.observeRepair
import com.marios.swipephotocleaner.core.reindexEvidenceFingerprint
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Android adapter for the journaled execution policy. The caller must own
 * queueLock for the entire attempt and a process-local index reservation.
 * No URI grant is acquired here; the supplied proof must be live. A date
 * mtime writer is injected rather than silently using an unverified path
 * write for another application's file. No production feature is enabled. */
internal class RepairAndroidPort(
    private val context: Context,
    private val dao: OrganizerDao,
    private val owner: String,
    private val plan: RepairRecoveryPlan,
    private val consentLive: () -> Boolean,
    private val writeMtime: (suspend (RepairFileEvidence, Long) -> Boolean)? = null,
    private val reindexMetadata: RepairReindexMetadata? = null,
    private val reindexReviewed: RepairSnapshot? = null
) : RepairExecutionPort {
    private val id = UUID.randomUUID().toString()
    private val uri = Uri.parse(plan.before.uri)
    private val inventory = RepairInventoryReader(context)
    private val resolver = context.contentResolver
    private var prepared = false
    private val reindexFingerprint = reindexReviewed?.let { reviewed ->
        reindexMetadata?.takeIf { it.uri == plan.before.uri && it.valid() }?.let { metadata ->
            if (reviewed.file == plan.before)
                reindexEvidenceFingerprint(plan, reviewed.inventory, metadata.values) else null
        }
    }

    override suspend fun authorized(): Boolean =
        plan.valid() && MediaBatchRuntime.ownsIndexReservation(owner) && consentLive() &&
            mediaReadAccess(context, MediaKind.PHOTO) == MediaAccess.FULL &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (if (plan.providerReindex) reindexFingerprint != null && reindexMetadata?.let { it.uri == plan.before.uri && it.valid() } == true &&
                reindexReviewed?.file == plan.before && reindexReviewed.inventory.validFor(plan.before)
             else plan.targetName != null || writeMtime != null) &&
            !dao.hasDateRefreshConflict(plan.before.uri, plan.before.rowId, plan.before.volume)

    override suspend fun snapshot(): RepairSnapshot? {
        if (plan.providerReindex && (reindexMetadata == null ||
            RepairReindexMetadata.read(context, uri) != reindexMetadata)) return null
        val observed = inventory.snapshot(uri, plan.before, protectBurstPeers = plan.targetName != null)
            ?: return null
        if (plan.providerReindex && RepairReindexMetadata.read(context, uri) != reindexMetadata) return null
        return observed
    }

    override suspend fun prepare(): Boolean {
        if (prepared || !authorized()) return false
        val now = System.currentTimeMillis()
        return dao.prepareRepairJournal(RepairJournalEntry.prepared(id, plan, now, reindexFingerprint))
            .also { prepared = it }
    }

    override suspend fun advance(from: String, to: String): Boolean {
        if (!prepared) return false
        val current = dao.repairJournalFor(id) ?: return false
        if (current.plan() != plan || current.stage != from ||
            current.reindexEvidenceFingerprint != reindexFingerprint) return false
        if (to != "UNCHANGED" && !authorized()) return false
        return dao.advanceRepairJournal(id, from, to, maxOf(current.updatedAtMs, System.currentTimeMillis()))
    }

    private suspend fun exactIntent(expected: RepairFileEvidence, stage: String): Boolean {
        currentCoroutineContext().ensureActive()
        val entry = dao.repairJournalFor(id) ?: return false
        return prepared && entry.plan() == plan && entry.stage == stage &&
            entry.reindexEvidenceFingerprint == reindexFingerprint &&
            authorized() && snapshot()?.file == expected && authorized()
    }

    override suspend fun setMtime(expected: RepairFileEvidence, millis: Long): Boolean =
        withContext(Dispatchers.IO) {
            val writer = writeMtime ?: return@withContext false
            val stage = when (millis) {
                plan.temporaryMtimeMs -> "TOUCH_INTENT"
                plan.before.mtimeMs -> "RESTORE_INTENT"
                else -> return@withContext false
            }
            if (plan.providerReindex || plan.targetName != null || !exactIntent(expected, stage)) return@withContext false
            writer(expected, millis)
        }

    override suspend fun rename(expected: RepairFileEvidence, name: String): Boolean =
        withContext(Dispatchers.IO) {
            if (name != plan.targetName || expected != plan.before ||
                !exactIntent(expected, "RENAME_INTENT")) return@withContext false
            val current = snapshot() ?: return@withContext false
            if (current.file != expected || current.inventory.expectedAfter(plan) == null ||
                !authorized()) return@withContext false
            // Only DISPLAY_NAME of the exact approved row; never a direct
            // filesystem rename, replacement, copy or delete fallback.
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            }, null, null) == 1
        }

    /** Single already-published row update. Keep the durable intent on
     * failure, exception, cancellation or any uncertain readback. Never
     * switch to timestamp mutation or retry. This is opt-in diagnostics only. */
    override suspend fun reindex(expected: RepairFileEvidence): Boolean =
        withContext(Dispatchers.IO) {
            if (!plan.providerReindex || expected != plan.before ||
                !exactIntent(expected, "REINDEX_INTENT")) return@withContext false
            val before = snapshot() ?: return@withContext false
            if (before != reindexReviewed || before.file != expected || !authorized() ||
                reindexEvidenceFingerprint(plan, before.inventory, requireNotNull(reindexMetadata).values) !=
                    reindexFingerprint) return@withContext false
            currentCoroutineContext().ensureActive()
            val count = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            val immediate = snapshot()
            delay(1_500)
            val settled = snapshot()
            count == 1 && immediate != null && immediate == settled &&
                immediate.inventory == before.inventory &&
                observeRepair(plan, immediate.file, scannerMayBeOutstanding = false) ==
                    RepairObservation.INTENDED_STATE_OBSERVED && authorized()
        }

    override suspend fun scan(expected: RepairFileEvidence): Boolean =
        withContext(Dispatchers.IO) {
            val stage = when (expected.mtimeMs) {
                plan.temporaryMtimeMs -> "FIRST_SCAN_INTENT"
                plan.before.mtimeMs -> "RESTORE_SCAN_INTENT"
                else -> return@withContext false
            }
            if (plan.providerReindex || plan.targetName != null || !exactIntent(expected, stage)) return@withContext false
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
            callback?.first == expected.absolutePath && callback.second == uri
        }
}

/** PREPARED is the only stage provably preceding a possible write. Recover
 * it read-only after restart, never automatically resume a touched file or
 * infer scanner completion. Caller holds the same global queueLock. */
internal suspend fun closeUnstartedRepair(context: Context, dao: OrganizerDao,
    entry: RepairJournalEntry): Boolean {
    if (entry.stage != "PREPARED" || !entry.plan().valid() ||
        MediaBatchRuntime.busy.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty()) return false
    val current = RepairEvidenceReader(context).read(Uri.parse(entry.photoUri))
    if (current != entry.plan().before || dao.repairJournalFor(entry.operationId) != entry ||
        MediaBatchRuntime.busy.value || MediaBatchRuntime.awaitingConsent.value.isNotEmpty()) return false
    return dao.advanceRepairJournal(entry.operationId, "PREPARED", "UNCHANGED",
        maxOf(entry.updatedAtMs, System.currentTimeMillis()))
}
