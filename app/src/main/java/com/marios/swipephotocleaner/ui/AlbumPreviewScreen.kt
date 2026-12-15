package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
import kotlinx.coroutines.flow.collect

/** Read-only album for the exact Review queue; pages never classify or execute media. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AlbumPreviewScreen(
    title: String,
    queue: List<PendingDecision>,
    photos: List<GalleryPhoto>,
    openedUri: String?,
    onPageChanged: (String, Int) -> Unit,
    onBack: () -> Unit,
    path: String? = null,
    openedIndex: Int = 0,
    aliases: Map<String, String> = emptyMap(),
    busy: Boolean = false,
    galleryReady: Boolean = true,
    showDecisionContext: Boolean = true,
    onCorrection: ((PendingDecision, String, String?) -> Unit)? = null
) {
    val uris = remember(queue) { queue.map { it.photoUri } }
    // This history is in-memory only; the parent saves one URI and ordinal.
    val history = remember { PreviewQueueHistory() }
    val start = remember(uris) { previewPageIndex(history.uris, uris, openedUri, openedIndex) }
    SideEffect { history.uris = uris }
    val rowsByUri = remember(queue) { queue.associateBy { it.photoUri } }
    val photosByUri = remember(photos, queue) {
        val current = photos.associateBy { it.uri.toString() }
        queue.mapNotNull { row -> pendingPhoto(row, current)?.let { row.photoUri to it } }.toMap()
    }
    var correction by remember(queue, photosByUri) { mutableStateOf<PreviewCorrection?>(null) }
    var folderRow by remember(queue, photosByUri) { mutableStateOf<PendingDecision?>(null) }
    var infoPhoto by remember { mutableStateOf<GalleryPhoto?>(null) }
    var playingVideo by remember { mutableStateOf<GalleryPhoto?>(null) }
    val infoSession = remember(infoPhoto) { PhotoInfoSession() }
    val videoSession = remember(playingVideo) { VideoPreviewSession() }
    LaunchedEffect(photosByUri, uris, galleryReady) {
        val current = infoPhoto
        if (current != null &&
            (galleryReady && photosByUri[current.uri.toString()] != current ||
                current.uri.toString() !in uris)) infoPhoto = null
    }
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("albumPreview")) {
        if (uris.isEmpty()) {
            Header(title, onBack, onDarkSurface = false, trailingText = "0/0", subtitle = path)
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("No pending photos", color = MaterialTheme.colorScheme.onSurface)
            }
        } else {
            // Re-anchor on queue membership/order changes; do not silently reuse
            // a page index for a different folder or an unavailable stale URI.
            key(uris) {
                val pager = rememberPagerState(initialPage = start) { uris.size }
                val latestOnPageChanged by rememberUpdatedState(onPageChanged)
                var zoomedUri by remember { mutableStateOf<String?>(null) }
                val currentUri = uris.getOrNull(pager.currentPage)
                val currentRow = rowsByUri[currentUri]
                LaunchedEffect(pager) {
                    snapshotFlow { pager.settledPage }.collect { page ->
                        uris.getOrNull(page)?.let { latestOnPageChanged(it, page) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    NavigateBackButton(onBack)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        path?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
                    }
                    if (onCorrection != null && currentRow != null && photosByUri[currentUri] != null && !currentRow.operationLocked) {
                        var menu by remember(currentRow, busy) { mutableStateOf(false) }
                        Box {
                            IconButton(enabled = galleryReady && !busy && !pager.isScrollInProgress, onClick = { menu = true },
                                modifier = Modifier.size(48.dp).testTag("previewEdit").semantics {
                                    contentDescription = "Edit pending decision"
                                }) { Icon(Icons.Default.Edit, contentDescription = null) }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                listOf("keep" to "Keep", "trash" to "Queue trash", "folder" to "Change folder",
                                    "remove" to "Undo decision").filter { (key, _) -> key != "trash" || currentRow.target != "trash" }.forEach { (key, label) ->
                                    if (key == "remove") HorizontalDivider()
                                    CompactMenuItem(text = { Text(label) },
                                        leadingIcon = { CompactMenuIcon(when (key) {
                                            "keep" -> Icons.Default.Check
                                            "trash" -> Icons.Default.Delete
                                            "folder" -> Icons.Default.Folder
                                            else -> Icons.AutoMirrored.Filled.Undo
                                        }) },
                                        modifier = Modifier.testTag("previewDecision:$key").semantics { testTagsAsResourceId = true }, enabled = galleryReady && !busy && !pager.isScrollInProgress,
                                        onClick = {
                                            menu = false
                                            latestOnPageChanged(currentRow.photoUri, pager.currentPage)
                                            if (key == "folder") folderRow = currentRow
                                            else correction = PreviewCorrection(currentRow, key, null)
                                        })
                                }
                            }
                        }
                    } else Spacer(Modifier.width(48.dp))
                }
                currentRow?.takeIf { showDecisionContext || it.operationState != "pending" }?.let { row ->
                    val status = when {
                        row.operationLocked -> " · Verification required"
                        row.operationState == "failed" -> " · Failed"
                        else -> ""
                    }
                    Text(previewPendingLabel(row, aliases) + status,
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("previewPendingDecision"),
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                }
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxWidth().weight(1f).background(PhotoStage),
                    key = { uris[it] },
                    beyondViewportPageCount = 1,
                    userScrollEnabled = zoomedUri == null || zoomedUri != currentUri
                ) { page ->
                    val uri = uris[page]
                    val photo = photosByUri[uri]
                    if (photo != null) {
                        // Reset both the image transform and pager lock when a
                        // media revision/access snapshot replaces this page.
                        DisposableEffect(photo) {
                            onDispose { if (zoomedUri == uri) zoomedUri = null }
                        }
                        ZoomablePreview(photo.uri, Modifier.fillMaxSize(), photo,
                            onInfo = { if (uri == currentUri) infoPhoto = photo }) { zoomed ->
                            if (zoomed) zoomedUri = uri
                            else if (zoomedUri == uri) zoomedUri = null
                        }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Photo unavailable with current gallery access.", color = Color.White)
                        }
                    }
                }
                val currentVideo = photosByUri[currentUri]?.takeIf { it.kind == MediaKind.VIDEO }
                LaunchedEffect(currentVideo, currentUri, galleryReady) {
                    if (playingVideo?.uri?.toString() != currentUri ||
                        galleryReady && playingVideo != currentVideo) playingVideo = null
                }
                if (currentVideo != null) TextButton(onClick = { playingVideo = currentVideo },
                    modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Play video" + (currentVideo.durationMs?.let { " · " + durationLabel(it) } ?: ""))
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text("${pager.currentPage + 1}/${uris.size}",
                            Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    folderRow?.let { row ->
        FolderPicker(photos.map { it.path }.distinct(), photos, onChoose = {
            correction = PreviewCorrection(row, "folder", it); folderRow = null
        }, onClose = { folderRow = null }, aliases = aliases)
    }
    correction?.let { edit ->
        val row = edit.row
        val issue = previewCorrectionIssue(row, edit.action, edit.path)
        val valid = galleryReady && !busy && issue == null && photosByUri[row.photoUri] != null &&
            rowsByUri[row.photoUri] == row && !row.operationLocked
        AlertDialog(onDismissRequest = { correction = null }, title = { Text(if (edit.action == "remove") "Undo decision?" else "Change local decision?") },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.originalName)
                Text("Current: " + previewPendingLabel(row, aliases))
                Text("New: " + previewCorrectionLabel(edit.action, edit.path, aliases))
                issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("This only updates the pending list. No files are changed. Android consent is required before a physical operation.")
            } },
            confirmButton = { TextButton(enabled = valid, modifier = Modifier.testTag("previewCorrectionConfirm"), onClick = {
                if (valid) onCorrection?.invoke(row, edit.action, edit.path)
                correction = null
            }) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { correction = null }) { Text("Cancel") } })
    }
    playingVideo?.takeIf { galleryReady && photosByUri[it.uri.toString()] == it && it.uri.toString() in uris }?.let { video ->
        VideoPlaybackDialog(video, videoSession) { playingVideo = null }
    }
    infoPhoto?.takeIf { galleryReady && photosByUri[it.uri.toString()] == it && it.uri.toString() in uris }?.let { photo ->
        PhotoInfoSheet(photo, infoSession, onClose = { infoPhoto = null })
    }
}

private class PreviewQueueHistory(var uris: List<String> = emptyList())
private data class PreviewCorrection(val row: PendingDecision, val action: String, val path: String?)
