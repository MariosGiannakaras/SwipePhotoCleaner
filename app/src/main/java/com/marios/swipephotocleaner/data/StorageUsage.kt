package com.marios.swipephotocleaner.data

import android.Manifest
import com.marios.swipephotocleaner.core.MediaKind
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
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

data class StorageUsage(
    val disk: DiskUsage?,
    val images: MediaUsage,
    val videos: MediaUsage?,
    val videoAccess: Boolean,
    val videoLimited: Boolean
)

/** Read-only metadata scan. Never requests broad storage or opens media bytes. */
class StorageUsageReader(private val context: Context) {
    suspend fun read(photos: List<GalleryPhoto>): StorageUsage = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        val fullVideo = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_VIDEO)
            else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        val partialVideo = Build.VERSION.SDK_INT >= 34 &&
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) && !fullVideo
        val disk = try {
            val dir = context.getExternalFilesDir(null)
            if (dir == null) null else StatFs(dir.absolutePath).let {
                if (it.totalBytes > 0) DiskUsage(it.totalBytes, it.availableBytes.coerceIn(0, it.totalBytes))
                else null
            }
        } catch (_: Exception) { null }
        val images = photos.asSequence().filter { it.kind == MediaKind.PHOTO }.fold(MediaUsage()) { usage, photo ->
            job.ensureActive()
            // The catalog represents missing SIZE as zero; don't claim it is known.
            usage.add(photo.size.takeIf { it > 0 })
        }
        val videos = if (!fullVideo && !partialVideo) null else try {
            val cursor = context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.SIZE),
                MediaStore.MediaColumns.IS_TRASHED + " = 0 AND " + MediaStore.MediaColumns.IS_PENDING + " = 0",
                null, null
            ) ?: error("Video provider unavailable")
            cursor.use {
                var usage = MediaUsage()
                while (it.moveToNext()) {
                    job.ensureActive()
                    usage = usage.add(if (it.isNull(0)) null else it.getLong(0))
                }
                usage
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        job.ensureActive()
        StorageUsage(disk, images, videos, fullVideo || partialVideo, partialVideo)
    }
}
