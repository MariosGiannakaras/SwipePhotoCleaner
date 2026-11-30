package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.PendingDecision

/** Prefer identity, then the next surviving item in the old order. The
 * saved ordinal is only a fallback after recreation or total replacement. */
internal fun previewPageIndex(previous: List<String>, current: List<String>, opened: String?, savedIndex: Int): Int {
    if (current.isEmpty()) return 0
    val currentIndex = opened?.let { current.indexOf(it) } ?: -1
    if (currentIndex >= 0) return currentIndex
    val oldIndex = opened?.let { previous.indexOf(it) } ?: -1
    if (oldIndex >= 0) {
        val indices = current.withIndex().associate { it.value to it.index }
        for (index in oldIndex + 1 until previous.size) indices[previous[index]]?.let { return it }
        for (index in oldIndex - 1 downTo 0) indices[previous[index]]?.let { return it }
    }
    return savedIndex.coerceIn(0, current.lastIndex)
}

internal fun previewFolderLabel(path: String, aliases: Map<String, String>): String =
    "${folderDisplayName(path, aliases)} · $path"

internal fun previewPendingLabel(row: PendingDecision, aliases: Map<String, String>): String =
    when (row.target) {
        "trash" -> "Pending trash"
        "folder" -> row.destinationPath?.let { "Pending folder: " + previewFolderLabel(it, aliases) }
            ?: "Pending folder: unavailable"
        else -> "Unknown pending decision"
    }

internal fun previewCorrectionLabel(action: String, path: String?, aliases: Map<String, String>): String =
    when (action) {
        "keep" -> "Keep"
        "trash" -> "Queue for trash"
        "folder" -> path?.let { "Queue folder: " + previewFolderLabel(it, aliases) } ?: "Choose a destination"
        "remove" -> "Remove from list (restore any previous Keep)"
        else -> "Unknown decision"
    }

internal fun previewCorrectionIssue(row: PendingDecision, action: String, path: String?): String? = when (action) {
    "trash" -> if (row.target == "trash") "Already queued for trash. Nothing to change." else null
    "folder" -> when {
        path == null || FolderRules.normalize(path) == null -> "Choose a valid destination."
        row.destinationPath?.let { FolderRules.sameDirectory(it, path) } == true -> "Already queued for this folder. Nothing to change."
        FolderRules.sameDirectory(row.originalPath, path) -> "Already in this source folder. Choose a different destination."
        else -> null
    }
    "keep", "remove" -> null
    else -> "Unknown decision."
}
