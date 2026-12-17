package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.OperationReceipt
import com.marios.swipephotocleaner.data.RepairHistorySnapshot
import java.text.DateFormat
import java.util.Date

internal data class OperationHistoryCard(val key: String, val title: String, val summary: String,
    val updatedAt: Long, val details: List<String>)

private fun historyLabel(value: String) = value.replace('_', ' ').lowercase()
private fun historyDate(ms: Long?) = ms?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "Unknown"

internal fun operationHistoryCards(moves: List<OperationReceipt>, repairs: RepairHistorySnapshot?): List<OperationHistoryCard> {
    val result = moves.map { receipt ->
        OperationHistoryCard(receipt.batchId, if (receipt.isTrash) "Trash" else receipt.destinationPath ?: "Folder move · destination unknown",
            "${receipt.verified}/${receipt.total} verified · ${receipt.status}", receipt.updatedAt,
            listOf(if (receipt.isTrash) "Move to Trash" else "Move to folder", "${receipt.processed}/${receipt.total} checked",
                "${receipt.total - receipt.processed} not checked; final state not established"))
    }.toMutableList()
    val journal = repairs?.journal.orEmpty().associateBy { it.operationId }
    val linked = repairs?.items.orEmpty().mapTo(hashSetOf()) { it.operationId }
    repairs?.items.orEmpty().groupBy { it.batchId }.forEach { (batch, items) ->
        val ordered = items.sortedBy { it.position }
        val verified = ordered.count { it.outcome == "VERIFIED" }
        val counts = ordered.groupingBy { it.outcome ?: "UNKNOWN" }.eachCount()
        val summary = "$verified/${ordered.size} verified" + counts.filterKeys { it != "VERIFIED" }
            .entries.joinToString("") { " · ${it.value} ${historyLabel(it.key)}" }
        val details = listOf(ordered.first().stopReason?.let(::historyLabel) ?: "Final outcome not recorded") +
            ordered.map { item ->
                val change = if (item.targetName != null) "New name: ${item.targetName}"
                    else "${historyDate(item.beforeCaptureMs)} → ${historyDate(item.targetCaptureMs)}"
                val observed = journal[item.operationId]?.let { " · journal: ${historyLabel(it.stage)}" }.orEmpty()
                "${item.name} · ${item.folder}\n$change\n${historyLabel(item.outcome ?: "UNKNOWN")}$observed"
            }
        result += OperationHistoryCard("repair:$batch", if (ordered.first().kind == "DATE") "Date Repair" else "Burst Ungroup",
            summary, ordered.maxOf { it.updatedAtMs }, details)
    }
    journal.values.filterNot { it.operationId in linked }.forEach { entry ->
        result += OperationHistoryCard("journal:${entry.operationId}", if (entry.targetName != null) "Burst Ungroup" else "Date Repair",
            "Journal: ${historyLabel(entry.stage)} · final batch result unavailable", entry.updatedAtMs,
            listOf("${entry.name} · ${entry.folder}", entry.targetName?.let { "New name: $it" }
                ?: "${historyDate(entry.captureMs)} → ${historyDate(entry.targetCaptureMs)}"))
    }
    return result.sortedWith(compareByDescending<OperationHistoryCard> { it.updatedAt }.thenBy { it.key })
}
