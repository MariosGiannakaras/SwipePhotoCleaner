package com.marios.swipephotocleaner.data

import android.content.Context
import android.os.StatFs
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
    fun add(photo: GalleryPhoto): StorageCategories {
        val size = photo.size.takeIf { photo.sizeKnown && it >= 0 }
        return when {
            photo.kind == MediaKind.VIDEO -> copy(videos = videos.add(size))
            isScreenshot(photo) -> copy(screenshots = screenshots.add(size))
            else -> copy(images = images.add(size))
        }
    }
}

internal fun isScreenshot(photo: GalleryPhoto): Boolean =
    photo.kind == MediaKind.PHOTO &&
        (photo.path.split('/').any { it.equals("Screenshots", ignoreCase = true) } ||
            photo.name.startsWith("Screenshot_", ignoreCase = true) ||
            photo.name.startsWith("Screenshot-", ignoreCase = true))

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

/** Disk accounting is independent of grants; media is derived from the published gallery only. */
class StorageUsageReader(private val context: Context) {
    suspend fun readDisk(): DiskUsage? = withContext(Dispatchers.IO) {
        try {
            context.getExternalFilesDir(null)?.let { dir ->
                StatFs(dir.absolutePath).let {
                    if (it.totalBytes > 0) DiskUsage(it.totalBytes, it.availableBytes.coerceIn(0, it.totalBytes))
                    else null
                }
            }
        } catch (_: Exception) { null }
    }

    suspend fun read(photos: List<GalleryPhoto>): StorageUsage = withContext(Dispatchers.Default) {
        val job = currentCoroutineContext()
        var all = StorageCategories()
        var primary = StorageCategories()
        for (photo in photos) {
            job.ensureActive()
            all = all.add(photo)
            if (photo.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) primary = primary.add(photo)
        }
        StorageUsage(all, primary)
    }
}
