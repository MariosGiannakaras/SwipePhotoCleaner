package com.marios.swipephotocleaner.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.marios.swipephotocleaner.core.MediaTypeFilter
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.matchesSource
import com.marios.swipephotocleaner.data.operationLocked

internal data class SortScopeCounts(
    val pending: Int = 0,
    val blocked: Int = 0,
    val processed: Int = 0,
    val kept: Int = 0,
    val deferred: Int = 0
) {
    val total: Int get() = pending + blocked + processed + kept + deferred
}

/** Exactly one classification per current item, with the original pending
 * precedence and already identity-validated review/processed memberships. */
internal fun sortScopeCounts(
    scoped: Iterable<GalleryPhoto>,
    pending: Map<String, PendingDecision>,
    reviewedUris: Set<String>,
    processedUris: Set<String>,
    reviews: Map<String, DecisionEvent>
): SortScopeCounts {
    var queued = 0
    var blocked = 0
    var processed = 0
    var kept = 0
    var deferred = 0
    for (photo in scoped) {
        val uri = photo.uri.toString()
        val row = pending[uri]
        when {
            row != null -> if (!row.operationLocked && row.matchesSource(photo)) queued++ else blocked++
            uri in reviewedUris -> when (reviews[uri]?.action) {
                "keep" -> kept++
                "defer" -> deferred++
                else -> Unit
            }
            uri in processedUris -> processed++
        }
    }
    return SortScopeCounts(queued, blocked, processed, kept, deferred)
}

/** Cursor, gestures, and modal visibility are deliberately not keys. */
@Composable
internal fun rememberSortScopeCounts(
    scoped: List<GalleryPhoto>,
    pending: Map<String, PendingDecision>,
    reviewedUris: Set<String>,
    processedUris: Set<String>,
    reviews: Map<String, DecisionEvent>
): SortScopeCounts = remember(scoped, pending, reviewedUris, processedUris, reviews) {
    sortScopeCounts(scoped, pending, reviewedUris, processedUris, reviews)
}

internal enum class SortEmptyReason { CURSOR_END, NO_ALBUMS, NO_MATCH, GROUP_EMPTY, CLASSIFIED, WAITING_FOR_DECISION }

internal data class SortEmptyPresentation(
    val reason: SortEmptyReason,
    val message: String,
    val detail: String? = null,
    val review: Boolean = false,
    val revisit: Boolean = false,
    val revisitProcessed: Boolean = false
)

/** Called only with a ready authoritative scope. An optimistic local removal
 * must not be announced as completed before the decision snapshot catches up. */
internal fun sortEmptyPresentation(
    scopedSize: Int, eligible: Int, counts: SortScopeCounts, scope: SortScope, group: Boolean,
    processedOutsideScope: Int = 0
): SortEmptyPresentation {
    fun classifiedDetail(): String = listOf(
        counts.pending to "pending", counts.kept to "kept", counts.processed to "processed",
        counts.deferred to "deferred", counts.blocked to "blocked"
    ).filter { it.first > 0 }.joinToString(" · ") { "${it.first} ${it.second}" }
    if (eligible > 0) return SortEmptyPresentation(SortEmptyReason.CURSOR_END,
        "End of session · $eligible unclassified", classifiedDetail().takeIf { it.isNotEmpty() })
    if (scope.noAlbumsSelected) return SortEmptyPresentation(SortEmptyReason.NO_ALBUMS, "No albums selected")
    if (scopedSize == 0) {
        val media = if (scope.mediaType == MediaTypeFilter.PHOTOS) "photos" else "media"
        val history = if (processedOutsideScope > 0) "$processedOutsideScope previously processed in this scope" else null
        if (group) return SortEmptyPresentation(SortEmptyReason.GROUP_EMPTY, "No current photos in this group", history)
        if (history != null) return SortEmptyPresentation(SortEmptyReason.NO_MATCH, "No current $media remaining", history)
        val filtered = scope.range != SortRange.ALL || scope.folders.isNotEmpty()
        return SortEmptyPresentation(SortEmptyReason.NO_MATCH,
            if (filtered) "No $media match these filters" else "No $media to sort")
    }
    if (counts.total < scopedSize) return SortEmptyPresentation(
        SortEmptyReason.WAITING_FOR_DECISION, "Waiting for saved decisions…")
    val detail = classifiedDetail()
    val complete = counts.deferred == 0 && counts.blocked == 0
    return SortEmptyPresentation(
        SortEmptyReason.CLASSIFIED,
        if (!complete) "No eligible media remaining" else if (group) "Group sorting completed" else "Sorting completed",
        detail,
        review = counts.pending > 0 || counts.blocked > 0,
        revisit = counts.deferred > 0 || counts.kept > 0,
        revisitProcessed = counts.processed > 0 && counts.pending == 0 && counts.blocked == 0 &&
            counts.deferred == 0 && counts.kept == 0
    )
}
