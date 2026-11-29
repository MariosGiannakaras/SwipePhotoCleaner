package com.marios.swipephotocleaner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
    onClose: () -> Unit,
    aliases: Map<String, String> = emptyMap()
) {
    var newFolder by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val grouped = remember(photos) { photos.groupBy { it.path } }
    val rows = remember(paths, exclusions) {
        if (exclusions) FolderRules.directoryTree(paths)
        else paths.distinct().sorted().map { FolderRules.DirectoryRow(it, 0) }
    }
    val visible = remember(rows, query, aliases) {
        rows.filter { it.path.contains(query.trim(), ignoreCase = true) || folderDisplayName(it.path, aliases).contains(query.trim(), ignoreCase = true) }
    }
    val summaries = remember(photos, exclusions) {
        if (exclusions) folderTreeSummaries(photos) else emptyMap()
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestChoose by rememberUpdatedState(onChoose)
    fun choose(path: String) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        latestChoose(path)
    }
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val folder = localTreeFolder(uri)
            val path = folder?.let { FolderRules.normalize(it.path + "/") }
            if (path == null) error = "Choose a local storage folder, not a provider or storage root."
            else choose(path)
        }
    }
    // An expanded sheet with a bounded list leaves the new-folder input and
    // confirmation visible when Android's IME reduces the available height.
    ModalBottomSheet(onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
            .imePadding().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Choose folder", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    focusManager.clearFocus(force = true)
                    keyboard?.hide()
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
                placeholder = { if (query.isEmpty()) Text("Search folders") },
                modifier = Modifier.fillMaxWidth().testTag("folderPickerSearch")
                    .semantics { contentDescription = "Search folders" })
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(visible, key = { it.path }) { row ->
                    val path = row.path
                    val images = grouped[path].orEmpty()
                    val summary = summaries[FolderRules.directoryKey(path)]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .testTag("folderPickerPath:$path").clickable { choose(path) }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        FolderTreeIndent(row.depth)
                        FolderTreeThumbnail(if (exclusions) summary?.cover else images.firstOrNull(),
                            if (exclusions) 40.dp else 48.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (!exclusions || row.depth > 0 && query.isBlank())
                                folderDisplayName(path, aliases) else if (FolderRules.directoryKey(path) in aliases) folderDisplayName(path, aliases) else path,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!exclusions || FolderRules.directoryKey(path) in aliases) Text(path, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall)
                            Text("${if (exclusions) summary?.count ?: 0 else images.size} accessible photos" +
                                if (exclusions) " in branch" else "",
                                style = MaterialTheme.typography.labelSmall)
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
                onClick = { FolderRules.normalize(newFolder)?.let { choose(it) } },
                enabled = FolderRules.normalize(newFolder) != null,
                modifier = Modifier.fillMaxWidth().testTag("folderPickerUseNew")
            ) { Text("Use new folder") }
        }
    }
}
