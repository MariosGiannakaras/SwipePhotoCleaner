package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.ComparisonCompletion
import com.marios.swipephotocleaner.data.ComparisonStageEvidence
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.archivedUnresolved
import com.marios.swipephotocleaner.data.matchesSource
import java.util.Locale

internal fun folderDisplayName(path: String, aliases: Map<String, String>): String =
    aliases[FolderRules.directoryKey(path)]?.takeIf { it.isNotBlank() }
        ?: path.trimEnd('/').substringAfterLast('/')

internal fun pairDisplayName(pair: com.marios.swipephotocleaner.data.FolderPair, aliases: Map<String, String>) =
    pair.destinationPaths().joinToString(" / ") { folderDisplayName(it, aliases) }

/** Keep Review and its album in the same order; unified Review groups exact destinations. */
internal fun reviewQueue(pending: List<PendingDecision>, path: String?, isTrash: Boolean) =
    pending.filter {
        if (isTrash) it.target == "trash"
        else if (path == null) true
        else it.target == "folder" && it.destinationPath == path
    }.let { rows ->
        if (path == null && !isTrash) rows.sortedWith(compareBy<PendingDecision>(
            { it.target == "trash" }, { it.destinationPath.orEmpty() })) else rows
    }

/** Do not use a URI alone to associate a queued decision with a visible image. */
internal fun pendingPhoto(row: PendingDecision, photos: Map<String, GalleryPhoto>): GalleryPhoto? =
    photos[row.photoUri]?.takeIf(row::matchesSource)

/**
 * A Home preview represents the newest accessible pending decision first, then
 * the newest accessible photo physically in that exact folder. Never reuse a
 * preview from another destination or an inaccessible URI.
 */
internal fun destinationPreviews(
    paths: Set<String>,
    pending: List<PendingDecision>,
    photos: List<GalleryPhoto>
): Map<String, GalleryPhoto?> {
    val photosByUri = photos.associateBy { it.uri.toString() }
    val queuedByPath = pending.filter { it.target == "folder" && !it.archivedUnresolved }.groupBy { it.destinationPath }
    val actualByDirectory = mutableMapOf<String, GalleryPhoto>()
    fun directory(path: String) = path.trimEnd('/').lowercase(Locale.ROOT)
    val wanted = paths.map(::directory).toSet()
    // Catalog order is newest first. Room's pending list is oldest first.
    for (photo in photos) {
        val dir = directory(photo.path)
        if (dir in wanted) actualByDirectory.putIfAbsent(dir, photo)
    }
    return paths.associateWith { path ->
        queuedByPath[path]?.asReversed()?.firstNotNullOfOrNull { pendingPhoto(it, photosByUri) }
            ?: actualByDirectory[directory(path)]?.takeIf { FolderRules.sameDirectory(it.path, path) }
    }
}

/** Only a mounted Compare screen can own its nested Back stack.
 * The root must handle Back while the access or saved-data gate replaces it. */
internal fun rootBackEnabled(route: String, anyMediaAccess: Boolean, roomReady: Boolean): Boolean =
    route != "home" && (route != "compare" || !anyMediaAccess || !roomReady)

/** Group-only cursors do not imply ordinary sorting has been started. */
internal fun sortActionLabel(baseMode: String, progressKeys: Set<String>): String =
    if (progressKeys.any { it == baseMode ||
            (it.startsWith("$baseMode:scope:") && ":similar:" !in it) })
        "Continue sorting" else "Start sorting"


/** A valid handoff must contain at least two members in ONE sorting mode.
 * Unioning eligibility across modes can advertise an impossible action. */
internal fun maxEligibleGroupMembers(group: Collection<GalleryPhoto>,
    modes: Collection<Set<GalleryPhoto>>): Int =
    modes.maxOfOrNull { allowed -> group.count { it in allowed } } ?: 0

/** A count is evidence of an attempted stage, not of a failed or omitted scan. */
internal fun comparisonCategoryLabel(label: String, evidence: ComparisonStageEvidence): String =
    when (evidence.completion) {
        ComparisonCompletion.COMPLETE -> "$label (${evidence.groups.size})"
        ComparisonCompletion.PARTIAL -> "$label (${evidence.groups.size}) · Incomplete"
        ComparisonCompletion.FAILED -> "$label · Failed"
        ComparisonCompletion.NOT_APPLICABLE -> "$label · Not applicable"
        ComparisonCompletion.NOT_RUN -> "$label · Not scanned"
    }

internal fun groupSortEligibilityLabel(maxInMode: Int): String =
    if (maxInMode < 2) "At most $maxInMode eligible in one sorting mode · need 2"
    else "Up to $maxInMode eligible in one sorting mode"


/** A saved group requirement never restores membership or authorizes a
 * decision. It only refuses to widen the deck when that exact owner is lost. */
internal fun sortGroupContextLost(expectedId: String?, actualId: String?): Boolean =
    expectedId != null && expectedId != actualId
