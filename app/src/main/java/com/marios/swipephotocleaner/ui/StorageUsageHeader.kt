package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.*

internal data class HomeStorage(val disk: DiskUsage?, val diskLoading: Boolean, val media: StorageUsage?)

@Composable
internal fun rememberStorageUsage(
    photos: List<GalleryPhoto>,
    galleryReady: Boolean,
    permissionRevision: Int,
    mediaRevision: Long
): HomeStorage = key(permissionRevision, mediaRevision) {
    val context = LocalContext.current
    val reader = remember(context) { StorageUsageReader(context.applicationContext) }
    var diskLoading by remember { mutableStateOf(true) }
    val disk by produceState<DiskUsage?>(null, reader) {
        value = reader.readDisk()
        diskLoading = false
    }
    val media = key(galleryReady, photos) {
        val usage by produceState<StorageUsage?>(null, reader) {
            if (galleryReady) value = reader.read(photos)
        }
        usage
    }
    HomeStorage(disk, diskLoading, media)
}

@Composable
internal fun StorageUsageHeader(
    current: HomeStorage,
    photoAccess: MediaAccess,
    videoAccess: MediaAccess,
    photoFailed: Boolean,
    videoFailed: Boolean,
    onGrantPhoto: () -> Unit,
    onGrantVideo: () -> Unit,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val media = current.media
    val scanning = current.diskLoading || (media == null &&
        ((photoAccess != MediaAccess.DENIED && !photoFailed) ||
            (videoAccess != MediaAccess.DENIED && !videoFailed)))
    val colors = MaterialTheme.colorScheme
    val categoryColors = listOf(colors.primary, colors.tertiary, colors.secondary,
        colors.outline, colors.surfaceVariant)
    fun format(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    Card(Modifier.fillMaxWidth().testTag("storageUsage"),
        colors = CardDefaults.cardColors(containerColor = colors.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Device storage", style = MaterialTheme.typography.titleSmall)
            val disk = current.disk
            if (disk != null) {
                Text(format(disk.used) + " used of " + format(disk.total),
                    style = MaterialTheme.typography.titleMedium)
                Text(format(disk.available) + " free · Primary storage",
                    style = MaterialTheme.typography.labelMedium)
                val segments = media?.segments(disk)
                val parts = segments ?: listOf(0L, 0L, 0L, disk.used, disk.available)
                StorageBar(parts, disk.total, categoryColors)
                if (media != null && segments == null)
                    Text("Category totals cannot be reconciled with device usage", style = MaterialTheme.typography.labelSmall)
                else if (segments != null)
                    Text("Primary: photos / videos / screenshots / unclassified / free",
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            } else {
                Text(if (current.diskLoading) "Checking storage…" else "Device storage unavailable",
                    style = MaterialTheme.typography.bodySmall)
            }
            // Always reserve the same small progress slot; no artificial scan time.
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (scanning) LinearProgressIndicator(Modifier.fillMaxSize().testTag("storageScanning"))
            }
            Text("Accessible media · all volumes", style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
            @Composable
            fun mediaLine(label: String, usage: MediaUsage?, access: MediaAccess, failed: Boolean,
                          color: Color, grant: () -> Unit, showAction: Boolean = true) {
                val line = when {
                    access == MediaAccess.DENIED -> "$label: access not granted"
                    failed -> "$label: unavailable"
                    usage == null -> "$label: checking…"
                    else -> "$label: ${usage.count} · ${format(usage.bytes)}" +
                        (if (usage.unknownSizes > 0) " + ${usage.unknownSizes} unknown" else "") +
                        (if (access == MediaAccess.LIMITED) " (selected only)" else "")
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Canvas(Modifier.size(8.dp)) { drawCircle(color) }
                    Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (showAction && (access != MediaAccess.FULL || failed)) {
                        TextButton(onClick = if (failed && access != MediaAccess.DENIED) onRetry else grant) {
                            Text(if (access == MediaAccess.DENIED) "Allow" else if (failed) "Retry" else "Manage")
                        }
                    }
                }
            }
            mediaLine("Photos", media?.all?.images, photoAccess, photoFailed, categoryColors[0], onGrantPhoto)
            if (photoAccess != MediaAccess.DENIED && !photoFailed)
                mediaLine("Screenshots (estimated)", media?.all?.screenshots, photoAccess, false,
                    categoryColors[2], onGrantPhoto, showAction = false)
            mediaLine("Videos", media?.all?.videos, videoAccess, videoFailed, categoryColors[1], onGrantVideo)
            if (photoAccess == MediaAccess.LIMITED)
                Text("Limited photo access — only selected photos are visible.",
                    style = MaterialTheme.typography.labelSmall, color = colors.error)
        }
    }
}

@Composable
private fun StorageBar(parts: List<Long>, total: Long, colors: List<Color>) {
    val targets = parts.runningFold(0.0) { acc, part -> acc + part.toDouble() / total }.drop(1)
    val ends = targets.map { target ->
        animateFloatAsState(target.coerceIn(0.0, 1.0).toFloat(), tween(200), label = "storage segment").value
    }
    Canvas(Modifier.fillMaxWidth().height(8.dp).semantics {
        contentDescription = "Primary storage breakdown, known media and unclassified used space"
    }) {
        var start = 0f
        ends.forEachIndexed { index, end ->
            val right = (end * size.width).coerceIn(start, size.width)
            drawRect(colors[index], Offset(start, 0f), Size(right - start, size.height))
            start = right
        }
    }
}
