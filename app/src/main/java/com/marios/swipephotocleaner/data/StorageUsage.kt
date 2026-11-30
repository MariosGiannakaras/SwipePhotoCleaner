package com.marios.swipephotocleaner.data

import android.content.Context
import android.os.StatFs
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
            val knownSize = photo.size.takeIf { photo.sizeKnown && it >= 0 }
            all = all.add(photo.kind, photo.path, photo.name, knownSize)
            if (photo.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY)
                primary = primary.add(photo.kind, photo.path, photo.name, knownSize)
        }
        StorageUsage(all, primary)
    }
}
