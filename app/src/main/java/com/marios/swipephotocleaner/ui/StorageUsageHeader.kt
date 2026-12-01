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
): HomeStorage {
    val context = LocalContext.current
    val reader = remember(context) { StorageUsageReader(context.applicationContext) }
    var diskLoading by remember { mutableStateOf(true) }
    val disk by produceState<DiskUsage?>(null, reader, permissionRevision, mediaRevision) {
        diskLoading = true
        value = reader.readDisk()
        diskLoading = false
    }
    val media = key(permissionRevision, mediaRevision, galleryReady, photos) {
        val usage by produceState<StorageUsage?>(null, reader) {
            if (galleryReady) value = reader.read(photos)
        }
        usage
    }
    return HomeStorage(disk, diskLoading, media)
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
    val categoryColors = if (LocalOrganizerDark.current) OrganizerStorageDark else OrganizerStorageLight
    fun format(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    Card(Modifier.fillMaxWidth().testTag("storageUsage"),
        colors = CardDefaults.cardColors(containerColor = colors.surface)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Device storage", style = MaterialTheme.typography.titleSmall)
            val disk = current.disk
            Text(if (disk != null) format(disk.available) + " free"
                else if (current.diskLoading) "Checking storage…" else "Device storage unavailable",
                style = MaterialTheme.typography.headlineSmall)
            Text(if (disk != null) format(disk.used) + " used of " + format(disk.total) + " · Primary storage"
                else "Primary storage", style = MaterialTheme.typography.labelMedium)
            val segments = disk?.let { media?.segments(it) }
            var detailed by remember { mutableStateOf(false) }
            if (disk != null) {
                LinearProgressIndicator(progress = { (disk.used.toDouble() / disk.total).coerceIn(0.0, 1.0).toFloat() },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = colors.onSurfaceVariant, trackColor = colors.surfaceContainerHighest)
                TextButton(onClick = { detailed = !detailed }) {
                    Text(if (detailed) "Hide primary breakdown" else "Primary storage breakdown")
                }
                if (detailed) {
                    val parts = segments ?: listOf(0L, 0L, 0L, disk.used, disk.available)
                    StorageBar(parts, disk.total, categoryColors)
                    Text(if (segments == null && media != null) "Category totals exceed measured usage"
                        else "Primary: known media · unclassified · free",
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            // Always reserve the same small progress slot; no artificial scan time.
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (scanning) LinearProgressIndicator(Modifier.fillMaxSize().testTag("storageScanning"))
            }
            Text("Indexed media · all volumes", style = MaterialTheme.typography.labelSmall,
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
                    if (detailed) Canvas(Modifier.size(8.dp)) { drawCircle(color) }
                    Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (showAction && (access != MediaAccess.FULL || failed)) {
                        TextButton(onClick = if (failed && access != MediaAccess.DENIED) onRetry else grant) {
                            Text(if (access == MediaAccess.DENIED) "Allow" else if (failed) "Retry" else "Manage")
                        }
                    }
                }
            }
            mediaLine("Photos", media?.all?.images, photoAccess, photoFailed, categoryColors[0], onGrantPhoto)
            mediaLine("Screenshots (estimated)", media?.all?.screenshots, photoAccess, photoFailed,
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
        animateFloatAsState(target.coerceIn(0.0, 1.0).toFloat(), tween(200, easing = OrganizerMotion.exit), label = "storage segment").value
    }
    val separator = MaterialTheme.colorScheme.surface
    Canvas(Modifier.fillMaxWidth().height(8.dp).semantics {
        contentDescription = "Primary storage breakdown, known media and unclassified used space"
    }) {
        var start = 0f
        val boundaries = mutableListOf<Float>()
        ends.forEachIndexed { index, end ->
            val right = (end * size.width).coerceIn(start, size.width)
            drawRect(colors[index], Offset(start, 0f), Size(right - start, size.height))
            val width = right - start
            val next = ends.getOrNull(index + 1)?.let { it * size.width - right } ?: 0f
            if (width >= 2.dp.toPx() && next >= 2.dp.toPx()) {
                // Keep measured segment endpoints intact; separate only readable bands.
                boundaries += right
            }
            start = right
        }
        boundaries.forEach { x -> drawLine(separator, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()) }
    }
}
