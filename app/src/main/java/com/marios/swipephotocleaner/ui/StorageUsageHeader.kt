package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaUsage
import com.marios.swipephotocleaner.data.StorageUsage
import com.marios.swipephotocleaner.data.StorageUsageReader

@Composable
internal fun StorageUsageHeader(
    photos: List<GalleryPhoto>,
    galleryReady: Boolean,
    galleryFailed: Boolean,
    limitedImages: Boolean,
    permissionRevision: Int,
    mediaRevision: Long,
    onGrantVideo: () -> Unit,
    onRetry: () -> Unit
) = key(permissionRevision, mediaRevision, galleryReady, galleryFailed) {
    val context = LocalContext.current
    val usage by produceState<StorageUsage?>(null) {
        if (galleryReady) value = StorageUsageReader(context.applicationContext).read(photos)
    }
    val current = usage
    val scanning = !galleryFailed && current == null
    ElevatedCard(Modifier.fillMaxWidth()
        .testTag("storageUsage")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Device storage", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                current?.disk?.let { disk ->
                    Text(Formatter.formatShortFileSize(context, disk.available) + " free",
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (scanning) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("storageScanning"))
                Text("Checking storage…", style = MaterialTheme.typography.bodySmall)
            } else if (current != null) {
                val disk = current.disk
                if (disk != null) {
                    LinearProgressIndicator(progress = { disk.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(Formatter.formatShortFileSize(context, disk.used) + " used of " +
                        Formatter.formatShortFileSize(context, disk.total) + " · primary storage",
                        style = MaterialTheme.typography.bodySmall)
                } else Text("Device storage unavailable", style = MaterialTheme.typography.bodySmall)
                Text("Accessible media · all volumes", style = MaterialTheme.typography.labelSmall)
                fun line(label: String, media: MediaUsage, limited: Boolean): String =
                    "$label: ${media.count} · " + Formatter.formatShortFileSize(context, media.bytes) +
                        (if (media.unknownSizes > 0) " + unknown sizes" else "") +
                        (if (limited) " (selected only)" else "")
                Text(line("Photos", current.images, limitedImages), style = MaterialTheme.typography.bodySmall)
                val videos = current.videos
                if (videos != null) Text(line("Videos", videos, current.videoLimited),
                    style = MaterialTheme.typography.bodySmall)
                else if (!current.videoAccess) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Videos: access not granted", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onGrantVideo) { Text("Allow") }
                    }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Videos: unavailable", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onRetry) { Text("Retry") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Storage media totals unavailable", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}
