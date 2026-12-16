package com.marios.swipephotocleaner.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.calendarRange
import com.marios.swipephotocleaner.core.dateFilterLabel
import com.marios.swipephotocleaner.data.GalleryPhoto
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

/** The independent entries share the result surface, not an unrestricted
 * gallery picker. Only related groups or verified exact sets are displayed. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun GalleryCompareScreen(
    photos: List<GalleryPhoto>,
    galleryReady: Boolean,
    galleryFailed: Boolean,
    galleryRevision: Int,
    isCurrent: (GalleryPhoto) -> Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    aliases: Map<String, String> = emptyMap(),
    actions: ComparisonActions? = null,
    session: SimilaritySession? = null,
    duplicates: Boolean = false,
    accessNotice: String? = null,
    onRequestOperationNotifications: () -> Unit = {}
) {
    var range by rememberSaveable { mutableStateOf(SortRange.ALL) }
    var periodStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var periodEnd by rememberSaveable { mutableStateOf<Long?>(null) }
    var showCustomPeriod by rememberSaveable { mutableStateOf(false) }
    var savedFolders by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val folders = remember(savedFolders) { savedFolders.toSet() }
    var noAlbumsSelected by rememberSaveable { mutableStateOf(false) }
    var allExcept by rememberSaveable { mutableStateOf(false) }
    var showDates by remember { mutableStateOf(false) }
    var showAlbums by remember { mutableStateOf(false) }
    var compareStarted by rememberSaveable { mutableStateOf(false) }
    val dateScope = remember(range, periodStart, periodEnd) {
        SortScope(range = range, periodStart = periodStart, periodEnd = periodEnd)
    }
    // Independent scans deliberately ignore persisted Swipe exclusions.
    val eligible = photos
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    var now by remember(range, galleryRevision) { mutableStateOf(Instant.now()) }
    var zone by remember(galleryRevision) { mutableStateOf(ZoneId.systemDefault()) }
    LaunchedEffect(range, galleryRevision, foreground) {
        if (foreground && range != SortRange.ALL) {
            while (true) {
                now = Instant.now()
                zone = ZoneId.systemDefault()
                delay(60_000)
            }
        }
    }
    val datedEligible = remember(eligible, dateScope, now, zone) {
        if (dateScope.range == SortRange.ALL) eligible else eligible.filter {
            dateScope.matchesTime(it.captureMs, it.modifiedMs, now, zone, it.addedMs)
        }
    }
    val albums = remember(eligible, datedEligible) { sourceAlbums(eligible, datedEligible) }
    val albumScope = remember(folders, noAlbumsSelected, allExcept) { SortScope(folders = folders, noAlbumsSelected = noAlbumsSelected, allExcept = allExcept) }
    val scoped = remember(datedEligible, albumScope) {
        datedEligible.filter { albumScope.containsFolder(it.volume, it.path) }
    }
    // When filters remove the entire result surface, the
    // sheet cannot reconcile its retained identities itself. Do it here,
    // but never clear a valid comparison during a temporary gallery refresh.
    LaunchedEffect(galleryReady, scoped, session) {
        if (galleryReady && scoped.size < 2) {
            session?.invalidateScope()
            if (duplicates) session?.reconcileDuplicateAnchor(emptyList())
        }
    }
    BackHandler { onClose() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }.testTag(if (duplicates) "galleryDuplicates" else "galleryCompare")) {
        Header(if (duplicates) "Duplicates" else "Compare", onBack = onClose)
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box {
                    CompactScopeButton(dateScope.dateFilterLabel(zone), onClick = { showDates = true },
                        modifier = Modifier.testTag("galleryCompareDates"), icon = Icons.Default.DateRange)
                    DropdownMenu(showDates, onDismissRequest = { showDates = false }) {
                        SortRange.entries.filter { it != SortRange.SINCE_LAST }.forEach { item ->
                            if (startsDateMenuSection(item)) HorizontalDivider()
                            CompactMenuItem(text = { Text(item.label) },
                                leadingIcon = { CompactMenuIcon(dateRangeMenuIcon(item)) },
                                trailingIcon = { CompactMenuCheck(item == range) }, onClick = {
                                showDates = false
                                if (item == SortRange.CUSTOM) showCustomPeriod = true
                                else {
                                    if (range != item || periodStart != null || periodEnd != null)
                                        session?.invalidateScope()
                                    range = item; periodStart = null; periodEnd = null
                                    compareStarted = true; onRequestOperationNotifications()
                                }
                            })
                        }
                    }
                }
                CompactScopeButton(if (noAlbumsSelected) "No albums selected" else if (allExcept) "All except ${folders.size}" else if (folders.isEmpty()) "All albums"
                    else if (folders.size == 1) "1 album" else "${folders.size} albums",
                    onClick = { showAlbums = true }, modifier = Modifier.testTag("galleryCompareAlbums"),
                    icon = Icons.Default.Folder)
            }
            accessNotice?.let { Text(it, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (!galleryReady) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (galleryFailed) TextButton(onClick = onRetry) { Text("Retry gallery") }
                    else CircularProgressIndicator()
                }
            } else if (scoped.size < 2) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (duplicates) "No matching files in this scope." else "Not enough photos to compare.",
                            style = MaterialTheme.typography.bodyMedium)
                        if (duplicates) CompactScanAction("Rescan", Icons.Default.Refresh, onClick = {
                            session?.duplicates?.reset()
                            onRetry()
                        }, modifier = Modifier.testTag("duplicateRescan"))
                    }
                }
            } else if (!duplicates && !compareStarted) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (scoped.size == 1) "1 available photo" else "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(scoped.size)} available photos", style = MaterialTheme.typography.bodyMedium)
                        Text("Choose albums or dates before scanning.", style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { compareStarted = true; onRequestOperationNotifications() },
                            modifier = Modifier.testTag("galleryCompareStart")) { Text("Find matches") }
                    }
                }
            } else {
                // Applying a filter invalidates the exact input and cancels the previous scan.
                SimilaritySheet(scoped, onClose = onClose, isCurrent = isCurrent,
                    wholeGallery = range == SortRange.ALL && folders.isEmpty() && !noAlbumsSelected,
                    actions = actions, session = session, burstPhotos = emptyList(),
                    duplicatePhotos = if (duplicates) scoped else emptyList(),
                    standalone = if (duplicates) SimilarityKind.DUPLICATE_FOLDERS else SimilarityKind.VISUAL,
                    onRefreshGallery = onRetry)
            }
        }
    }
    if (showCustomPeriod) {
        CalendarRangeDialog(initial = dateScope.calendarRange(zone), zone = zone,
            onDismiss = { showCustomPeriod = false },
            onApply = { chosen ->
                val (start, end) = chosen.bounds(zone)
                if (range != SortRange.CUSTOM || periodStart != start || periodEnd != end)
                    session?.invalidateScope()
                periodStart = start; periodEnd = end; range = SortRange.CUSTOM
                compareStarted = true
                showCustomPeriod = false
                onRequestOperationNotifications()
            })
    }
    if (showAlbums) SourceAlbumSheet(albums, folders, datedEligible.size, galleryReady,
        allLabel = if (duplicates) "All media" else "All photos",
        galleryFailed = galleryFailed, onRetryGallery = onRetry,
        noAlbumsSelected = noAlbumsSelected,
        allExcept = allExcept,
        onApply = { keys, none, _, except ->
            if (keys.toSet() != folders || none != noAlbumsSelected || except != allExcept) session?.invalidateScope()
            savedFolders = ArrayList(keys); noAlbumsSelected = none; allExcept = except
            compareStarted = true; showAlbums = false; onRequestOperationNotifications()
        },
        onDismiss = { showAlbums = false }, aliases = aliases,
        countSuffix = if (duplicates) "available items" else "available photos")
}
