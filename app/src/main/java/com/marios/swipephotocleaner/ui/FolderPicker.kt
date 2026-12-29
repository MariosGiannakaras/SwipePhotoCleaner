package com.marios.swipephotocleaner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.GalleryPhoto

private fun exclusionStateText(state: FolderRules.ExclusionState, mixed: Boolean): String =
    when (state) {
        FolderRules.ExclusionState.INCLUDED -> "Included"
        FolderRules.ExclusionState.EXCLUDED -> "Excluded"
        FolderRules.ExclusionState.INHERITED -> "Excluded by parent"
    } + if (mixed) " · exceptions" else ""

/** Shared text/icon/color treatment: an inherited rule is not an explicit exclusion. */
@Composable
internal fun FolderExclusionStateLabel(state: FolderRules.ExclusionState,
    modifier: Modifier = Modifier, mixed: Boolean = false) {
    val (icon, color) = when (state) {
        FolderRules.ExclusionState.INCLUDED -> Icons.Default.Check to MaterialTheme.colorScheme.tertiary
        FolderRules.ExclusionState.EXCLUDED -> Icons.Default.Close to MaterialTheme.colorScheme.error
        FolderRules.ExclusionState.INHERITED -> Icons.Default.Warning to
            (if (LocalOrganizerDark.current) Color(0xFFD9AC68) else Color(0xFF80500C))
    }
    val label = exclusionStateText(state, mixed)
    Row(modifier.semantics { stateDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Text(label, color = color, style = MaterialTheme.typography.labelSmall)
    }
}

/** Destination/exclusion paths deliberately remain volume-relative, unlike
 * exact source-album identities. The browser chooses only a local directory. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun FolderPicker(
    paths: List<String>,
    photos: List<GalleryPhoto>,
    exclusions: Boolean = false,
    onChoose: (String) -> Unit,
    onClose: () -> Unit,
    aliases: Map<String, String> = emptyMap(),
    exclusionRules: Map<String, Boolean> = emptyMap(),
    onToggleExclusion: ((String, Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("recent_folders", android.content.Context.MODE_PRIVATE) }
    val recent = remember(preferences, exclusions) {
        if (exclusions) emptyList() else runCatching {
            val array = org.json.JSONArray(preferences.getString("paths", "[]"))
            (0 until array.length()).mapNotNull { FolderRules.normalize(array.getString(it)) }.distinct().take(12)
        }.getOrDefault(emptyList())
    }
    var showNewFolder by rememberSaveable { mutableStateOf(false) }
    var newFolder by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val mediaLabel = if (photos.any { it.kind == MediaKind.VIDEO }) "items" else "photos"
    val grouped = remember(photos) { photos.groupBy { it.path } }
    val rows = remember(paths, exclusions, recent, exclusionRules.keys) {
        if (exclusions) FolderRules.directoryTree(paths + exclusionRules.keys)
        else (recent + paths.sorted()).distinct().map { FolderRules.DirectoryRow(it, 0) }
    }
    val visible = remember(rows, query, aliases) {
        rows.filter { it.path.contains(query.trim(), ignoreCase = true) || folderDisplayName(it.path, aliases).contains(query.trim(), ignoreCase = true) }
    }
    val summaries = remember(photos, exclusions) {
        if (exclusions) folderTreeSummaries(photos) else emptyMap()
    }
    val mixedBranches = remember(exclusions, exclusionRules) {
        if (exclusions) FolderRules.mixedExclusionBranches(exclusionRules) else emptySet()
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestChoose by rememberUpdatedState(onChoose)
    fun choose(path: String) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        if (!exclusions) FolderRules.normalize(path)?.let { safe ->
            runCatching {
                preferences.edit().putString("paths", org.json.JSONArray(
                    (listOf(safe) + recent.filterNot { FolderRules.sameDirectory(it, safe) }).take(12)
                ).toString()).apply()
            }
        }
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
    // New paths are entered in the same full-screen picker, not another window.
    fun back() {
        if (showNewFolder) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
            showNewFolder = false
        } else onClose()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      OrganizerFullscreenDialogBars()
      Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }
            .safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                NavigateBackButton(::back)
                Text(if (showNewFolder) "New folder" else "Choose folder", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                if (!showNewFolder) TextButton(onClick = {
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
            if (showNewFolder) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newFolder, { newFolder = it }, singleLine = true,
                        label = { Text("Folder path") },
                        placeholder = { Text("Pictures/Sorted") },
                        modifier = Modifier.fillMaxWidth().testTag("folderPickerNew"))
                    Text(if (exclusions) "Applies on all storage volumes." else "Same storage volume as the photo.",
                        style = MaterialTheme.typography.bodySmall)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = ::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                        Button(onClick = { FolderRules.normalize(newFolder)?.let { choose(it) } },
                            enabled = FolderRules.normalize(newFolder) != null,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("folderPickerUseNew")) { Text("Use folder") }
                    }
                }
            } else {
            Text(if (exclusions) "Tap to include or exclude. Applies on all storage volumes."
                else "Destinations are relative to each photo's current storage volume; no cross-volume moves.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(query, { query = it }, singleLine = true,
                placeholder = { if (query.isEmpty()) Text("Search folders") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().testTag("folderPickerSearch")
                    .semantics { contentDescription = "Search folders" })
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("folderPickerList"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(visible, key = { it.path }) { row ->
                    val path = row.path
                    val images = grouped[path].orEmpty()
                    val summary = summaries[FolderRules.directoryKey(path)]
                    val exclusionState = if (exclusions) FolderRules.exclusionState(path, exclusionRules) else null
                    val mixed = FolderRules.directoryKey(path) in mixedBranches
                    val nextExcluded = exclusionState == FolderRules.ExclusionState.INCLUDED
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                        .testTag("folderPickerPath:$path").semantics {
                            if (exclusionState != null) stateDescription = exclusionStateText(exclusionState, mixed)
                        }.organizerClickable(role = Role.Button,
                            label = if (exclusions && onToggleExclusion != null)
                                if (nextExcluded) "Exclude folder" else "Include folder" else null) {
                            if (exclusions && onToggleExclusion != null) {
                                focusManager.clearFocus(force = true)
                                keyboard?.hide()
                                onToggleExclusion(path, nextExcluded)
                            } else choose(path)
                        }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        FolderTreeIndent(row.depth)
                        FolderTreeThumbnail(if (exclusions) summary?.cover else images.firstOrNull(),
                            if (exclusions) 40.dp else 48.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            val hasAlias = FolderRules.directoryKey(path) in aliases
                            val primaryLabel = if (!exclusions || row.depth > 0 && query.isBlank() || hasAlias)
                                folderDisplayName(path, aliases) else path
                            Text(primaryLabel, style = MaterialTheme.typography.bodyMedium)
                            if ((!exclusions || row.depth > 0 || hasAlias) && primaryLabel != path)
                                Text(path, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.Center) {
                                if (!exclusions && path in recent) Text("Recent", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary)
                                Text("${if (exclusions) summary?.count ?: 0 else images.size} accessible $mediaLabel" +
                                    if (exclusions) " in branch" else "",
                                    style = MaterialTheme.typography.labelSmall)
                                if (exclusionState != null) {
                                    FolderExclusionStateLabel(exclusionState,
                                        modifier = Modifier.testTag("folderExclusionState:$path"), mixed = mixed)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (visible.isEmpty()) item { Text("No matching folders", style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = {
                focusManager.clearFocus(force = true)
                keyboard?.hide()
                newFolder = ""
                showNewFolder = true
            }, modifier = Modifier.fillMaxWidth().testTag("folderPickerOpenNew")) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp)); Text("New folder")
            }
            }
        }
      }
    }
}
