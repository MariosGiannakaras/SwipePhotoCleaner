package com.marios.swipephotocleaner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.data.GalleryPhoto

/** Destination/exclusion paths deliberately remain volume-relative, unlike
 * exact source-album identities. The browser chooses only a local directory. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun FolderPicker(
    paths: List<String>,
    photos: List<GalleryPhoto>,
    exclusions: Boolean = false,
    onChoose: (String) -> Unit,
    onClose: () -> Unit
) {
    var newFolder by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val grouped = remember(photos) { photos.groupBy { it.path } }
    val visible = remember(paths, query) {
        paths.distinct().sorted().filter { it.contains(query.trim(), ignoreCase = true) }
    }
    val latestChoose by rememberUpdatedState(onChoose)
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val folder = localTreeFolder(uri)
            val path = folder?.let { FolderRules.normalize(it.path + "/") }
            if (path == null) error = "Choose a local storage folder, not a provider or storage root."
            else latestChoose(path)
        }
    }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Choose folder", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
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
            Text(if (exclusions) "Exclusion paths apply on all storage volumes."
                else "Destinations are relative to each photo's current storage volume; no cross-volume moves.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text("Search folders") }, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 230.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(visible, key = { it }) { path ->
                    val images = grouped[path].orEmpty()
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .clickable { onChoose(path) }.padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                            val cover = images.firstOrNull()
                            if (cover != null) GalleryImage(cover.uri, Modifier.fillMaxSize(), 192, ContentScale.Crop, cover)
                            else Icon(Icons.Default.Folder, contentDescription = null)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(path, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${images.size} accessible photos", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (visible.isEmpty()) item { Text("No matching albums", style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            OutlinedTextField(
                newFolder, { newFolder = it }, singleLine = true,
                label = { Text("New folder (e.g. Pictures/Sorted)") },
                modifier = Modifier.fillMaxWidth().testTag("folderPickerNew")
            )
            Button(
                onClick = { FolderRules.normalize(newFolder)?.let(onChoose) },
                enabled = FolderRules.normalize(newFolder) != null,
                modifier = Modifier.fillMaxWidth().testTag("folderPickerUseNew")
            ) { Text("Use new folder") }
        }
    }
}
