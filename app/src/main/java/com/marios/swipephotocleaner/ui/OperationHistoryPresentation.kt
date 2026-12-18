package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.OperationReceipt
import com.marios.swipephotocleaner.data.RepairHistorySnapshot
import com.marios.swipephotocleaner.data.RepairHistoryItem
import com.marios.swipephotocleaner.data.RepairJournalEntry
import com.marios.swipephotocleaner.core.formatIndexedMediaDate
import java.time.ZoneId

internal data class OperationHistoryCard(val key: String, val title: String, val summary: String,
    val updatedAt: Long, val details: List<String>)

private fun historyLabel(value: String) = value.replace('_', ' ').lowercase()
private fun historyDate(ms: Long?) = formatIndexedMediaDate(ms, ZoneId.systemDefault())

/** Journal evidence is about a particular item, not the batch's final result. */
private fun RepairHistoryItem.matchesJournal(entry: RepairJournalEntry): Boolean =
    operationId == entry.operationId && photoUri == entry.photoUri && name == entry.name &&
        folder == entry.folder && beforeCaptureMs == entry.captureMs &&
        targetCaptureMs == entry.targetCaptureMs && targetName == entry.targetName

private fun RepairHistoryItem.displayOutcome(entry: RepairJournalEntry?): String {
    if (phase != "FINAL") return "UNKNOWN"
    return when (outcome) {
        "VERIFIED" -> if (entry?.stage == "VERIFIED") "VERIFIED" else "UNKNOWN"
        "REFUSED", "UNCHANGED", "UNRESOLVED", "NOT_ATTEMPTED" -> outcome
        else -> "UNKNOWN"
    }
}

internal fun operationHistoryCards(moves: List<OperationReceipt>, repairs: RepairHistorySnapshot?): List<OperationHistoryCard> {
    val result = moves.map { receipt ->
        OperationHistoryCard(receipt.batchId, if (receipt.isTrash) "Trash" else receipt.destinationPath ?: "Folder move · destination unknown",
            "${receipt.verified}/${receipt.total} verified · ${receipt.status}", receipt.updatedAt,
            buildList {
                add(if (receipt.isTrash) "Move to Trash" else "Move to folder")
                add("${receipt.processed}/${receipt.total} checked")
                if (receipt.processed > receipt.verified)
                    add("${receipt.processed - receipt.verified} checked but not verified")
                if (receipt.total > receipt.processed)
                    add("${receipt.total - receipt.processed} without a recorded check; final state not established")
            })
    }.toMutableList()
    val journal = repairs?.journal.orEmpty().associateBy { it.operationId }
    val linked = repairs?.items.orEmpty().filter { item ->
        journal[item.operationId]?.let(item::matchesJournal) == true
    }.mapTo(hashSetOf()) { it.operationId }
    repairs?.items.orEmpty().groupBy { it.batchId }.forEach { (batch, items) ->
        val ordered = items.sortedBy { it.position }
        val outcomes = ordered.associate { item ->
            item.operationId to item.displayOutcome(journal[item.operationId]?.takeIf(item::matchesJournal))
        }
        val verified = outcomes.values.count { it == "VERIFIED" }
        val counts = outcomes.values.groupingBy { it }.eachCount()
        val summary = "$verified/${ordered.size} verified" + counts.filterKeys { it != "VERIFIED" }
            .entries.joinToString("") { " · ${it.value} ${historyLabel(it.key)}" }
        val details = listOf(ordered.first().stopReason?.let(::historyLabel) ?: "Final outcome not recorded") +
            ordered.map { item ->
                val change = if (item.targetName != null) "New name: ${item.targetName}"
                    else "${historyDate(item.beforeCaptureMs)} → ${historyDate(item.targetCaptureMs)}"
                val entry = journal[item.operationId]
                val observed = when {
                    entry != null && item.matchesJournal(entry) -> " · journal: ${historyLabel(entry.stage)}"
                    entry != null -> " · journal identity mismatch"
                    item.outcome == "VERIFIED" -> " · journal evidence unavailable"
                    else -> ""
                }
                val state = if (item.phase == "FINAL") historyLabel(outcomes.getValue(item.operationId))
                    else "unknown · last recorded phase: ${historyLabel(item.phase)}"
                "${item.name} · ${item.folder}\n$change\n$state$observed"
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
