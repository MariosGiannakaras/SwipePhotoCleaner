package com.marios.swipephotocleaner.core

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64

/** Positive source filters can only narrow the already eligible MediaStore catalog. */
enum class SortRange(val label: String) {
    ALL("All time"), WEEK("Last 7 days"), MONTH("Last 30 days"), YEAR("Last 12 months");

    fun cutoff(now: Instant, zone: ZoneId): Long? = when (this) {
        ALL -> null
        WEEK -> now.minus(7, ChronoUnit.DAYS).toEpochMilli()
        MONTH -> now.minus(30, ChronoUnit.DAYS).toEpochMilli()
        YEAR -> now.atZone(zone).minusMonths(12).toInstant().toEpochMilli()
    }
}

/** The media kind is independent of date and album filters. */
enum class MediaKind { PHOTO, VIDEO }

enum class MediaTypeFilter(val label: String, val allSourcesLabel: String) {
    ALL("All", "All media"), PHOTOS("Photos", "All photos"), VIDEOS("Videos", "All videos");

    fun includes(kind: MediaKind): Boolean = when (this) {
        ALL -> true
        PHOTOS -> kind == MediaKind.PHOTO
        VIDEOS -> kind == MediaKind.VIDEO
    }
}

/** An empty folder set means all eligible sources; a missing selected folder never widens it. */
data class SortScope(
    val folders: Set<String> = emptySet(),
    val range: SortRange = SortRange.ALL,
    val mediaType: MediaTypeFilter = MediaTypeFilter.PHOTOS
) {
    fun containsFolder(volume: String, path: String) =
        folders.isEmpty() || folderKey(volume, path) in folders

    // The default retains pre-upgrade cursors. Other scopes have independent
    // Room cursors, so switching albums does not overwrite earlier progress.
    fun cursorKey(mode: String): String {
        if (folders.isEmpty() && range == SortRange.ALL && mediaType == MediaTypeFilter.PHOTOS) return mode
        // Preserve every previous photo-only scope key, including date/album
        // variants. Distinct prefixed keys isolate video and mixed cursors.
        val prefix = if (mediaType == MediaTypeFilter.PHOTOS) "" else "media:${mediaType.name}:"
        val input = prefix + range.name + folders.sorted().joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return mode + ":scope:" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }

    companion object {
        // Length prefix preserves identity across storage volumes and exact paths.
        // Base64 is safe for persisted preference strings, even for unusual names.
        fun folderKey(volume: String, path: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                "${volume.length}:$volume$path".toByteArray(Charsets.UTF_8)
            )
    }
}

fun matchesSortTime(captureMs: Long?, modifiedMs: Long?, cutoffMs: Long?, nowMs: Long): Boolean {
    if (cutoffMs == null) return true
    val date = captureMs?.takeIf { it > 0 } ?: modifiedMs?.takeIf { it > 0 } ?: return false
    return date in cutoffMs..nowMs
}
