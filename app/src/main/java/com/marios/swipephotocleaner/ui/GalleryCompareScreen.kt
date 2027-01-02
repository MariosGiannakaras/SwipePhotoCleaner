package com.marios.swipephotocleaner.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Close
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
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.calendarRange
import com.marios.swipephotocleaner.core.dateFilterLabel
import com.marios.swipephotocleaner.data.*
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SimilarityKind
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

/** One explicitly initiated comparison attempt for the selected accessible media. */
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
    session: SimilaritySession,
    photoAccess: MediaAccess,
    videoAccess: MediaAccess,
    originalAccess: Boolean,
    accessNotice: String? = null,
    onRequestOperationNotifications: () -> Unit = {},
    onOriginalAccess: () -> Unit = {},
    repairBusy: Boolean = false,
    physicalRepairBlocked: Boolean = false,
    canRename: (GalleryPhoto) -> Boolean = { false },
    previewBurst: (suspend (List<GalleryPhoto>) -> RepairBurstBatchReview?)? = null,
    applyBurst: ((RepairBurstBatchReview, ComparisonAnalysisResult, Long) -> Unit)? = null,
    onSortGroup: ((SimilarityGroup) -> Unit)? = null,
    sortEligibleByMode: Map<String, Set<GalleryPhoto>> = emptyMap()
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
    // A pending rescan is a live UI request, not persisted authorization.
    // Permission change or screen removal cancels the queued restart.
    var refreshAfter by remember(photoAccess, videoAccess, originalAccess) { mutableStateOf<Int?>(null) }
    var refreshMode by remember(photoAccess, videoAccess, originalAccess) { mutableStateOf(ScanCacheMode.REUSE) }
    var refreshRequest by remember(photoAccess, videoAccess, originalAccess) { mutableStateOf(ComparisonRequest.ALL) }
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
    val app = LocalContext.current.applicationContext
    val fallbackScope = rememberCoroutineScope()
    val jobScope = session.scope ?: fallbackScope
    val scan = session.combined
    val key = remember(scoped, photoAccess, videoAccess, originalAccess) {
        ScanInput(scoped.toHashSet(), originalAccess, photoAccess, videoAccess)
    }
    val current = scan.result.takeIf { scan.input == key }
    // Recognize full accessible sequences before narrowing to the scan scope.
    // The full group can be inspected but only exact scanned frames may be selected.
    val fullBursts = remember(photos) { burstGroups(photos) }
    val scopedBurstMembers = remember(current) { current?.burst?.groups.orEmpty().flatMap { it.photos }.toHashSet() }
    fun fullBurst(group: SimilarityGroup): SimilarityGroup? = fullBursts.singleOrNull { full ->
        group.photos.size > 1 && full.photos.containsAll(group.photos) &&
            group.photos.all { it in scopedBurstMembers }
    }
    val burstActions = if (current != null && previewBurst != null && applyBurst != null) {
        BurstUngroupActions(
            physicalRepairBlocked = physicalRepairBlocked,
            reviewGroup = ::fullBurst,
            canReview = { full ->
                !repairBusy && !physicalRepairBlocked && galleryReady &&
                    photoAccess == MediaAccess.FULL && originalAccess &&
                    scan.result === current && scan.input == key &&
                    full in fullBursts && full.photos.all(isCurrent) &&
                    current.burst.groups.any { full.photos.containsAll(it.photos) }
            },
            canSelect = { photo -> !repairBusy && photo in scopedBurstMembers && isCurrent(photo) && canRename(photo) },
            preview = { selected -> if (selected.all { it in scopedBurstMembers && canRename(it) && isCurrent(it) })
                previewBurst(selected) else null },
            apply = { review ->
                if (!repairBusy && !physicalRepairBlocked && scan.result === current && scan.input == key &&
                    review.photos.isNotEmpty() && review.photos.all { it in scopedBurstMembers && canRename(it) && isCurrent(it) })
                    applyBurst(review, current, session.scopeRevision)
            }
        )
    } else null
    fun resetScope() {
        refreshAfter = null
        session.invalidateScope()
    }
    val photoCount = scoped.count { it.kind == MediaKind.PHOTO }
    fun applicable(request: ComparisonRequest) = request.applicable(scoped.size, photoCount)
    fun start(mode: ScanCacheMode, request: ComparisonRequest = session.combinedRequest) {
        if (!galleryReady || !foreground || repairBusy || !applicable(request) ||
            (scan.input == key && !scan.cancelled && !scan.failed)) return
        val frozen = try { ComparisonSnapshot(scoped, photoAccess, videoAccess, originalAccess) }
            catch (_: IllegalArgumentException) { return }
        session.combinedCacheMode = mode
        session.combinedRequest = request
        session.showTools = false
        request.category()?.let { session.category = it }
        session.index = 0; session.offset = 0
        session.hasAttempted = true
        scan.reset()
        session.closeComparison(); session.closePreview()
        onRequestOperationNotifications()
        scan.start(jobScope, key, ComparisonProgress(if (request == ComparisonRequest.BURST) ComparisonStage.BURST else ComparisonStage.EXACT,
            "Preparing ${if (request == ComparisonRequest.ALL) "comparison" else request.label.lowercase()}", 0, 0),
            onPublished = { session.combinedCacheMode = ScanCacheMode.REUSE }) { update ->
            val generation = scan.attemptGeneration
            notifiedOperation(app, "Comparing media", { result: ComparisonAnalysisResult ->
                val stages = listOf(result.exact, result.visual, result.similar, result.burst)
                "${stages.sumOf { it.groups.size }} groups · ${stages.count { it.completion == ComparisonCompletion.PARTIAL || it.completion == ComparisonCompletion.FAILED }} incomplete stages"
            }, onCancel = { scan.cancel(key, generation) }) { notice ->
                analyzeComparison(app, frozen, mode, request) { progress ->
                    update(progress)
                    notice.progress(progress.detail, progress.done, progress.total)
                }
            }
        }
    }
    fun rescan(mode: ScanCacheMode, request: ComparisonRequest = session.combinedRequest) {
        if (!foreground || repairBusy || refreshAfter != null || galleryFailed ||
            (galleryReady && !applicable(request))) return
        refreshMode = mode
        refreshRequest = request
        session.combinedRequest = request
        session.showTools = false
        refreshAfter = galleryRevision
        scan.reset()
        session.closeComparison(); session.closePreview()
        onRetry()
    }
    // Passive catalog updates retire stale results; never auto-start a new analysis.
    // A rescan alone waits for the newly published catalog revision.
    LaunchedEffect(galleryReady, galleryRevision, key, foreground, repairBusy, refreshAfter) {
        if (!galleryReady) return@LaunchedEffect
        if (scan.input != null && scan.input != key) {
            // A passive catalog revision retires completed/running evidence,
            // but preserves explicit cancellation until a new user request.
            // Explicit date/album changes still reset the scope above.
            scan.invalidateInput(key); session.closeComparison(); session.closePreview()
        }
        val waiting = refreshAfter
        if (waiting != null && galleryRevision != waiting && foreground && !repairBusy) {
            refreshAfter = null
            start(refreshMode, refreshRequest)
        }
    }
    // The catalog observer temporarily withdraws all gallery rows while a
    // fresh authoritative revision is read. Do not dispose an open read-only
    // rescan menu merely because results/idle/loading content is replaced.
    // Scope/access changes, active analysis, repair and explicit refresh
    // still retire the menu. Choosing a mode always requests fresh data.
    val offerRescan = session.hasAttempted && foreground && !repairBusy &&
        refreshAfter == null && !galleryFailed && !scan.cancelled && !scan.failed &&
        (scan.input == null || scan.result != null) && (!galleryReady || applicable(session.combinedRequest))
    fun closeOrResults() {
        if (session.showTools && current != null) session.showTools = false else onClose()
    }
    fun requestScan(request: ComparisonRequest) {
        if (scan.input != null || session.hasAttempted) rescan(ScanCacheMode.REUSE, request)
        else start(ScanCacheMode.REUSE, request)
    }
    BackHandler { closeOrResults() }
    val scopeControls: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box {
                CompactScopeButton(dateScope.dateFilterLabel(zone), onClick = { showDates = true }, enabled = !repairBusy,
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
                                if (range != item || periodStart != null || periodEnd != null) {
                                    resetScope()
                                    range = item; periodStart = null; periodEnd = null
                                }
                            }
                        })
                    }
                }
            }
            CompactScopeButton(if (noAlbumsSelected) "No albums selected" else if (allExcept) "All except ${folders.size}" else if (folders.isEmpty()) "All albums"
                else if (folders.size == 1) "1 album" else "${folders.size} albums",
                onClick = { showAlbums = true }, enabled = !repairBusy, modifier = Modifier.testTag("galleryCompareAlbums"),
                icon = Icons.Default.Folder)
            if (offerRescan) androidx.compose.runtime.key(
                session.scopeRevision, photoAccess, videoAccess, originalAccess
            ) {
                ScanOptionsMenu("comparisonRescan", onSelect = { mode -> rescan(mode) })
            }
            if (current != null && !session.showTools)
                TextButton(onClick = { session.showTools = true }, modifier = Modifier.testTag("comparisonTools")) {
                    Text("Scan tools")
                }
        }
        accessNotice?.let { Text(it, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }.testTag("galleryCompare")) {
        Header("Compare", onBack = ::closeOrResults)
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            // Base the adaptation on real remaining height after system insets
            // and the Back header, not device identity or orientation.
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val shortWindow = maxHeight < 320.dp || (fontScale >= 1.5f && maxHeight < 440.dp)
            val scrollResults = shortWindow && galleryReady && !repairBusy && refreshAfter == null &&
                !(scan.input == key && (scan.cancelled || scan.failed)) &&
                current != null && !session.showTools
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!scrollResults) scopeControls()
                if (repairBusy) {
                    Text("Photo repair in progress. Wait for the verified result.", style = MaterialTheme.typography.bodyMedium)
                } else if (refreshAfter != null) {
                    Text(if (galleryFailed) "Gallery refresh failed. No new scan started." else "Refreshing gallery before analysis…",
                        modifier = Modifier.testTag("comparisonRefreshWaiting"))
                    if (galleryFailed) TextButton(onClick = { refreshAfter = galleryRevision; onRetry() }) { Text("Retry gallery") }
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    CompactScanAction("Cancel scan", Icons.Default.Close, onClick = { refreshAfter = null },
                        modifier = Modifier.testTag("comparisonCancelRefresh"))
                } else if (!galleryReady) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        if (galleryFailed) TextButton(onClick = onRetry) { Text("Retry gallery") }
                        else CircularProgressIndicator()
                    }
                } else if (scan.input == key && scan.cancelled) {
                    Text("Scan cancelled. No files or decisions changed.", modifier = Modifier.testTag("similarityScanCancelled"))
                    val canRestart = applicable(session.combinedRequest)
                    if (!canRestart) Text("Not enough applicable files to restart this tool.",
                        style = MaterialTheme.typography.bodySmall)
                    CompactScanAction("Start again", Icons.Default.Refresh,
                        onClick = { start(session.combinedCacheMode, session.combinedRequest) },
                        enabled = foreground && canRestart, modifier = Modifier.testTag("similarityStartAgain"))
                    TextButton(onClick = { scan.reset(); session.showTools = true },
                        modifier = Modifier.testTag("comparisonCancelledTools")) { Text("Scan tools") }
                } else if (scan.input == key && scan.failed) {
                    Text("Unable to complete analysis. No files changed.")
                    CompactScanAction("Retry scan", Icons.Default.Refresh, onClick = { rescan(ScanCacheMode.REUSE) })
                    TextButton(onClick = { scan.reset(); session.showTools = true }) { Text("Scan tools") }
                } else if (scan.input == key && current == null) {
                    val progress = scan.progress
                    Text(if (session.combinedRequest == ComparisonRequest.ALL) "All comparison tools" else session.combinedRequest.label,
                        style = MaterialTheme.typography.titleSmall)
                    Text(progress?.let { if (it.total > 0) "${it.detail} · ${it.done} / ${it.total}" else it.detail } ?: "Preparing comparison",
                        modifier = Modifier.testTag("similarityProgress"))
                    CompareActivityProgress(progress, foreground)
                    Text("Stage progress · counts update as work completes.", style = MaterialTheme.typography.labelSmall)
                    val generation = scan.attemptGeneration
                    CompactScanAction("Cancel scan", Icons.Default.Close,
                        onClick = { scan.cancel(key, generation) }, modifier = Modifier.testTag("similarityCancelScan"))
                    Text("Only the chosen accessible files are checked. No files are changed.", style = MaterialTheme.typography.bodySmall)
                } else if (current != null && !session.showTools) {
                    Box(Modifier.weight(1f)) {
                        SimilaritySheet(current, session, onOriginalAccess, isCurrent,
                            actions = actions, burstUngroup = burstActions, onGroup = onSortGroup,
                            sortEligibleByMode = sortEligibleByMode,
                            scrollingScopeControls = if (scrollResults) scopeControls else null)
                    }
                } else {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                        .testTag("comparisonToolsList"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text("$photoCount photos · ${scoped.size - photoCount} videos",
                                style = MaterialTheme.typography.bodyMedium)
                            Button(enabled = foreground && applicable(ComparisonRequest.ALL),
                                onClick = { requestScan(ComparisonRequest.ALL) },
                                modifier = Modifier.testTag("galleryCompareStart")) { Text("Run all") }
                        }
                        if (!applicable(ComparisonRequest.ALL)) Text("Not enough files to compare.",
                            style = MaterialTheme.typography.bodySmall)
                        else if (offerRescan && current == null) Text("Rescan to update matches.",
                            style = MaterialTheme.typography.bodySmall)
                        val tools = listOf(
                            ComparisonRequest.EXACT to "Identical original photos and videos",
                            ComparisonRequest.VISUAL to "Near-identical photos",
                            ComparisonRequest.SIMILAR to "Related photos and scenes",
                            ComparisonRequest.BURST to "Recognized burst sequences"
                        )
                        tools.forEach { (request, detail) ->
                            val evidence = current?.evidenceFor(request)
                            val groups = evidence?.groups?.size ?: 0
                            val countLabel = if (groups == 1) "1 group" else "$groups groups"
                            val status = when (evidence?.completion) {
                                ComparisonCompletion.COMPLETE -> countLabel
                                ComparisonCompletion.PARTIAL -> "$countLabel · incomplete"
                                ComparisonCompletion.FAILED -> "Failed"
                                ComparisonCompletion.NOT_APPLICABLE -> "Not applicable"
                                ComparisonCompletion.NOT_RUN, null -> "Not scanned"
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                    Text(request.label, style = MaterialTheme.typography.titleSmall)
                                    Text(detail, style = MaterialTheme.typography.bodySmall)
                                    Text(status, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("comparisonToolStatus:${request.name}"))
                                }
                                if (evidence != null && evidence.completion != ComparisonCompletion.NOT_RUN)
                                    TextButton(onClick = {
                                        session.category = request.category()
                                        session.index = 0; session.offset = 0
                                        session.showTools = false
                                    }, modifier = Modifier.testTag("comparisonView:${request.name}")) { Text("View") }
                                TextButton(enabled = foreground && applicable(request),
                                    modifier = Modifier.testTag("comparisonScan:${request.name}"),
                                    onClick = { requestScan(request) }) { Text("Scan") }
                            }
                        }
                        Text("Only the chosen accessible files are checked. No files are changed.",
                            style = MaterialTheme.typography.bodySmall)
                        if (!originalAccess && photoAccess != MediaAccess.DENIED) {
                            Text("Original access may be required to check all copies. No location is collected.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onOriginalAccess, modifier = Modifier.testTag("duplicateOriginalAccess")) {
                                Text("Allow original access")
                            }
                        }
                    }
                }
            }
        }
    }
    if (showCustomPeriod) {
        CalendarRangeDialog(initial = dateScope.calendarRange(zone), zone = zone,
            onDismiss = { showCustomPeriod = false },
            onApply = { chosen ->
                val (start, end) = chosen.bounds(zone)
                if (range != SortRange.CUSTOM || periodStart != start || periodEnd != end) {
                    resetScope()
                    periodStart = start; periodEnd = end; range = SortRange.CUSTOM
                }
                showCustomPeriod = false
            })
    }
    if (showAlbums) SourceAlbumSheet(albums, folders, datedEligible.size, galleryReady,
        allLabel = "All media",
        galleryFailed = galleryFailed, onRetryGallery = onRetry,
        noAlbumsSelected = noAlbumsSelected,
        allExcept = allExcept,
        onApply = { keys, none, _, except ->
            if (keys.toSet() != folders || none != noAlbumsSelected || except != allExcept) {
                resetScope()
                savedFolders = ArrayList(keys); noAlbumsSelected = none; allExcept = except
            }
            showAlbums = false
        },
        onDismiss = { showAlbums = false }, aliases = aliases,
        countSuffix = "available items")
}

/** A moving highlight is activity feedback, never additional completed work.
 * The semantic progress and filled length remain tied to reported stage counts. */
@Composable
private fun CompareActivityProgress(progress: ComparisonProgress?, foreground: Boolean) {
    val total = progress?.total ?: 0
    val fraction = if (total > 0) (progress!!.done.toFloat() / total).coerceIn(0f, 1f) else 0f
    if (total <= 0) {
        if (foreground) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
        return
    }
    val accent = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.30f)
    val motion = if (foreground && fraction > 0f) {
        val transition = rememberInfiniteTransition(label = "compare activity")
        transition.animateFloat(initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
            label = "compare activity sweep")
    } else null
    LinearProgressIndicator(progress = { fraction },
        modifier = Modifier.fillMaxWidth().drawWithContent {
            drawContent()
            val phase = motion?.value ?: return@drawWithContent
            val completed = size.width * fraction
            val sweep = (24.dp.toPx()).coerceAtMost(completed)
            if (sweep > 0f) {
                val x = phase * (completed + sweep) - sweep
                clipRect(right = completed) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, accent, Color.Transparent),
                        startX = x, endX = x + sweep),
                        topLeft = Offset(x, 0f), size = Size(sweep, size.height))
                }
            }
        })
}

private fun ComparisonRequest.category(): SimilarityKind? = when (this) {
    ComparisonRequest.EXACT -> SimilarityKind.DUPLICATE_FOLDERS
    ComparisonRequest.VISUAL -> SimilarityKind.VISUAL
    ComparisonRequest.SIMILAR -> SimilarityKind.SIMILAR
    ComparisonRequest.BURST -> SimilarityKind.BURST
    ComparisonRequest.ALL -> null
}

private fun ComparisonAnalysisResult.evidenceFor(request: ComparisonRequest): ComparisonStageEvidence? =
    when (request) {
        ComparisonRequest.EXACT -> exact
        ComparisonRequest.VISUAL -> visual
        ComparisonRequest.SIMILAR -> similar
        ComparisonRequest.BURST -> burst
        ComparisonRequest.ALL -> null
    }
