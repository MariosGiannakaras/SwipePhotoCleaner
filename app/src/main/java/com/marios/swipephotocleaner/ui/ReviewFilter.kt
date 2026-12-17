package com.marios.swipephotocleaner.ui

import android.net.Uri
import androidx.compose.runtime.saveable.listSaver
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.archivedUnresolved
import com.marios.swipephotocleaner.data.mediaKindForUri

/** Metadata-only filters intentionally work even when media access is denied.
 * Selection always uses this same queue, not a hidden unfiltered set. */
data class ReviewFilter(
    val query: String = "",
    val target: String = "all",
    val media: String = "all",
    val state: String = "all",
    val size: String = "all",
    val days: Int = 0,
    val destination: String? = null
) {
    fun apply(rows: List<PendingDecision>, now: Long = System.currentTimeMillis()): List<PendingDecision> {
        val text = query.trim()
        val cutoff = if (days <= 0) null else now - days.toLong() * 86_400_000L
        return rows.filter { row ->
            val kind = mediaKindForUri(Uri.parse(row.photoUri))
            val bytes = row.sourceSize
            val date = row.captureMs?.takeIf { it > 0 } ?: row.modifiedMs
            (text.isEmpty() || row.originalName.contains(text, true) ||
                row.originalPath.contains(text, true) || row.destinationPath?.contains(text, true) == true) &&
                (target == "all" || row.target == target) &&
                (destination == null || row.target == "folder" && row.destinationPath == destination) &&
                (media == "all" || kind == if (media == "photo") MediaKind.PHOTO else MediaKind.VIDEO) &&
                (if (state == "all") !row.archivedUnresolved else row.operationState == state) &&
                (cutoff == null || date != null && date in cutoff..now) &&
                when (size) {
                    "small" -> bytes != null && bytes in 1L until 1_048_576L
                    "medium" -> bytes != null && bytes in 1_048_576L until 10_485_760L
                    "large" -> bytes != null && bytes >= 10_485_760
                    "unknown" -> bytes == null || bytes <= 0
                    else -> true
                }
        }
    }
    companion object {
        val Saver = listSaver<ReviewFilter, Any>(
            save = { listOf(it.query, it.target, it.media, it.state, it.size, it.days, it.destination.orEmpty()) },
            restore = { ReviewFilter(it[0] as String, it[1] as String, it[2] as String,
                it[3] as String, it[4] as String, it[5] as Int, (it[6] as String).takeIf(String::isNotEmpty)) })
    }
}


/** A direct Review group is the same exact target/destination filter used by
 * selection and consent, never a parallel queue or path-prefix match. */
internal data class ReviewDestinationGroup(val target: String, val destination: String?, val count: Int) {
    fun applyTo(filter: ReviewFilter): ReviewFilter = filter.copy(target = target, destination = destination)
    fun selectedBy(filter: ReviewFilter): Boolean = target == filter.target && destination == filter.destination
}

internal fun reviewDestinationGroups(rows: List<PendingDecision>, filter: ReviewFilter,
    now: Long = System.currentTimeMillis()): List<ReviewDestinationGroup> {
    val matching = filter.copy(target = "all", destination = null).apply(rows, now)
    val folders = matching.filter { it.target == "folder" }
    val trash = matching.count { it.target == "trash" }
    val destinations = folders.mapNotNull { it.destinationPath }.groupingBy { it }.eachCount()
    return buildList {
        add(ReviewDestinationGroup("all", null, matching.size))
        if (folders.isNotEmpty()) add(ReviewDestinationGroup("folder", null, folders.size))
        destinations.toSortedMap().forEach { (path, count) ->
            add(ReviewDestinationGroup("folder", path, count))
        }
        if (trash > 0) add(ReviewDestinationGroup("trash", null, trash))
        // Retain the current group even after its last item is executed.
        if (none { it.selectedBy(filter) }) add(ReviewDestinationGroup(filter.target, filter.destination, 0))
    }
}

/** Review and its preview describe the same effective queue, including the
 * destination selected inside the unified Review rather than only its entry route. */
internal data class ReviewQueueContext(val title: String, val path: String?)

internal fun reviewQueueContext(path: String?, isTrash: Boolean, filter: ReviewFilter,
    aliases: Map<String, String>): ReviewQueueContext {
    if (isTrash) return ReviewQueueContext("Pending trash", null)
    val destination = path ?: filter.destination
    if (destination != null) return ReviewQueueContext(folderDisplayName(destination, aliases), destination)
    return ReviewQueueContext(when (filter.target) {
        "folder" -> "Pending moves"
        "trash" -> "Pending trash"
        else -> "All pending"
    }, null)
}
