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
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.GalleryPhoto

/**
 * Independent, read-only comparison. The caller keys this session by current
 * permission and media revision. There is deliberately no Room, sorting
 * cursor or media operation callback in this screen.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun GalleryCompareScreen(
    photos: List<GalleryPhoto>,
    galleryReady: Boolean,
    galleryFailed: Boolean,
    isCurrent: (GalleryPhoto) -> Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    aliases: Map<String, String> = emptyMap()
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeKeyboard() {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }
    val gridState = rememberLazyGridState()
    var search by remember { mutableStateOf("") }
    var picks by remember { mutableStateOf(emptyList<GalleryPhoto>()) }
    var comparing by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    val available = remember(photos) { photos.toHashSet() }
    val validPicks = remember(picks, available) { picks.filter { it in available } }
    val visible = remember(photos, search, aliases) {
        val query = search.trim()
        if (query.isEmpty()) photos else photos.filter {
            it.name.contains(query, ignoreCase = true) || it.path.contains(query, ignoreCase = true) ||
                folderDisplayName(it.path, aliases).contains(query, ignoreCase = true)
        }
    }

    LaunchedEffect(validPicks, galleryReady) {
        if (validPicks != picks) picks = validPicks
        if (!galleryReady || validPicks.size != 2) comparing = false
        if (!galleryReady) scanning = false
    }

    if (galleryReady && comparing && validPicks.size == 2 && validPicks.all(isCurrent)) {
        SimilarityComparison(validPicks[0], listOf(validPicks[1]), isCurrent,
            onClose = { comparing = false }, currentLabel = "A · first photo")
        return
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }.testTag("galleryCompare")) {
        Header("Compare photos (A/B)", onBack = onClose, subtitle = "All accessible photos · read-only")
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth >= 330.dp && LocalDensity.current.fontScale <= 1.2f
                val searchField: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedTextField(search, { search = it }, singleLine = true,
                        placeholder = { Text("Search photos or folders") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = modifier.testTag("galleryCompareSearch"),
                        )
                }
                val findSimilar: @Composable (Modifier) -> Unit = { modifier ->
                    FilledTonalButton(onClick = { closeKeyboard(); scanning = true },
                        enabled = galleryReady && photos.size > 1,
                        modifier = modifier.testTag("galleryCompareSimilar")) { Text("Find similar") }
                }
                if (compact) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    searchField(Modifier.weight(1f)); findSimilar(Modifier)
                } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    searchField(Modifier.fillMaxWidth()); findSimilar(Modifier.fillMaxWidth())
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${validPicks.size}/2 selected · ${visible.size} photos",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                TextButton(onClick = { picks = emptyList() }, enabled = validPicks.isNotEmpty(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))) { Text("Clear") }
            }
            if (!galleryReady) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (galleryFailed) TextButton(onClick = onRetry) { Text("Retry gallery", color = MaterialTheme.colorScheme.onSurface) }
                    else CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface)
                }
            } else if (visible.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (photos.isEmpty()) "No accessible photos" else "No photos match your search",
                        color = MaterialTheme.colorScheme.onSurface)
                }
            } else {
                LazyVerticalGrid(columns = GridCells.Adaptive(104.dp), state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("galleryCompareGrid"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(visible, key = { it.uri.toString() }) { photo ->
                        val index = validPicks.indexOf(photo)
                        val slot = if (index == 0) "A" else "B"
                        val enabled = index >= 0 || validPicks.size < 2
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .then(if (index >= 0) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                else Modifier)
                            .semantics {
                                contentDescription = photo.name + " · " + photo.path +
                                    if (index >= 0) " · selected $slot" else ""
                                selected = index >= 0
                            }
                            .testTag("galleryComparePhoto:${photo.uri}")
                            .clickable(enabled = enabled) {
                                if (isCurrent(photo)) picks = if (index >= 0) validPicks - photo
                                    else (validPicks + photo).take(2)
                            }) {
                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                            if (index >= 0) Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
                                color = MaterialTheme.colorScheme.primary, shape = androidx.compose.foundation.shape.CircleShape) {
                                Text(slot, color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
                            }
                        }
                    }
                }
            }
            if (validPicks.isNotEmpty()) {
                validPicks.forEachIndexed { index, photo ->
                    Text((if (index == 0) "A" else "B") + " · " + photo.name,
                        color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Button(onClick = {
                if (galleryReady && validPicks.size == 2 && validPicks.all(isCurrent)) {
                    closeKeyboard()
                    comparing = true
                }
            }, enabled = galleryReady && validPicks.size == 2,
                modifier = Modifier.fillMaxWidth().testTag("galleryCompareOpen"),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))) {
                Text(if (validPicks.size == 2) "Compare A/B" else "Select two photos")
            }
        }
    }
    if (scanning && galleryReady) SimilaritySheet(photos, onClose = { scanning = false },
        isCurrent = isCurrent, wholeGallery = true)
}
