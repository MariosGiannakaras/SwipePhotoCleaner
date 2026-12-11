package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.baseSortMode

internal data class InstalledVersion(val name: String, val build: String)

/** Quick Undo is local to the current kind of Sort workflow. Global LIFO is
 * unchanged; a newer eligible event elsewhere must be explicitly confirmed. */
internal fun undoBelongsToMode(eventMode: String?, baseMode: String): Boolean =
    eventMode?.let(::baseSortMode) == baseMode

internal fun undoWorkflowLabel(eventMode: String?, baseMode: String, pairName: String?): String =
    when {
        eventMode == null -> "Compare or pending review"
        baseSortMode(eventMode) == "keep-trash" -> "Keep / Trash"
        undoBelongsToMode(eventMode, baseMode) -> pairName ?: "Current folder pair"
        else -> "Another folder pair"
    }

internal data class ReviewExecutionPresentation(val trash: Boolean, val label: String)

/** When no rows are selected, describe the visible queue rather than inventing
 * a Move action for a trash-only queue. Selection authority is separate. */
internal fun reviewExecutionPresentation(
    isTrash: Boolean, allQueues: Boolean, selectedTargets: List<String>,
    visibleTargets: List<String>, oneQueue: Boolean
): ReviewExecutionPresentation {
    val targets = selectedTargets.ifEmpty { visibleTargets }
    val trash = isTrash || allQueues && targets.isNotEmpty() && targets.all { it == "trash" }
    val label = when {
        selectedTargets.isNotEmpty() && !oneQueue -> "Select one destination"
        selectedTargets.isEmpty() && allQueues && targets.distinct().size > 1 -> "Select items"
        trash -> "Move to trash (${selectedTargets.size})"
        else -> "Move (${selectedTargets.size})"
    }
    return ReviewExecutionPresentation(trash, label)
}

internal data class ReviewBatchProgressModel(
    val total: Int, val checked: Int, val verified: Int
) {
    val remaining: Int get() = total - checked
    val fraction: Float get() = if (total > 0) checked.toFloat() / total else 0f
    val percent: Int? get() = if (total > 0) (checked.toLong() * 100 / total).toInt() else null
}

/** Defensive display bounds only, never modify receipt or per-item journal. */
internal fun reviewBatchProgress(total: Int, processed: Int, verified: Int): ReviewBatchProgressModel {
    val boundedTotal = total.coerceAtLeast(0)
    val checked = processed.coerceIn(0, boundedTotal)
    return ReviewBatchProgressModel(boundedTotal, checked, verified.coerceIn(0, checked))
}

/** Receipt routing is presentation only, never execution authority. An unknown
 * move destination must not replace a specific folder's Review grid. */
internal fun reviewReceiptMatchesQueue(
    receiptTrash: Boolean, receiptDestination: String?, reviewTrash: Boolean,
    reviewPath: String?, filterTarget: String, filterDestination: String?
): Boolean = (reviewTrash && receiptTrash) ||
    (reviewPath != null && !reviewTrash && !receiptTrash && receiptDestination == reviewPath) ||
    (reviewPath == null && !reviewTrash &&
        (filterTarget == "all" || (filterTarget == "trash") == receiptTrash) &&
        (filterDestination == null || !receiptTrash && receiptDestination == filterDestination))
