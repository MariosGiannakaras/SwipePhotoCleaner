package com.marios.swipephotocleaner.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.saveable.rememberSaveable
import com.marios.swipephotocleaner.data.decisionIdentity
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
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.calendarRange
import com.marios.swipephotocleaner.core.dateFilterLabel
import java.time.Instant
import java.time.ZoneId

/**
 * Independent comparison of exact current photo identities. Local actions
 * use the shared decision journal without touching any normal sort cursor.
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
    aliases: Map<String, String> = emptyMap(),
    actions: ComparisonActions? = null,
    session: SimilaritySession? = null
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeKeyboard() {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }
    val gridState = rememberLazyGridState()
    var search by rememberSaveable { mutableStateOf("") }
    var pickKeys by rememberSaveable { mutableStateOf(arrayListOf<String?>(null, null)) }
    fun keyFor(photo: GalleryPhoto) = photo.uri.toString() + ":" + photo.decisionIdentity()
    var preview by remember { mutableStateOf<GalleryPhoto?>(null) }
    var previewItems by remember { mutableStateOf(emptyList<GalleryPhoto>()) }
    val previewSession = remember(preview) { GalleryPreviewSession() }
    var range by rememberSaveable { mutableStateOf(SortRange.ALL) }
    var periodStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var periodEnd by rememberSaveable { mutableStateOf<Long?>(null) }
    var showCustomPeriod by rememberSaveable { mutableStateOf(false) }
    val dateScope = remember(range, periodStart, periodEnd) { SortScope(range = range, periodStart = periodStart, periodEnd = periodEnd) }
    var savedFolders by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val folders = remember(savedFolders) { savedFolders.toSet() }
    var noAlbumsSelected by rememberSaveable { mutableStateOf(false) }
    var showDates by remember { mutableStateOf(false) }
    var showAlbums by remember { mutableStateOf(false) }
    var comparing by rememberSaveable { mutableStateOf(false) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    val slots = remember(pickKeys, photos) { pickKeys.map { expected ->
        expected?.let { token -> photos.firstOrNull { photo ->
            token.startsWith(photo.uri.toString() + ":") && token == keyFor(photo)
        } }
    } }
    val validPicks = slots.filterNotNull()
    val allMedia = actions?.allPhotos ?: photos
    val albums = remember(allMedia) { sourceAlbums(allMedia, allMedia) }
    val scopedPhotos = remember(photos, dateScope, folders, noAlbumsSelected) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        photos.filter {
            (!noAlbumsSelected && (folders.isEmpty() || SortScope.folderKey(it.volume, it.path) in folders)) &&
                dateScope.matchesTime(it.captureMs, it.modifiedMs, now, zone)
        }
    }
    val visible = remember(scopedPhotos, search, aliases) {
        val query = search.trim()
        scopedPhotos.filter {
            (query.isEmpty() || it.name.contains(query, ignoreCase = true) ||
                    it.path.contains(query, ignoreCase = true) ||
                    folderDisplayName(it.path, aliases).contains(query, ignoreCase = true))
        }
    }
    fun togglePick(photo: GalleryPhoto) {
        if (!isCurrent(photo)) return
        val index = slots.indexOf(photo)
        val next = if (index >= 0) index else slots.indexOf(null)
        if (next >= 0) pickKeys = ArrayList(pickKeys).also { it[next] = if (index >= 0) null else keyFor(photo) }
    }

    LaunchedEffect(slots, galleryReady) {
        if (galleryReady) {
            val validKeys = slots.map { it?.let(::keyFor) }
            if (validKeys != pickKeys) pickKeys = ArrayList(validKeys)
            if (validPicks.size != 2) comparing = false
        }
    }

    val localView = remember { ComparisonViewState() }
    val directView = session?.directComparisonView ?: localView
    fun closeComparison() { comparing = false; directView.clear() }

    // Own the whole gallery comparison route with one stable system-back
    // callback. A nested comparison may be temporarily replaced by the
    // loading/picker surface; the root callback must not drop its selection.
    BackHandler {
        if (comparing) closeComparison() else onClose()
    }
    if (galleryReady && comparing && validPicks.size == 2 && validPicks.all(isCurrent)) {
        SimilarityComparison(validPicks[0], listOf(validPicks[1]), isCurrent,
            onClose = ::closeComparison, currentLabel = "A · first photo", actions = actions,
            handleSystemBack = false, viewState = directView)
        return
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }.testTag("galleryCompare")) {
        Header("Compare photos (A/B)", onBack = onClose, subtitle = "Inspect and choose local decisions")
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                Box {
                    TextButton(onClick = { showDates = true }) { Text(dateScope.dateFilterLabel(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 190.dp)) }
                    DropdownMenu(showDates, onDismissRequest = { showDates = false }) {
                        SortRange.entries.filter { it != SortRange.SINCE_LAST }.forEach { item ->
                            DropdownMenuItem(text = { Text(item.label) }, onClick = {
                                showDates = false
                                if (item == SortRange.CUSTOM) showCustomPeriod = true
                                else { range = item; periodStart = null; periodEnd = null }
                            })
                        }
                    }
                }
                TextButton(onClick = { showAlbums = true }) {
                    Text(if (noAlbumsSelected) "No albums selected" else if (folders.isEmpty()) "All albums" else "${folders.size} albums")
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${validPicks.size}/2 selected · ${visible.size} photos",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                TextButton(onClick = { pickKeys = arrayListOf(null, null) }, enabled = validPicks.isNotEmpty(),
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
                        val index = slots.indexOf(photo)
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
                            .testTag("galleryComparePreview:${photo.uri}")
                            .clickable {
                                if (isCurrent(photo)) {
                                    closeKeyboard()
                                    previewItems = visible
                                    preview = photo
                                }
                            }) {
                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                            Box(Modifier.align(Alignment.TopEnd).padding(2.dp)) {
                                TextButton(onClick = { togglePick(photo) }, enabled = enabled,
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("galleryComparePhoto:${photo.uri}")
                                        .semantics { contentDescription = if (index >= 0)
                                            "Remove photo $slot: ${photo.name}" else "Select photo: ${photo.name}" },
                                    contentPadding = PaddingValues(4.dp)) {
                                    Surface(Modifier.size(30.dp),
                                        color = when {
                                            !enabled -> MaterialTheme.colorScheme.surfaceContainerLow
                                            index >= 0 -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                        contentColor = when {
                                            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            index >= 0 -> MaterialTheme.colorScheme.onPrimary
                                            else -> MaterialTheme.colorScheme.onSurface
                                        },
                                        shape = androidx.compose.foundation.shape.CircleShape) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(if (index >= 0) slot else "+",
                                                style = MaterialTheme.typography.labelLarge)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val inlineSlots = maxWidth >= 300.dp && LocalDensity.current.fontScale <= 1.2f
                val slot: @Composable (Int, GalleryPhoto?, Modifier) -> Unit = { index, photo, modifier ->
                    val label = if (index == 0) "A" else "B"
                    val replaceAction: @Composable () -> Unit = {
                        if (photo != null) TextButton(
                            onClick = { pickKeys = ArrayList(pickKeys).also { it[index] = null } },
                            contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Replace $label") }
                        else Text("Select from gallery", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    val name: @Composable (Modifier) -> Unit = { m ->
                        Text("$label · ${photo?.name ?: "Not selected"}", m,
                            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (inlineSlots) Column(modifier.padding(horizontal = 4.dp)) {
                        name(Modifier.fillMaxWidth())
                        replaceAction()
                    } else Row(modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        name(Modifier.weight(1f))
                        replaceAction()
                    }
                }
                if (inlineSlots) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    slots.forEachIndexed { index, photo -> slot(index, photo, Modifier.weight(1f)) }
                } else Column(Modifier.fillMaxWidth()) {
                    slots.forEachIndexed { index, photo -> slot(index, photo, Modifier.fillMaxWidth()) }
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
    preview?.takeIf { galleryReady }?.let { opened ->
        GalleryPhotoPreview(previewItems, opened, isCurrent, onClose = { preview = null },
            onSelect = { photo -> togglePick(photo); preview = null },
            canSelect = { photo -> photo in validPicks || validPicks.size < 2 }, session = previewSession)
    }
    if (showCustomPeriod) {
        val zone = ZoneId.systemDefault()
        CalendarRangeDialog(initial = dateScope.calendarRange(zone), zone = zone,
            onDismiss = { showCustomPeriod = false },
            onApply = { chosen ->
                val (start, end) = chosen.bounds(zone)
                periodStart = start; periodEnd = end; range = SortRange.CUSTOM
                showCustomPeriod = false
            })
    }
    if (showAlbums) SourceAlbumSheet(albums, folders, photos.size, galleryReady,
        noAlbumsSelected = noAlbumsSelected,
        onApply = { keys, none -> savedFolders = ArrayList(keys); noAlbumsSelected = none; showAlbums = false }, onDismiss = { showAlbums = false },
        aliases = aliases)
    val duplicateMedia = remember(allMedia, dateScope, folders, noAlbumsSelected) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        allMedia.filter {
            !noAlbumsSelected && (folders.isEmpty() || SortScope.folderKey(it.volume, it.path) in folders) &&
                dateScope.matchesTime(it.captureMs, it.modifiedMs, now, zone)
        }
    }
    if (scanning && galleryReady) SimilaritySheet(scopedPhotos, onClose = { scanning = false; session?.closeComparison(); session?.closePreview() },
        isCurrent = isCurrent, wholeGallery = range == SortRange.ALL && folders.isEmpty() && !noAlbumsSelected, actions = actions, session = session, burstPhotos = photos, duplicatePhotos = duplicateMedia)
}
