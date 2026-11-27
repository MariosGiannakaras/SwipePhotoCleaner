package com.marios.swipephotocleaner.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.SortScope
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

/** One card per exact directory and volume, including albums with nothing left to sort. */
internal fun sourceAlbums(visible: List<GalleryPhoto>, remaining: List<GalleryPhoto>): List<SourceAlbum> {
    val counts = remaining.groupingBy { SortScope.folderKey(it.volume, it.path) }.eachCount()
    val covers = linkedMapOf<String, GalleryPhoto>()
    visible.forEach { photo -> covers.putIfAbsent(SortScope.folderKey(photo.volume, photo.path), photo) }
    return covers.map { (key, cover) ->
        SourceAlbum(key, cover.volume, cover.path, cover, counts[key] ?: 0)
    }.sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.path }, { it.volume }))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceAlbumSheet(
    albums: List<SourceAlbum>,
    selected: Set<String>,
    total: Int,
    galleryReady: Boolean,
    onApply: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    galleryFailed: Boolean = false,
    onRetryGallery: () -> Unit = {}
) {
    var draftList by rememberSaveable { mutableStateOf(ArrayList(selected)) }
    val draft = draftList.toSet()
    fun choose(keys: Set<String>) { draftList = ArrayList(keys) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val displayed = remember(albums, search) {
        albums.filter { it.path.contains(search.trim(), ignoreCase = true) ||
            it.volume.contains(search.trim(), ignoreCase = true) }
    }
    var pendingTree by rememberSaveable { mutableStateOf<String?>(null) }
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pendingTree = uri.toString()
    }
    LaunchedEffect(pendingTree, galleryReady, galleryFailed, albums) {
        val result = pendingTree ?: return@LaunchedEffect
        if (galleryFailed) {
            pendingTree = null
            error = "Gallery unavailable. Retry, then choose the folder again."
            return@LaunchedEffect
        }
        if (!galleryReady) return@LaunchedEffect
        val album = matchingTreeAlbum(Uri.parse(result), albums)
        if (album != null) {
            choose(draft + album.key)
            error = null
        } else {
            error = "This folder has no eligible accessible photos, or is not a local album."
        }
        pendingTree = null
    }
    // The modal has its own window. Keep light clock/icons over the dark
    // photo/scrim, and dark navigation icons over the light sheet surface.
    ModalBottomSheet(onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            isAppearanceLightNavigationBars = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Source albums", style = MaterialTheme.typography.titleLarge)
                    Text(if (draft.isEmpty()) "All eligible albums" else "${draft.size} selected",
                        style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { showSearch = !showSearch; if (!showSearch) search = "" }) {
                    Icon(Icons.Default.Search, contentDescription = "Search albums")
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
            if (showSearch) OutlinedTextField(search, { search = it }, singleLine = true,
                placeholder = { if (search.isEmpty()) Text("Search albums") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .semantics { contentDescription = "Album search field" })
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "all") {
                    SourceAlbumCard("All photos", "$total remaining", null, draft.isEmpty(),
                        "sourceAlbumAll") { choose(emptySet()) }
                }
                items(displayed, key = { it.key }) { album ->
                    SourceAlbumCard(album.title, "${album.remaining} remaining", album.cover,
                        album.key in draft, "sourceAlbum:${album.key}", album.path + " · " + album.volume) {
                        choose(if (album.key in draft) draft - album.key else draft + album.key)
                    }
                }
            }
            if (galleryReady && draft.any { key -> albums.none { it.key == key } }) {
                Text("A selected album is currently unavailable. Choose All photos to clear the filter.",
                    Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (galleryFailed) TextButton(onClick = onRetryGallery,
                modifier = Modifier.padding(horizontal = 20.dp)) { Text("Retry gallery") }
            error?.let {
                Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { onApply(draft) }, enabled = galleryReady && pendingTree == null, modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 20.dp).testTag("applySourceAlbums")) { Text("Apply") }
        }
    }
}

@Composable
private fun SourceAlbumCard(
    title: String,
    count: String,
    cover: GalleryPhoto?,
    selected: Boolean,
    tag: String,
    detail: String? = null,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.width(142.dp).clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(if (selected) 2.dp else 1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .selectable(selected = selected, role = Role.Checkbox, onClick = onClick).testTag(tag)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.fillMaxWidth().height(98.dp).clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            if (cover == null) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(32.dp))
            } else {
                GalleryImage(cover.uri, Modifier.fillMaxSize(), 300, ContentScale.Crop, cover)
            }
            if (selected) Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp),
                shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primary
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.padding(3.dp),
                    tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall)
        Text(count, style = MaterialTheme.typography.labelSmall)
        if (detail != null) Text(detail, style = MaterialTheme.typography.labelSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
