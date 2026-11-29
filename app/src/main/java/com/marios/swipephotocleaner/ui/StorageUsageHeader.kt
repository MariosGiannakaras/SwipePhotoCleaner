package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaUsage
import com.marios.swipephotocleaner.data.MediaAccess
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
    onRetry: () -> Unit,
    photoAccess: MediaAccess = MediaAccess.FULL,
    photoFailed: Boolean = false,
    onGrantPhoto: () -> Unit = {}
) {
    val context = LocalContext.current
    val scanning = !galleryFailed && current == null
    Card(Modifier.fillMaxWidth()
        .testTag("storageUsage"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(12.dp)) {
            val compact = maxWidth >= 300.dp && LocalDensity.current.fontScale <= 1.25f
            val diskContent: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Device storage", style = MaterialTheme.typography.titleSmall)
                    val disk = current?.disk
                    if (disk != null) {
                        Text(Formatter.formatShortFileSize(context, disk.used) + " used of " +
                            Formatter.formatShortFileSize(context, disk.total),
                            style = MaterialTheme.typography.bodySmall)
                        Text(Formatter.formatShortFileSize(context, disk.available) + " free",
                            style = MaterialTheme.typography.labelMedium)
                        LinearProgressIndicator(progress = { disk.fraction }, modifier = Modifier.fillMaxWidth())
                        Text("Primary storage", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (scanning) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("storageScanning"))
                        Text("Checking storage…", style = MaterialTheme.typography.bodySmall)
                    } else Text("Device storage unavailable", style = MaterialTheme.typography.bodySmall)
                }
            }
            val mediaContent: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Accessible media · all volumes", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (current != null) {
                        fun line(label: String, media: MediaUsage, limited: Boolean): String =
                            "$label: ${media.count} · " + Formatter.formatShortFileSize(context, media.bytes) +
                                (if (media.unknownSizes > 0) " + unknown sizes" else "") +
                                (if (limited) " (selected only)" else "")
                        when {
                            photoAccess == MediaAccess.DENIED -> {
                                Text("Photos: access not granted", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = onGrantPhoto) { Text("Allow") }
                            }
                            photoFailed -> {
                                Text("Photos: unavailable", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = onRetry) { Text("Retry") }
                            }
                            else -> Text(line("Photos", current.images, limitedImages), style = MaterialTheme.typography.bodySmall)
                        }
                        val videos = current.videos
                        if (videos != null) {
                            Text(line("Videos", videos, current.videoLimited), style = MaterialTheme.typography.bodySmall)
                            if (current.videoLimited) TextButton(onClick = onGrantVideo) { Text("Manage video access") }
                        } else {
                            Text(if (current.videoAccess) "Videos: unavailable" else "Videos: access not granted",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = if (current.videoAccess) onRetry else onGrantVideo) {
                                Text(if (current.videoAccess) "Retry" else "Allow")
                            }
                        }
                    } else if (!scanning) {
                        Text("Storage media totals unavailable", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                    if (limitedImages) Text("Limited photo access — only selected photos are visible.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (compact) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    diskContent(Modifier.weight(1f))
                    mediaContent(Modifier.weight(1.15f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    diskContent(Modifier.fillMaxWidth())
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    mediaContent(Modifier.fillMaxWidth())
                }
            }
        }
    }
}
