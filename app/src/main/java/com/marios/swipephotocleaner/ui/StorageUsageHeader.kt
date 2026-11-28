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
internal fun rememberStorageUsage(
    photos: List<GalleryPhoto>,
    galleryReady: Boolean,
    permissionRevision: Int,
    mediaRevision: Long
): StorageUsage? = key(permissionRevision, mediaRevision, galleryReady) {
    val context = LocalContext.current
    val usage by produceState<StorageUsage?>(null, photos) {
        if (galleryReady) value = StorageUsageReader(context.applicationContext).read(photos)
    }
    usage
}

@Composable
internal fun StorageUsageHeader(
    current: StorageUsage?,
    galleryFailed: Boolean,
    limitedImages: Boolean,
    onGrantVideo: () -> Unit,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val scanning = !galleryFailed && current == null
    Card(Modifier.fillMaxWidth()
        .testTag("storageUsage"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Device storage", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                current?.disk?.let { disk ->
                    Text(Formatter.formatShortFileSize(context, disk.available) + " free",
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (limitedImages) Text("Limited photo access — only selected photos are visible.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Accessible media · all volumes", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                fun line(label: String, media: MediaUsage, limited: Boolean): String =
                    "$label: ${media.count} · " + Formatter.formatShortFileSize(context, media.bytes) +
                        (if (media.unknownSizes > 0) " + unknown sizes" else "") +
                        (if (limited) " (selected only)" else "")
                val videos = current.videos
                if (videos != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(line("Photos", current.images, limitedImages), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Text(line("Videos", videos, current.videoLimited), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (current.videoLimited) TextButton(onClick = onGrantVideo) { Text("Manage video access") }
                } else {
                    Text(line("Photos", current.images, limitedImages), style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (current.videoAccess) "Videos: unavailable" else "Videos: access not granted",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = if (current.videoAccess) onRetry else onGrantVideo) {
                            Text(if (current.videoAccess) "Retry" else "Allow")
                        }
                    }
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
