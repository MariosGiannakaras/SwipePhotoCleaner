package com.marios.swipephotocleaner.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.GalleryPhoto
import java.util.Locale

internal data class SourceAlbum(
    val key: String,
    val volume: String,
    val path: String,
    val cover: GalleryPhoto,
    val remaining: Int
) {
    val title: String get() = path.trimEnd('/').substringAfterLast('/')
}

/** Exact albums by default; subtree mode includes virtual parents backed by accessible media. */
internal fun sourceAlbums(visible: List<GalleryPhoto>, remaining: List<GalleryPhoto>,
                          includeSubfolders: Boolean = false): List<SourceAlbum> {
    fun paths(photo: GalleryPhoto) = if (includeSubfolders) FolderRules.ancestors(photo.path) else listOf(photo.path)
    val counts = mutableMapOf<String, Int>()
    remaining.forEach { photo -> paths(photo).forEach { path ->
        val key = SortScope.folderKey(photo.volume, path)
        counts[key] = (counts[key] ?: 0) + 1
    } }
    val albums = linkedMapOf<String, SourceAlbum>()
    visible.forEach { photo -> paths(photo).forEach { path ->
        val key = SortScope.folderKey(photo.volume, path)
        albums.putIfAbsent(key, SourceAlbum(key, photo.volume, path, photo, counts[key] ?: 0))
    } }
    return albums.values.sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.path }, { it.volume }))
}

/** The system browser is only a way to select a local MediaStore directory.
 * Do not take broad URI grants or treat a cloud/document provider as a photo source. */
internal data class LocalTreeFolder(val volume: String, val path: String)

internal fun localTreeFolder(uri: Uri): LocalTreeFolder? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val doc = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
    val volumeToken = doc.substringBefore(':', "")
    val path = doc.substringAfter(':', "").trimEnd('/')
    if (volumeToken.isBlank() || path.isBlank()) return null
    val volume = if (volumeToken.equals("primary", ignoreCase = true)) "external_primary" else volumeToken
    return LocalTreeFolder(volume, path)
}

internal fun matchingTreeAlbum(uri: Uri, albums: List<SourceAlbum>): SourceAlbum? {
    val folder = localTreeFolder(uri) ?: return null
    return albums.singleOrNull {
        it.volume.equals(folder.volume, ignoreCase = true) && it.path.trimEnd('/') == folder.path
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SourceAlbumSheet(
    albums: List<SourceAlbum>,
    selected: Set<String>,
    total: Int,
    galleryReady: Boolean,
    onApply: (Set<String>, Boolean, Boolean, Boolean) -> Unit,
    onDismiss: () -> Unit,
    galleryFailed: Boolean = false,
    onRetryGallery: () -> Unit = {},
    aliases: Map<String, String> = emptyMap(),
    allLabel: String = "All photos",
    noAlbumsSelected: Boolean = false,
    countSuffix: String = "remaining",
    includeSubfolders: Boolean? = null,
    albumsWithSubfolders: List<SourceAlbum> = albums,
    allExcept: Boolean = false
) {
    fun countText(count: Long, compact: Boolean = false): String {
        val number = java.text.NumberFormat.getIntegerInstance(Locale.US).format(count)
        val suffix = when (countSuffix) {
            "available items" -> if (compact) { if (count == 1L) "item" else "items" }
                else if (count == 1L) "available item" else "available items"
            "available photos" -> if (compact) { if (count == 1L) "photo" else "photos" }
                else if (count == 1L) "available photo" else "available photos"
            else -> countSuffix
        }
        return "$number $suffix"
    }
    var draftList by rememberSaveable { mutableStateOf(ArrayList(selected)) }
    val draft = draftList.toSet()
    var draftSubfolders by rememberSaveable { mutableStateOf(includeSubfolders == true) }
    val availableAlbums = if (draftSubfolders) albumsWithSubfolders else albums
    val availableKeys = remember(availableAlbums) { availableAlbums.mapTo(HashSet()) { it.key } }
    var draftAll by rememberSaveable { mutableStateOf(allExcept || (selected.isEmpty() && !noAlbumsSelected)) }
    fun choose(keys: Set<String>, all: Boolean = draftAll) {
        draftList = ArrayList(keys)
        draftAll = all
    }
    val draftScope = remember(draft, draftAll, draftSubfolders) {
        SortScope(folders = draft, includeSubfolders = draftSubfolders,
            noAlbumsSelected = !draftAll && draft.isEmpty(), allExcept = draftAll && draft.isNotEmpty())
    }
    val selectedCount = remember(albums, draftScope) {
        albums.sumOf { if (draftScope.containsFolder(it.volume, it.path)) it.remaining.toLong() else 0L }
    }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val displayed = remember(availableAlbums, search, aliases) {
        availableAlbums.filter { it.path.contains(search.trim(), ignoreCase = true) ||
            it.volume.contains(search.trim(), ignoreCase = true) || folderDisplayName(it.path, aliases).contains(search.trim(), ignoreCase = true) }
    }
    var pendingTree by rememberSaveable { mutableStateOf<String?>(null) }
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pendingTree = uri.toString()
    }
    LaunchedEffect(pendingTree, galleryReady, galleryFailed, availableAlbums) {
        val result = pendingTree ?: return@LaunchedEffect
        if (galleryFailed) {
            pendingTree = null
            error = "Gallery unavailable. Retry, then choose the folder again."
            return@LaunchedEffect
        }
        if (!galleryReady) return@LaunchedEffect
        val album = matchingTreeAlbum(Uri.parse(result), availableAlbums)
        if (album != null) {
            val included = draftScope.containsFolder(album.volume, album.path)
            val proposed = if (draftAll) draft - album.key else draft + album.key
            val proposedScope = SortScope(folders = proposed, includeSubfolders = draftSubfolders,
                noAlbumsSelected = !draftAll && proposed.isEmpty(), allExcept = draftAll && proposed.isNotEmpty())
            if (!proposedScope.containsFolder(album.volume, album.path)) {
                error = "This album is omitted by a selected parent. Change the parent selection first."
            } else {
                if (!included) choose(proposed)
                error = null
            }
        } else {
            error = if (allLabel == "All photos") "This folder has no eligible accessible photos, or is not a local album." else "This folder has no eligible accessible media, or is not a local album."
        }
        pendingTree = null
    }
    // The modal has its own window. Theme-aware bars keep clock and
    // navigation glyphs legible over the scrim and sheet surface.
    ModalBottomSheet(onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(bottom = 12.dp)
            .semantics { testTagsAsResourceId = true },
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Source albums", style = MaterialTheme.typography.titleLarge)
                    val summary = if (draftAll && draft.isNotEmpty()) "All except ${draft.size}" else if (draftAll) "All eligible albums" else if (draft.isEmpty()) "No albums selected" else "${draft.size} selected"
                    Text("$summary · ${countText(selectedCount)}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = {
                    runCatching { browser.launch(null) }.onFailure {
                        error = "Android folder browser is unavailable."
                    }
                }) {
                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Browse")
                }
            }
            OutlinedTextField(search, { search = it }, singleLine = true,
                label = { Text("Search albums") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .testTag("sourceAlbumSearch").semantics { contentDescription = "Album search field" })
            if (includeSubfolders != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 48.dp)
                    .toggleable(value = draftSubfolders, role = Role.Switch,
                        onValueChange = { draftSubfolders = it }).testTag("sourceIncludeSubfolders"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Include subfolders", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = draftSubfolders, onCheckedChange = null)
                }
            }
            LazyColumn(
                Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 440.dp).testTag("sourceAlbumList"),
                contentPadding = PaddingValues(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                item(key = "all") {
                    SourceAlbumRow(allLabel, countText(total.toLong()), null, draftAll && draft.isEmpty(),
                        "sourceAlbumAll", partial = draftAll && draft.isNotEmpty()) { choose(emptySet(), all = true) }
                }
                item(key = "none") {
                    CompactScanAction("Clear selection", Icons.Default.Close,
                        onClick = { choose(emptySet(), all = false) },
                        modifier = Modifier.fillMaxWidth().testTag("sourceAlbumNone"))
                }
                items(displayed, key = { it.key }) { album ->
                    val selectedHere = draftScope.containsFolder(album.volume, album.path)
                    val inherited = draftSubfolders && album.key !in draft && selectedHere != draftAll
                    val detail = album.path + (if (album.volume.equals("external_primary", true)) "" else " · ${album.volume}") +
                        (if (inherited) (if (draftAll) " · Omitted by parent" else " · Included by parent") else "") +
                        if (album.remaining == 0 && countSuffix in listOf("available items", "available photos"))
                            " · No items in current scope" else ""
                    SourceAlbumRow(folderDisplayName(album.path, aliases), countText(album.remaining.toLong(), compact = true), album.cover,
                        selectedHere, "sourceAlbum:${album.key}", detail, enabled = !inherited) {
                        choose(if (album.key in draft) draft - album.key else draft + album.key)
                    }
                }
                if (displayed.isEmpty()) item {
                    Text("No matching albums", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (galleryReady && draft.any { it !in availableKeys }) {
                Text(if (draftAll) "An omitted album is currently unavailable. Its exclusion is retained." else "A selected album is currently unavailable. Choose $allLabel to clear the filter.",
                    Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (galleryFailed) TextButton(onClick = onRetryGallery,
                modifier = Modifier.padding(horizontal = 20.dp)) { Text("Retry gallery") }
            error?.let {
                Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag("cancelSourceAlbums")) { Text("Cancel") }
                Button(onClick = { onApply(draft, !draftAll && draft.isEmpty(), draftSubfolders, draftAll && draft.isNotEmpty()) },
                    enabled = galleryReady && pendingTree == null,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("applySourceAlbums")) { Text("Apply") }
            }
        }
    }
}

@Composable
private fun SourceAlbumRow(
    title: String,
    count: String,
    cover: GalleryPhoto?,
    selected: Boolean,
    tag: String,
    detail: String? = null,
    enabled: Boolean = true,
    partial: Boolean = false,
    onClick: () -> Unit
) {
    val state = when {
        partial -> ToggleableState.Indeterminate
        selected -> ToggleableState.On
        else -> ToggleableState.Off
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.Checkbox, onClick = onClick)
            .semantics { stateDescription = when (state) {
                ToggleableState.On -> "Selected"
                ToggleableState.Off -> "Not selected"
                ToggleableState.Indeterminate -> "All except selected omissions"
            } }.testTag(tag)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            if (cover == null) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(25.dp))
            } else {
                GalleryImage(cover.uri, Modifier.fillMaxSize(), 160, ContentScale.Crop, cover)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(if (detail == null) count else "$count · $detail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TriStateCheckbox(state = state, onClick = null, enabled = enabled)
    }
}
