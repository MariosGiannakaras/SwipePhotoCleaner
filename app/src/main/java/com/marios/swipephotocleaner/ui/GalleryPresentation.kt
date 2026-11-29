package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
import java.util.Locale

internal fun folderDisplayName(path: String, aliases: Map<String, String>): String =
    aliases[FolderRules.directoryKey(path)]?.takeIf { it.isNotBlank() }
        ?: path.trimEnd('/').substringAfterLast('/')

internal fun pairDisplayName(pair: com.marios.swipephotocleaner.data.FolderPair, aliases: Map<String, String>) =
    folderDisplayName(pair.leftPath, aliases) + " / " + folderDisplayName(pair.rightPath, aliases)

/** Keep Review and its album in the exact same authoritative Room order. */
internal fun reviewQueue(pending: List<PendingDecision>, path: String?, isTrash: Boolean) =
    pending.filter {
        if (isTrash) it.target == "trash"
        else if (path == null) true
        else it.target == "folder" && it.destinationPath == path
    }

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
    val queuedByPath = pending.filter { it.target == "folder" }.groupBy { it.destinationPath }
    val actualByDirectory = mutableMapOf<String, GalleryPhoto>()
    fun directory(path: String) = path.trimEnd('/').lowercase(Locale.ROOT)
    val wanted = paths.map(::directory).toSet()
    // Catalog order is newest first. Room's pending list is oldest first.
    for (photo in photos) {
        val dir = directory(photo.path)
        if (dir in wanted) actualByDirectory.putIfAbsent(dir, photo)
    }
    return paths.associateWith { path ->
        queuedByPath[path]?.asReversed()?.firstNotNullOfOrNull { photosByUri[it.photoUri] }
            ?: actualByDirectory[directory(path)]?.takeIf { FolderRules.sameDirectory(it.path, path) }
    }
}

/** Group-only cursors do not imply ordinary sorting has been started. */
internal fun sortActionLabel(baseMode: String, progressKeys: Set<String>): String =
    if (progressKeys.any { it == baseMode ||
            (it.startsWith("$baseMode:scope:") && ":similar:" !in it) })
        "Continue sorting" else "Start sorting"
