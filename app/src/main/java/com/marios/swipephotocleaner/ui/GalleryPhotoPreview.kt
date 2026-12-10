package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.core.MediaKind

/** Transient gallery-style viewer; a tap opens an image without a decision.
 * The exact filtered context is captured by the caller, never silently widened. */
/** Retains only exact preview identities across a temporary snapshot refresh. */
internal class GalleryPreviewSession {
    var current: GalleryPhoto? = null
    var info by mutableStateOf<GalleryPhoto?>(null)
    fun clear() { current = null; info = null }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun GalleryPhotoPreview(
    photos: List<GalleryPhoto>, opened: GalleryPhoto,
    isCurrent: (GalleryPhoto) -> Boolean,
    onClose: () -> Unit,
    onSelect: ((GalleryPhoto) -> Unit)? = null,
    canSelect: (GalleryPhoto) -> Boolean = { true },
    session: GalleryPreviewSession = remember(opened) { GalleryPreviewSession() }
) {
    val available = remember(photos, opened) { photos.toList() }
    val restored = session.current ?: opened
    val initial = available.indexOf(restored)
    if (initial < 0 || !isCurrent(restored)) {
        LaunchedEffect(restored) { onClose() }
        return
    }
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        OrganizerFullscreenDialogBars()
        val pager = rememberPagerState(initialPage = initial) { available.size }
        var zoomed by remember { mutableStateOf<GalleryPhoto?>(null) }
        var info by session::info
        var playingVideo by remember { mutableStateOf<GalleryPhoto?>(null) }
        val current = available.getOrNull(pager.currentPage)
        LaunchedEffect(current) { if (playingVideo != current) playingVideo = null }
        if (current == null || !isCurrent(current)) {
            LaunchedEffect(current) { onClose() }
        } else {
            SideEffect { session.current = current }
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding().semantics { testTagsAsResourceId = true }.testTag("galleryPhotoPreview")) {
                Header(current.name, onBack = onClose, subtitle = "${pager.currentPage + 1}/${available.size}")
                HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f).background(PhotoStage),
                    key = { available[it].uri.toString() },
                    userScrollEnabled = zoomed != current, beyondViewportPageCount = 1) { index ->
                    val photo = available[index]
                    if (isCurrent(photo)) {
                        DisposableEffect(photo) { onDispose { if (zoomed == photo) zoomed = null } }
                        ZoomablePreview(photo.uri, Modifier.fillMaxSize(), photo,
                            onInfo = { if (photo == current) info = photo },
                            onZoomChanged = { value ->
                                if (value) zoomed = photo else if (zoomed == photo) zoomed = null
                            })
                    } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Photo unavailable", color = androidx.compose.ui.graphics.Color.White)
                    }
                }
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = { info = current },
                        modifier = Modifier.size(48.dp).testTag("galleryPreviewInfo").semantics {
                            contentDescription = "Photo information"
                        }) { Icon(Icons.Default.Info, contentDescription = null) }
                    if (current.kind == MediaKind.VIDEO) TextButton(onClick = { playingVideo = current }) {
                        Text("Play video")
                    }
                    if (onSelect != null) TextButton(enabled = canSelect(current), onClick = {
                        if (isCurrent(current) && canSelect(current)) onSelect(current)
                    }) { Text("Select for A/B") }
                }
            }
            playingVideo?.takeIf { it == current && isCurrent(it) }?.let { video ->
                VideoPlaybackDialog(video) { playingVideo = null }
            }
            info?.takeIf(isCurrent)?.let { PhotoInfoSheet(it) { info = null } }
        }
    }
}
