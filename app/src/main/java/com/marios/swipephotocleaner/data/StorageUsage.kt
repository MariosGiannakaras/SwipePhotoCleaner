package com.marios.swipephotocleaner.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.StatFs
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.Log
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
                    if (it.totalBytes > 0) {
                        val disk = DiskUsage(it.totalBytes, it.availableBytes.coerceIn(0, it.totalBytes))
                        // Debug-only source evidence for the independent cold-launch harness.
                        // Record the actual StatFs reading and Android-formatted labels, not UI state.
                        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                            runCatching {
                                val free = Formatter.formatShortFileSize(context, disk.available) + " free"
                                val used = Formatter.formatShortFileSize(context, disk.used) +
                                    " used of " + Formatter.formatShortFileSize(context, disk.total)
                                Log.i("SPC_LAUNCH_DISK", "total=${disk.total} available=${disk.available} free=[$free] used=[$used]")
                            }
                        }
                        disk
                    } else null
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
