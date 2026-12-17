package com.marios.swipephotocleaner.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.marios.swipephotocleaner.core.RepairRecoveryPlan

/** Presentation-only attempt history. Never used to authorize, replay or recover a write. */
@Entity(tableName = "repair_operation_history", indices = [Index(value = ["batchId", "position"], unique = true)])
data class RepairHistoryItem(
    @PrimaryKey val operationId: String,
    val batchId: String, val position: Int, val kind: String,
    val photoUri: String, val name: String, val folder: String,
    val beforeCaptureMs: Long?, val targetCaptureMs: Long?, val targetName: String?,
    val phase: String, val outcome: String?, val stopReason: String?,
    val createdAtMs: Long, val updatedAtMs: Long
)

data class RepairHistorySnapshot(val items: List<RepairHistoryItem>, val journal: List<RepairJournalEntry>)

internal fun repairHistoryJournalId(batchId: String, position: Int): String = "batch:$batchId:$position"

internal fun repairHistoryRows(batchId: String, kind: RepairBatchKind,
    plans: List<RepairRecoveryPlan>, now: Long = System.currentTimeMillis()): List<RepairHistoryItem> {
    require(plans.isNotEmpty() && plans.map { it.before.uri }.distinct().size == plans.size)
    return plans.mapIndexed { index, plan ->
        RepairHistoryItem(repairHistoryJournalId(batchId, index), batchId, index, kind.name,
            plan.before.uri, plan.before.name, plan.before.folder, plan.before.captureMs,
            plan.targetCaptureMs, plan.targetName, "AWAITING_CONSENT", null, null, now, now)
    }
}
