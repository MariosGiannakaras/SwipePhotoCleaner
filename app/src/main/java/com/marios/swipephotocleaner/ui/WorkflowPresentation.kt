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
