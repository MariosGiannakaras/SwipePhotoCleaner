package com.marios.swipephotocleaner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.marios.swipephotocleaner.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SwipePhotoCleanerRoot() }
    }
}

private enum class Access { FULL, LIMITED, DENIED }

@Composable
fun SwipePhotoCleanerRoot(vm: OrganizerViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var permissionRefresh by remember { mutableIntStateOf(0) }
    val permissions = remember {
        when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val access = remember(permissionRefresh) {
        when {
            Build.VERSION.SDK_INT < 34 ->
                if (granted(permissions.first())) Access.FULL else Access.DENIED
            granted(Manifest.permission.READ_MEDIA_IMAGES) -> Access.FULL
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.LIMITED
            else -> Access.DENIED
        }
    }
    val requestAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionRefresh++ }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRefresh++
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(access, permissionRefresh) {
        if (access != Access.DENIED) vm.refreshPhotos()
    }

    val pairs by vm.pairs.collectAsState()
    val pending by vm.pending.collectAsState()
    val photos by vm.photos.collectAsState()
    val exclusions by vm.exclusions.collectAsState()
    val kept by vm.kept.collectAsState()
    val message by vm.message.collectAsState()
    var route by rememberSaveable { mutableStateOf("home") }
    var pairId by rememberSaveable { mutableLongStateOf(-1L) }
    var reviewPath by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewTrash by rememberSaveable { mutableStateOf(false) }
    var previewUri by rememberSaveable { mutableStateOf<String?>(null) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var reviewScroll by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmation by remember { mutableStateOf<Set<String>?>(null) }

    val pair = pairs.firstOrNull { it.id == pairId }
    val knownPaths = photos.map { it.path }.distinct()
    fun openReview(path: String?, isTrash: Boolean) {
        reviewPath = path
        reviewTrash = isTrash
        selected = emptySet()
        selectionMode = false
        reviewScroll = 0
        route = "review"
    }
    fun back() {
        route = if (route == "preview") "review" else "home"
    }
    BackHandler(route != "home") { back() }

    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                if (access == Access.DENIED) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("Photo access is required to browse your accessible gallery.")
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { requestAccess.launch(permissions) }) {
                            Text("Grant photo access")
                        }
                    }
                } else {
                    when (route) {
                        "home" -> HomeScreen(
                            pairs, pending,
                            onCreate = { pairId = -1; route = "editor" },
                            onEdit = { pairId = it; route = "editor" },
                            onSort = { pairId = it ?: -1; route = "sort" },
                            onReview = ::openReview,
                            onSettings = { route = "settings" }
                        )
                        "editor" -> PairEditorScreen(
                            pair = pair,
                            knownPaths = knownPaths,
                            exclusions = exclusions.map { it.path },
                            onSave = { l, r, sl, sr ->
                                vm.savePair(pair?.id ?: 0, l, r, sl, sr) { route = "home" }
                            },
                            onBack = ::back
                        )
                        "settings" -> SettingsScreen(
                            exclusions = exclusions,
                            knownPaths = knownPaths,
                            accessDescription = if (access == Access.FULL)
                                "Full photo access" else "Limited photo access. Only selected photos are visible.",
                            onAdd = vm::addExclusion,
                            onRemove = vm::removeExclusion,
                            onManageAccess = { requestAccess.launch(permissions) },
                            onBack = ::back
                        )
                        "sort" -> SortDeckScreen(
                            pair = pair, photos = photos, pending = pending,
                            kept = kept, exclusions = exclusions.map { it.path },
                            viewModel = vm, onClose = ::back
                        )
                        "review" -> ReviewScreen(
                            path = reviewPath,
                            isTrash = reviewTrash,
                            pending = pending, photos = photos,
                            selectionMode = selectionMode, selected = selected,
                            initialScroll = reviewScroll,
                            onToggleMode = {
                                selectionMode = !selectionMode
                                if (!selectionMode) selected = emptySet()
                            },
                            onToggle = { uri ->
                                selectionMode = true
                                selected = if (uri in selected) selected - uri else selected + uri
                            },
                            onSelectAll = {
                                val queue = pending.filter {
                                    if (reviewTrash) it.target == "trash"
                                    else it.target == "folder" && it.destinationPath == reviewPath
                                }
                                selected = queue.map { it.photoUri }.toSet()
                            },
                            onPreview = { uri, scroll ->
                                previewUri = uri; reviewScroll = scroll; route = "preview"
                            },
                            onChangeDestination = { uris, path -> vm.changeDestinations(uris, path) },
                            onRemove = { uris -> vm.removeDecisions(uris); selected = emptySet() },
                            onExecute = { uris -> confirmation = uris },
                            onBack = ::back
                        )
                        "preview" -> Column(Modifier.fillMaxSize()) {
                            Header("Photo preview", onBack = ::back)
                            previewUri?.let {
                                ZoomablePreview(android.net.Uri.parse(it), Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (access == Access.LIMITED && route == "home") {
                    Text(
                        "Limited photo access — only selected photos are visible.",
                        Modifier.align(Alignment.BottomCenter).padding(12.dp),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (message != null) {
                    Card(Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(message.orEmpty(), Modifier.weight(1f))
                            TextButton(onClick = vm::clearMessage) { Text("Dismiss") }
                        }
                    }
                }
            }
        }
        if (confirmation != null) {
            val chosen = confirmation.orEmpty()
            AlertDialog(
                onDismissRequest = { confirmation = null },
                title = { Text(if (reviewTrash) "Move to system trash?" else "Move photos?") },
                text = {
                    Text(
                        chosen.size.toString() + " selected photos. " +
                            if (reviewTrash) "Android will request confirmation for trash."
                            else "Destination: " + (reviewPath ?: "Unknown")
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmation = null
                        vm.report("Media execution is not enabled until system consent and verification are implemented.")
                    }) { Text("Continue") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmation = null }) { Text("Cancel") }
                }
            )
        }
    }
}
