package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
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

@OptIn(ExperimentalLayoutApi::class)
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
    val disk = current.disk
    var detailed by rememberSaveable { mutableStateOf(false) }
    val segments = disk?.let { media?.segments(it) }
    @Composable
    fun diskSummary(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Device storage", Modifier.testTag("storageDiskTitle"),
                style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
            Text(if (disk != null) format(disk.available) + " free"
                else if (current.diskLoading) "Checking storage…" else "Device storage unavailable",
                Modifier.testTag("storageDiskFree").loadedValueEntrance(disk != null),
                style = if (disk != null) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
                    else MaterialTheme.typography.titleSmall,
                color = if (disk != null) colors.primary else colors.onSurface)
            Text(if (disk != null) format(disk.used) + " used of " + format(disk.total)
                else "Primary storage", Modifier.testTag("storageDiskUsed").loadedValueEntrance(disk != null), style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
            if (disk != null) {
                Text("Primary storage", Modifier.testTag("storagePrimaryLabel"),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                LinearProgressIndicator(progress = { disk.fraction },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                    color = colors.primary, trackColor = colors.surfaceContainerHighest)
            }
        }
    }
    @Composable
    fun mediaLine(label: String, usage: MediaUsage?, access: MediaAccess, failed: Boolean,
                  color: Color, grant: () -> Unit, showAction: Boolean = true,
                  lineModifier: Modifier = Modifier) {
        val line = when {
            access == MediaAccess.DENIED -> "$label: access not granted"
            failed -> "$label: unavailable"
            usage == null -> "$label: checking…"
            else -> "$label: ${usage.count} · ${format(usage.bytes)}" +
                (if (usage.unknownSizes > 0) " + ${usage.unknownSizes} unknown" else "") +
                (if (access == MediaAccess.LIMITED) " (selected only)" else "")
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // The color key is always present, not only after expansion. Permission
            // and failure states remain legible as plain text with a neutral marker.
            Canvas(Modifier.size(7.dp)) {
                drawCircle(if (access != MediaAccess.DENIED && !failed && usage != null) color else colors.outline)
            }
            Text(line, Modifier.weight(1f).then(lineModifier)
                .loadedValueEntrance(access != MediaAccess.DENIED && !failed && usage != null), style = MaterialTheme.typography.bodySmall)
            if (showAction && (access != MediaAccess.FULL || failed)) {
                TextButton(onClick = if (failed && access != MediaAccess.DENIED) onRetry else grant) {
                    Text(if (access == MediaAccess.DENIED) "Allow" else if (failed) "Retry" else "Manage")
                }
            }
        }
    }
    @Composable
    fun mediaSummary(modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Indexed media · all volumes", Modifier.testTag("storageIndexedTitle"),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
            mediaLine("Photos", media?.all?.photos, photoAccess, photoFailed, colors.onSurfaceVariant, onGrantPhoto,
                lineModifier = Modifier.testTag("storagePhotoLine"))
            mediaLine("Videos", media?.all?.videos, videoAccess, videoFailed, categoryColors[1], onGrantVideo,
                lineModifier = Modifier.testTag("storageVideoLine"))
            if (photoAccess == MediaAccess.LIMITED)
                Text("Limited photo access — only selected photos are visible.",
                    style = MaterialTheme.typography.labelSmall, color = colors.error)
        }
    }
    @Composable
    fun detailsToggle() {
        IconButton(onClick = { detailed = !detailed },
            modifier = Modifier.size(48.dp).testTag("storageDetails")) {
            Icon(if (detailed) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (detailed) "Hide storage breakdown" else "Primary storage breakdown")
        }
    }
    OutlinedCard(Modifier.fillMaxWidth().testTag("storageUsage"),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, colors.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Compact only when both media access rows are informational. Permission/retry
                // buttons, limited selections and large-type layouts receive a full-width row.
                val compact = maxWidth >= 288.dp && LocalDensity.current.fontScale <= 1.15f &&
                    photoAccess == MediaAccess.FULL && videoAccess == MediaAccess.FULL && !photoFailed && !videoFailed
                if (compact) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        diskSummary(Modifier.weight(1f))
                        VerticalDivider(Modifier.fillMaxHeight(), color = colors.outlineVariant)
                        mediaSummary(Modifier.weight(1.22f))
                        detailsToggle()
                    }
                } else {
                    // BoxWithConstraints, like Box, overlays its direct children.
                    // Stack full-width access/retry and large-text rows explicitly.
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            diskSummary(Modifier.weight(1f))
                            detailsToggle()
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                        mediaSummary(Modifier.fillMaxWidth())
                    }
                }
            }
            // Reserve a thin slot so scan completion does not shift adjacent tap targets.
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (scanning) LinearProgressIndicator(Modifier.fillMaxSize().testTag("storageScanning"))
            }
            AnimatedVisibility(visible = detailed,
                enter = expandVertically(animationSpec = tween(200, easing = OrganizerMotion.exit)) +
                    fadeIn(tween(200, easing = OrganizerMotion.exit)),
                exit = shrinkVertically(animationSpec = tween(200, easing = OrganizerMotion.exit)) +
                    fadeOut(tween(150, easing = OrganizerMotion.exit))) {
                Column(Modifier.fillMaxWidth().testTag("storageBreakdown"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider(color = colors.outlineVariant)
                    if (disk != null) {
                        val parts = segments ?: listOf(0L, 0L, 0L, disk.used, disk.available)
                        Text("Primary storage breakdown", style = MaterialTheme.typography.titleSmall)
                        StorageBar(parts, disk.total, categoryColors)
                        Text(if (segments == null && media != null) "Category totals exceed measured usage"
                            else "Primary: known media · unclassified · free",
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        // Explicit text keys; these are primary-volume bands, unlike
                        // the all-volume index above. No speculative category share.
                        if (segments != null) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                StorageKey("Other photos", categoryColors[0])
                                StorageKey("Videos", categoryColors[1])
                                StorageKey("Screenshots (estimated)", categoryColors[2])
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StorageKey("Unclassified", categoryColors[3])
                            StorageKey("Free", categoryColors[4])
                        }
                    }
                    mediaLine("Screenshots (estimated subset)", media?.all?.screenshots, photoAccess, photoFailed,
                        categoryColors[2], onGrantPhoto, showAction = false,
                        lineModifier = Modifier.testTag("storageScreenshotSubset"))
                }
            }
        }
    }
}

@Composable
private fun StorageKey(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(7.dp)) { drawCircle(color) }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StorageBar(parts: List<Long>, total: Long, colors: List<Color>) {
    val targets = parts.runningFold(0.0) { acc, part -> acc + part.toDouble() / total }.drop(1)
    val ends = targets.map { target ->
        animateFloatAsState(target.coerceIn(0.0, 1.0).toFloat(), tween(200, easing = OrganizerMotion.exit), label = "storage segment").value
    }
    val separator = MaterialTheme.colorScheme.surface
    Canvas(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).semantics {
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
