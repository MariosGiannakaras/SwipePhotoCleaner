package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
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
    onPageChanged: (String) -> Unit,
    onBack: () -> Unit,
    path: String? = null,
    onCorrection: ((String, String, String?) -> Unit)? = null
) {
    val uris = remember(queue) { queue.map { it.photoUri } }
    val photosByUri = remember(photos, queue) {
        val current = photos.associateBy { it.uri.toString() }
        queue.mapNotNull { row -> pendingPhoto(row, current)?.let { row.photoUri to it } }.toMap()
    }
    var correction by remember(queue, photosByUri) { mutableStateOf<Pair<String, String>?>(null) }
    var folderUri by remember(queue, photosByUri) { mutableStateOf<String?>(null) }
    var folderChoice by remember(queue, photosByUri) { mutableStateOf<String?>(null) }
    var infoPhoto by remember { mutableStateOf<GalleryPhoto?>(null) }
    var playingVideo by remember { mutableStateOf<GalleryPhoto?>(null) }
    LaunchedEffect(photosByUri, uris) {
        val current = infoPhoto
        if (current != null &&
            (photosByUri[current.uri.toString()] != current || current.uri.toString() !in uris)) infoPhoto = null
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
                val start = uris.indexOfFirst { it == openedUri }.coerceAtLeast(0)
                val pager = rememberPagerState(initialPage = start) { uris.size }
                val latestOnPageChanged by rememberUpdatedState(onPageChanged)
                var zoomedUri by remember { mutableStateOf<String?>(null) }
                val currentUri = uris.getOrNull(pager.currentPage)
                LaunchedEffect(pager) {
                    snapshotFlow { pager.settledPage }.collect { page ->
                        uris.getOrNull(page)?.let(latestOnPageChanged)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack, modifier = Modifier.width(64.dp)) { Text("Back") }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        path?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
                    }
                    if (onCorrection != null && currentUri != null && photosByUri[currentUri] != null &&
                        queue.any { it.photoUri == currentUri && !it.operationLocked }) {
                        var menu by remember(currentUri) { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { menu = true }) { Text("Edit") }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                listOf("keep" to "Keep", "trash" to "Queue trash", "folder" to "Change folder",
                                    "remove" to "Remove from list").forEach { (key, label) ->
                                    DropdownMenuItem(text = { Text(label) }, enabled = key != "keep" || photosByUri[currentUri] != null,
                                        onClick = {
                                            menu = false
                                            if (key == "folder") folderUri = currentUri
                                            else correction = currentUri to key
                                        })
                                }
                            }
                        }
                    } else Spacer(Modifier.width(64.dp))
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
                LaunchedEffect(currentVideo) { if (playingVideo != currentVideo) playingVideo = null }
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
    folderUri?.let { uri ->
        FolderPicker(photos.map { it.path }.distinct(), photos, onChoose = {
            folderChoice = it; correction = uri to "folder"; folderUri = null
        }, onClose = { folderUri = null })
    }
    correction?.let { (uri, action) ->
        AlertDialog(onDismissRequest = { correction = null }, title = { Text("Change local decision?") },
            text = { Text("This only updates the pending list. No files are changed.") },
            confirmButton = { TextButton(onClick = {
                if (photosByUri[uri] != null && queue.any { it.photoUri == uri && !it.operationLocked }) onCorrection?.invoke(uri, action, folderChoice)
                correction = null; folderChoice = null
            }) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { correction = null; folderChoice = null }) { Text("Cancel") } })
    }
    playingVideo?.takeIf { photosByUri[it.uri.toString()] == it && it.uri.toString() in uris }?.let { video ->
        VideoPlaybackDialog(video) { playingVideo = null }
    }
    infoPhoto?.takeIf { photosByUri[it.uri.toString()] == it && it.uri.toString() in uris }?.let { photo ->
        PhotoInfoSheet(photo, onClose = { infoPhoto = null })
    }
}
