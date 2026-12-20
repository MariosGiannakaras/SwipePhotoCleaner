package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.BurstNames
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SimilarityKind

/** The grouping key includes the exact folder and MediaStore volume.
 * Ambiguous ordinal collisions conservatively remain individual photos. */
fun burstGroups(photos: List<GalleryPhoto>): List<SimilarityGroup> =
    photos.asSequence().filter { it.kind == MediaKind.PHOTO }.mapNotNull { photo ->
        BurstNames.parse(photo.name)?.let { Triple(photo, it.sequence, it.ordinal) }
    }.groupBy { (photo, sequence, _) -> Triple(photo.volume, photo.path, sequence) }
        .values.mapNotNull { frames ->
            if (frames.size < 2 || frames.map { it.third }.distinct().size != frames.size ||
                frames.map { it.first.uri }.distinct().size != frames.size) null
            else SimilarityGroup(SimilarityKind.BURST, frames.sortedBy { it.third }.map { it.first })
        }.sortedByDescending { it.photos.maxOf { photo -> photo.chronologicalMs } }

/** Use the first eligible member in the active sort order as the representative.
 * Never add members which are absent from this exact filtered deck. */
fun burstDeckMembers(options: List<GalleryPhoto>, groups: List<SimilarityGroup>): Map<GalleryPhoto, List<GalleryPhoto>> {
    val groupByPhoto = groups.flatMap { group -> group.photos.map { it to group.id } }.toMap()
    return options.mapNotNull { photo -> groupByPhoto[photo]?.let { it to photo } }
        .groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }.associateBy { it.first() }
}

/** After queuing only the inspected representative, the next eligible card
 * may be a formerly folded member of that same burst. Other bursts remain
 * folded. Walk the authoritative order without allocating a second deck. */
internal fun nextAfterInspectedPhoto(
    options: List<GalleryPhoto>, foldedMembers: Set<GalleryPhoto>,
    currentBurst: List<GalleryPhoto>, inspected: GalleryPhoto
): GalleryPhoto? {
    val index = options.indexOf(inspected)
    require(index >= 0) { "Inspected photo is not in the current deck." }
    for (i in index + 1 until options.size) {
        val candidate = options[i]
        if (candidate !in foldedMembers || candidate in currentBurst) return candidate
    }
    return null
}
