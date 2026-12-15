package com.marios.swipephotocleaner.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.validReindexEvidenceFingerprint
import com.marios.swipephotocleaner.core.renameReceiptPeerUris

/** Durable, non-authorizing write-ahead record. No saved consent or auto-replay.
 * Unknown stages are deliberately nonterminal; never replace an existing row. */
@Entity(tableName = "repair_journal")
data class RepairJournalEntry(
    @PrimaryKey val operationId: String,
    val photoUri: String, val sourceRowId: Long, val volume: String, val folder: String,
    val name: String, val absolutePath: String, val mime: String,
    val sourceVersion: String, val addedGeneration: Long, val generation: Long,
    val addedMs: Long, val captureMs: Long?, val modifiedMs: Long,
    val size: Long, val device: Long, val inode: Long, val mtimeMs: Long, val sha256: String,
    val targetCaptureMs: Long?, val temporaryMtimeMs: Long?, val targetName: String?,
    val stage: String, val createdAtMs: Long, val updatedAtMs: Long,
    val reindexEvidenceFingerprint: String? = null,
    val reindexReturnedGeneration: Long? = null,
    val renameReturnedEvidence: String? = null
) {
    internal fun plan() = RepairRecoveryPlan(
        RepairFileEvidence(photoUri, sourceRowId, volume, folder, name, absolutePath, mime,
            sourceVersion, addedGeneration, generation, addedMs, captureMs, modifiedMs,
            size, device, inode, mtimeMs, sha256), targetCaptureMs, temporaryMtimeMs, targetName)

    private fun validEvidenceBinding(plan: RepairRecoveryPlan): Boolean =
        if (plan.providerReindex) validReindexEvidenceFingerprint(reindexEvidenceFingerprint)
        else reindexEvidenceFingerprint == null

    internal fun isNew(): Boolean = operationId.isNotBlank() && createdAtMs > 0 &&
        createdAtMs == updatedAtMs && stage == RepairJournalStage.PREPARED.name &&
        plan().valid() && validEvidenceBinding(plan()) && reindexReturnedGeneration == null && renameReturnedEvidence == null

    internal fun permitsTransition(next: String, returnedGeneration: Long? = null,
        returnedRenameEvidence: String? = null): Boolean {
        val plan = plan()
        if (!plan.valid() || operationId.isBlank() || createdAtMs <= 0 || updatedAtMs < createdAtMs) return false
        val from = RepairJournalStage.entries.firstOrNull { it.name == stage } ?: return false
        val to = RepairJournalStage.entries.firstOrNull { it.name == next } ?: return false
        if (from in setOf(RepairJournalStage.UNRESOLVED, RepairJournalStage.VERIFIED, RepairJournalStage.UNCHANGED)) return false
        // The returned generation is captured once, alongside the actual
        // successful provider return and exact settled observation.
        val recordingReturn = from == RepairJournalStage.REINDEX_INTENT && to == RepairJournalStage.REINDEX_RETURNED
        if (recordingReturn) {
            if (!plan.providerReindex || reindexReturnedGeneration != null ||
                returnedGeneration == null || returnedGeneration < generation) return false
        } else if (returnedGeneration != null) return false
        val recordingRename = from == RepairJournalStage.RENAME_INTENT && to == RepairJournalStage.RENAME_RETURNED
        if (recordingRename) {
            if (renameReturnedEvidence != null || renameReceiptPeerUris(plan, returnedRenameEvidence) == null) return false
        } else if (returnedRenameEvidence != null) return false
        if (to == RepairJournalStage.UNRESOLVED) return true
        if (from == RepairJournalStage.RENAME_RETURNED) {
            if (renameReceiptPeerUris(plan, renameReturnedEvidence) == null) return false
        } else if (renameReturnedEvidence != null) return false
        if (from == RepairJournalStage.REINDEX_RETURNED) {
            if (!plan.providerReindex || reindexReturnedGeneration == null ||
                reindexReturnedGeneration < generation) return false
        } else if (reindexReturnedGeneration != null) return false
        // Legacy rows lack the original reviewed evidence. Never promote
        // an old/corrupt intent or returned stage to VERIFIED. PREPARED
        // alone can still be closed by the existing read-only no-write path.
        if (from == RepairJournalStage.PREPARED && to == RepairJournalStage.UNCHANGED) return true
        if (!validEvidenceBinding(plan)) return false
        return when (from) {
            RepairJournalStage.PREPARED -> to == RepairJournalStage.UNCHANGED ||
                to == when {
                    targetName != null -> RepairJournalStage.RENAME_INTENT
                    plan.providerReindex -> RepairJournalStage.REINDEX_INTENT
                    else -> RepairJournalStage.TOUCH_INTENT
                }
            RepairJournalStage.REINDEX_INTENT -> plan.providerReindex && to == RepairJournalStage.REINDEX_RETURNED
            RepairJournalStage.REINDEX_RETURNED -> plan.providerReindex && to == RepairJournalStage.VERIFIED
            RepairJournalStage.TOUCH_INTENT -> temporaryMtimeMs != null && to == RepairJournalStage.FIRST_SCAN_INTENT
            RepairJournalStage.FIRST_SCAN_INTENT -> temporaryMtimeMs != null && to == RepairJournalStage.FIRST_SCAN_RETURNED
            RepairJournalStage.FIRST_SCAN_RETURNED -> temporaryMtimeMs != null && to == RepairJournalStage.RESTORE_INTENT
            RepairJournalStage.RESTORE_INTENT -> temporaryMtimeMs != null && to == RepairJournalStage.RESTORE_SCAN_INTENT
            RepairJournalStage.RESTORE_SCAN_INTENT -> temporaryMtimeMs != null && to == RepairJournalStage.RESTORE_SCAN_RETURNED
            RepairJournalStage.RESTORE_SCAN_RETURNED -> temporaryMtimeMs != null && to == RepairJournalStage.VERIFIED
            RepairJournalStage.RENAME_INTENT -> targetName != null && to == RepairJournalStage.RENAME_RETURNED
            RepairJournalStage.RENAME_RETURNED -> targetName != null && to == RepairJournalStage.VERIFIED
            else -> false
        }
    }

    companion object {
        internal fun prepared(id: String, plan: RepairRecoveryPlan, nowMs: Long,
            reindexEvidenceFingerprint: String? = null): RepairJournalEntry {
            val b = plan.before
            return RepairJournalEntry(id, b.uri, b.rowId, b.volume, b.folder, b.name, b.absolutePath,
                b.mime, b.version, b.addedGeneration, b.generation, b.addedMs, b.captureMs, b.modifiedMs,
                b.size, b.device, b.inode, b.mtimeMs, b.sha256, plan.targetCaptureMs, plan.temporaryMtimeMs,
                plan.targetName, RepairJournalStage.PREPARED.name, nowMs, nowMs, reindexEvidenceFingerprint)
        }
    }
}

/** INTENT means the external operation may have started, not that it succeeded.
 * RETURNED requires actual scanner completion evidence, and VERIFIED requires
 * exact fresh readback/inventory and local-state reconciliation by the caller. */
internal enum class RepairJournalStage {
    PREPARED, TOUCH_INTENT, FIRST_SCAN_INTENT, FIRST_SCAN_RETURNED,
    RESTORE_INTENT, RESTORE_SCAN_INTENT, RESTORE_SCAN_RETURNED, RENAME_INTENT, RENAME_RETURNED,
    REINDEX_INTENT, REINDEX_RETURNED, UNRESOLVED, VERIFIED, UNCHANGED
}
