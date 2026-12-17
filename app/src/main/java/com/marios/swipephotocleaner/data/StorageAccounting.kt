package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.MediaKind

data class MediaUsage(val count: Long = 0, val bytes: Long = 0, val unknownSizes: Long = 0) {
    fun add(size: Long?) = MediaUsage(
        count + 1,
        if (size != null && size >= 0) bytes + size.coerceAtMost(Long.MAX_VALUE - bytes) else bytes,
        unknownSizes + if (size == null || size < 0) 1 else 0
    )
}

data class DiskUsage(val total: Long, val available: Long) {
    val used: Long get() = (total - available).coerceAtLeast(0)
    val fraction: Float get() = if (total > 0) used.toDouble().div(total).coerceIn(0.0, 1.0).toFloat() else 0f
}

/** Categories are disjoint: screenshots are an inferred subset of images, not extra media. */
data class StorageCategories(
    val images: MediaUsage = MediaUsage(),
    val screenshots: MediaUsage = MediaUsage(),
    val videos: MediaUsage = MediaUsage()
) {
    /** Inclusive all-photo summary; the three stored categories and chart bands remain disjoint. */
    val photos: MediaUsage get() = MediaUsage(
        images.count + screenshots.count.coerceAtMost(Long.MAX_VALUE - images.count),
        images.bytes + screenshots.bytes.coerceAtMost(Long.MAX_VALUE - images.bytes),
        images.unknownSizes + screenshots.unknownSizes.coerceAtMost(Long.MAX_VALUE - images.unknownSizes)
    )

    fun add(kind: MediaKind, path: String, name: String, size: Long?): StorageCategories {
        return when {
            kind == MediaKind.VIDEO -> copy(videos = videos.add(size))
            isScreenshot(kind, path, name) -> copy(screenshots = screenshots.add(size))
            else -> copy(images = images.add(size))
        }
    }
}

/** Shared estimated classification: explicit folder segment or conventional
 * filename prefix, not an arbitrary substring (e.g. NotScreenshots or
 * camera_photo_about_screenshots). Renamed/moved files may remain unknown. */
internal fun isScreenshot(kind: MediaKind, path: String, name: String): Boolean =
    kind == MediaKind.PHOTO &&
        (path.split('/').any { it.equals("Screenshots", ignoreCase = true) } ||
            name.startsWith("Screenshot_", ignoreCase = true) ||
            name.startsWith("Screenshot-", ignoreCase = true))

data class StorageUsage(val all: StorageCategories, val primary: StorageCategories) {
    /** Return nothing if unlike filesystem and indexed logical bytes cannot reconcile. */
    fun segments(disk: DiskUsage): List<Long>? {
        if (disk.total <= 0 || disk.available !in 0..disk.total) return null
        val known = listOf(primary.images.bytes, primary.videos.bytes, primary.screenshots.bytes)
        var remaining = disk.used
        for (bytes in known) {
            if (bytes !in 0..remaining) return null
            remaining -= bytes
        }
        return known + remaining + disk.available
    }
}

