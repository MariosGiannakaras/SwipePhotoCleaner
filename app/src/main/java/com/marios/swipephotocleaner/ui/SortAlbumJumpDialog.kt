package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SortOrder
import com.marios.swipephotocleaner.data.GalleryPhoto

/** Browse the same ordered, eligible deck, not the entire gallery. Selecting a
 * tile only saves a sorting cursor; a burst stays one card in the ordinary deck. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SortAlbumJumpDialog(
    cards: List<GalleryPhoto>,
    current: GalleryPhoto?,
    bursts: Map<GalleryPhoto, List<GalleryPhoto>>,
    order: SortOrder,
    enabled: Boolean,
    ready: Boolean,
    failed: Boolean,
    isCurrent: (GalleryPhoto) -> Boolean,
    onJump: (GalleryPhoto) -> Unit,
    onClose: () -> Unit
) {
    val latestCards by rememberUpdatedState(cards)
    val latestEnabled by rememberUpdatedState(enabled && ready)
    val latestCurrentCheck by rememberUpdatedState(isCurrent)
    val latestJump by rememberUpdatedState(onJump)
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex =
        current?.let(cards::indexOf)?.coerceAtLeast(0) ?: 0)
    val shape = RoundedCornerShape(8.dp)
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        OrganizerFullscreenDialogBars()
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding().semantics { testTagsAsResourceId = true }
            .testTag("sortBrowseDialog")) {
            Header("Browse album", onBack = onClose,
                subtitle = when {
                    failed -> "Gallery unavailable"
                    !ready -> "Loading media…"
                    else -> "${cards.size} cards · ${order.label}"
                })
            Text("Select a card to jump there. Your decisions and filters stay unchanged.",
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall)
            // Keep the dialog and its lazy-grid state alive but never render
            // thumbnails from a superseded or failed gallery snapshot.
            if (!ready) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (failed) Text("Gallery unavailable. Go back to retry.",
                        Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    else androidx.compose.material3.CircularProgressIndicator()
                }
            } else if (cards.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("No eligible media remaining")
                }
            } else LazyVerticalGrid(columns = GridCells.Adaptive(100.dp), state = grid,
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("sortBrowseGrid"),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(cards, key = { it.uri.toString() }) { photo ->
                    val valid = isCurrent(photo)
                    val active = photo == current
                    val members = bursts[photo].orEmpty().size
                    Box(Modifier.aspectRatio(1f).clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .then(if (active) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                        .testTag("sortBrowseTile:${photo.uri}")
                        .clickable(enabled = enabled && valid) {
                            if (latestEnabled && photo in latestCards && latestCurrentCheck(photo))
                                latestJump(photo)
                        }
                        .semantics {
                            contentDescription = photo.name
                            selected = active
                            if (active) stateDescription = "Current card"
                        }) {
                        if (valid) GalleryImage(photo.uri, Modifier.fillMaxSize(), 260, ContentScale.Crop, photo)
                        else Text("Unavailable", Modifier.align(Alignment.Center),
                            style = MaterialTheme.typography.bodySmall)
                        val typeBadge = when {
                            members > 1 -> "$members photos"
                            photo.kind == MediaKind.VIDEO -> "Video"
                            else -> null
                        }
                        val badge = if (active) listOfNotNull("Current", typeBadge).joinToString(" · ") else typeBadge
                        if (badge != null) Surface(
                            modifier = Modifier.align(Alignment.TopStart).padding(5.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = .92f)
                        ) {
                            Text(badge, Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
