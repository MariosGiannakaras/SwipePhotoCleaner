package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** Main-thread owned scan state. The ViewModel owns the actual job so
 * temporary composition removal and Activity STOP/START cannot restart it. */
internal data class ScanInput(val photos: Set<GalleryPhoto>, val originalAccess: Boolean,
    val photoAccess: MediaAccess, val videoAccess: MediaAccess,
    val dateScope: com.marios.swipephotocleaner.core.DateRepairScope? = null,
    val dateZone: java.time.ZoneId? = null)

internal class RetainedScan<R, P> {
    var input by mutableStateOf<ScanInput?>(null)
        private set
    var result by mutableStateOf<R?>(null)
        private set
    var progress by mutableStateOf<P?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var generation = 0L
    var cancelled by mutableStateOf(false)
        private set
    val attemptGeneration: Long get() = generation

    fun start(scope: CoroutineScope, key: ScanInput, initial: P,
        onPublished: (R) -> Unit = {},
        scan: suspend (suspend (P) -> Unit) -> R) {
        if (cancelled || (input == key && (job?.isActive == true || result != null || failed))) return
        reset()
        input = key
        progress = initial
        val token = generation
        job = scope.launch {
            try {
                val value = scan { next ->
                    withContext(Dispatchers.Main.immediate) {
                        if (generation == token) progress = next
                    }
                }
                if (generation == token) {
                    onPublished(value)
                    result = value
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == token) failed = true }
            catch (_: LinkageError) { if (generation == token) failed = true }
            catch (_: OutOfMemoryError) { if (generation == token) failed = true }
        }
    }

    fun reset() {
        generation++
        job?.cancel()
        job = null
        input = null
        result = null
        progress = null
        failed = false
        cancelled = false
    }

    /** Cancel exactly the running attempt; a stale UI event cannot stop a
     * replacement job, and reopening the same input cannot auto-restart it. */
    fun cancel(expectedInput: ScanInput, expectedGeneration: Long): Boolean {
        if (input != expectedInput || generation != expectedGeneration ||
            result != null || failed || cancelled || job?.isActive != true) return false
        generation++
        job?.cancel()
        job = null
        progress = null
        cancelled = true
        return true
    }

    fun invalidateInput(current: ScanInput) {
        if (cancelled) {
            // A passive catalog update must not restart an explicitly cancelled scan.
            input = current
        } else if (input != null && input != current) reset()
    }

    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) {
        if (!cancelled && input?.photos?.any(missing) == true) reset()
    }

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        val key = input ?: return
        if (key.photoAccess != photo || key.videoAccess != video || key.originalAccess != original) reset()
    }
}

/** Completed and running exact-input scans are retained together. */
internal class SimilaritySession(val scope: CoroutineScope? = null) {
    val combined = RetainedScan<ComparisonAnalysisResult, ComparisonProgress>()
    var combinedCacheMode = ScanCacheMode.REUSE
    var combinedRequest by mutableStateOf(ComparisonRequest.ALL)
    var showTools by mutableStateOf(false)
    var hasAttempted by mutableStateOf(false)
    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        val previous = combined.input
        combined.invalidateAccess(photo, video, original)
        if (previous != combined.input) { closeComparison(); closePreview() }
    }
    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) {
        val previous = combined.input
        combined.invalidateUnavailable(missing)
        if (previous != combined.input) { closeComparison(); closePreview() }
    }
    var scopeRevision by mutableLongStateOf(0L)
        private set
    var category: SimilarityKind? = null
    var duplicateByFile by mutableStateOf(true)
    var duplicateAnchor by mutableStateOf<DuplicateAlbum?>(null)
    // Only a verified result can prove that a selected folder disappeared.
    fun reconcileDuplicateAnchor(verifiedAlbums: List<DuplicateAlbum>?) {
        val anchor = duplicateAnchor ?: return
        if (verifiedAlbums != null && anchor !in verifiedAlbums) duplicateAnchor = null
    }
    fun duplicateAnchorFor(albums: List<DuplicateAlbum>): DuplicateAlbum? =
        duplicateAnchor?.takeIf { albums.size > 32 && it in albums }
    var index: Int = 0
    var offset: Int = 0
    var comparing by mutableStateOf<SimilarityGroup?>(null)
    val comparisonView = ComparisonViewState()
    var preview by mutableStateOf<Pair<SimilarityGroup, GalleryPhoto>?>(null)
    val previewSession = GalleryPreviewSession()
    fun closePreview() { preview = null; previewSession.clear() }
    fun closeComparison() { comparing = null; comparisonView.clear() }
    fun invalidateScope() {
        // A distinct explicit scope can contain exactly the same files. In
        // that case the composition's input key is equal, so invalidate the
        // effect generation too rather than leave an idle progress surface.
        scopeRevision++
        combinedCacheMode = ScanCacheMode.REUSE
        combinedRequest = ComparisonRequest.ALL
        showTools = false
        hasAttempted = false
        combined.reset(); index = 0; offset = 0
        closeComparison(); closePreview()
    }
    fun clear() { invalidateScope(); category = null; duplicateAnchor = null }
}

/** Lives with the root sorting route while Review temporarily replaces the deck. */
internal class SortSimilarityState {
    var activeGroup by mutableStateOf<SimilarityGroup?>(null)
    var comparison by mutableStateOf<Pair<GalleryPhoto, List<GalleryPhoto>>?>(null)
    val comparisonView = ComparisonViewState()
    fun closeComparison() { comparison = null; comparisonView.clear() }
}
/** One frozen group and comparison viewport per sorting mode, never a scan owner. */
internal class SortSimilarityRoute {
    private data class PairInputs(val left: String, val right: String,
        val showLeft: Boolean, val showRight: Boolean)
    private data class Entry(val scopeKey: String, val pairInputs: PairInputs?,
        val state: SortSimilarityState)
    private val entries = mutableMapOf<String, Entry>()

    private fun FolderPair.inputs() = PairInputs(leftPath, rightPath, showLeftSource, showRightSource)

    fun stateFor(baseMode: String, scopeKey: String, pair: FolderPair?): SortSimilarityState {
        require(baseMode == (pair?.let { "pair:${it.id}" } ?: "keep-trash"))
        val inputs = pair?.inputs()
        entries[baseMode]?.let {
            if (it.scopeKey == scopeKey && it.pairInputs == inputs) return it.state
        }
        retire(baseMode)
        return SortSimilarityState().also { entries[baseMode] = Entry(scopeKey, inputs, it) }
    }

    fun retire(baseMode: String) { entries.remove(baseMode)?.state?.let { it.closeComparison(); it.activeGroup = null } }

    // Only an authoritative Room list can remove a mode. Reorder/alias
    // changes are not changes to the photo eligibility of a pair.
    fun reconcilePairs(pairs: List<FolderPair>) {
        val current = pairs.associate { "pair:${it.id}" to it.inputs() }
        entries.keys.filter { it != "keep-trash" &&
            (it !in current || entries[it]?.pairInputs != current[it]) }.forEach(::retire)
    }

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        if (photo != MediaAccess.FULL) entries.values.forEach { it.state.closeComparison() }
        // Keep the frozen group: clearing it could silently widen the deck.
        // Sort revalidates the currently accessible exact members before acting.
    }
    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) {
        entries.values.forEach { entry ->
            val selected = entry.state.comparison
            if (selected != null && (missing(selected.first) || selected.second.any(missing)))
                entry.state.closeComparison()
        }
    }
    fun clear() { entries.keys.toList().forEach(::retire) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SimilaritySheet(
    combinedResult: ComparisonAnalysisResult,
    session: SimilaritySession,
    onOriginalAccess: () -> Unit,
    isCurrent: (GalleryPhoto) -> Boolean,
    actions: ComparisonActions? = null,
    onGroup: ((SimilarityGroup) -> Unit)? = null,
    sortEligibleByMode: Map<String, Set<GalleryPhoto>> = emptyMap(),
    burstUngroup: BurstUngroupActions? = null,
    scrollingScopeControls: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val interaction = session
    val photos = combinedResult.snapshot.photos
    val originalAccess = combinedResult.snapshot.originalAccess
    val photoAccess = combinedResult.snapshot.photoAccess
    val result = combinedResult.visualScan
    val categories = listOf(SimilarityKind.DUPLICATE_FOLDERS, SimilarityKind.VISUAL, SimilarityKind.SIMILAR, SimilarityKind.BURST)
    var showQuality by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(session.category?.takeIf { it in categories } ?: categories.first()) }
    fun chooseKind(next: SimilarityKind) {
        kind = next
        interaction.category = next
    }
    val shortWindow = scrollingScopeControls != null
    val bursts = combinedResult.burst.groups
    val groups = remember(kind, bursts, result) {
        if (kind == SimilarityKind.BURST) bursts else result?.groups.orEmpty().filter { it.kind == kind }
    }
    val groupIndices = remember(groups) { groups.mapIndexed { index, group -> group.id to index }.toMap() }
    // The short-window list inserts a keyed header, not a synthetic group.
    // Keep the session's anchor in logical group coordinates across rotation.
    val headerKey = "compare-short-window-header"
    val resultListState = rememberLazyListState(
        session.index + if (shortWindow && (session.index != 0 || session.offset != 0)) 1 else 0,
        session.offset)
    LaunchedEffect(kind, resultListState, session, groupIndices) {
        session.category = kind
        if (kind != SimilarityKind.DUPLICATE_FOLDERS) {
            snapshotFlow {
                val index = resultListState.firstVisibleItemIndex
                val key = resultListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
                key to resultListState.firstVisibleItemScrollOffset
            }.collect { (key, offset) ->
                if (key == headerKey) {
                    session.index = 0; session.offset = 0
                } else (key as? String)?.let(groupIndices::get)?.let { index ->
                    session.index = index; session.offset = offset
                }
            }
        }
    }
    var comparing by interaction::comparing
    val duplicateInput = combinedResult.snapshot.media
    val duplicateResult = combinedResult.exactScan
    val duplicateSets = remember(duplicateResult) { exactDuplicateSets(duplicateResult?.groups.orEmpty()) }
    val duplicateInventory = remember(duplicateSets) { duplicateInventory(duplicateSets) }
    val verifiedDuplicateMembers = remember(duplicateSets) {
        duplicateSets.flatMap { it.copies }.toHashSet()
    }
    val duplicateSourceAlbums = remember(duplicateSets) {
        duplicateSets.filter { it.albums.size > 1 }.flatMap { it.albums.keys }.distinct().sorted()
    }
    var duplicateByFile by interaction::duplicateByFile
    val duplicateFileListState = rememberLazyListState()
    // The ViewModel owner survives temporary removal of the sheet during
    // gallery refresh. An absent anchor cannot constrain a verified result.
    fun albumKey(album: DuplicateAlbum) = com.marios.swipephotocleaner.core.SortScope.folderKey(album.volume, album.path)
    val chooseDuplicateAlbum = duplicateSourceAlbums.size > 32
    val duplicateAnchor = interaction.duplicateAnchorFor(duplicateSourceAlbums)
    LaunchedEffect(duplicateResult, interaction) {
        interaction.reconcileDuplicateAnchor(duplicateSourceAlbums.takeIf { duplicateResult != null })
    }
    val duplicatePairs = remember(duplicateResult, duplicateAnchor, duplicateByFile) {
        if (duplicateByFile || (chooseDuplicateAlbum && duplicateAnchor == null)) emptyList()
        else duplicateFolderPairs(duplicateResult?.groups.orEmpty(), duplicateAnchor)
    }
    // Keep the pair-list scroll anchor while the full-screen preview or decision dialog is open.
    val duplicateListState = rememberLazyListState()
    val available = remember(photos) { photos.toHashSet() }
    val availableBursts = available
    val availableDuplicates = remember(duplicateInput) { duplicateInput.toHashSet() }
    fun availableFor(group: SimilarityGroup) = when (group.kind) {
        SimilarityKind.DUPLICATE_FOLDERS, SimilarityKind.EXACT -> availableDuplicates
        else -> available
    }
    var selectedDuplicatePair by remember(duplicateResult, originalAccess) { mutableStateOf<DuplicateFolderPair?>(null) }
    var selectedDuplicateSet by remember(duplicateResult, originalAccess) { mutableStateOf<ExactDuplicateSet?>(null) }
    var showPriority by remember(duplicateResult, originalAccess) { mutableStateOf(false) }
    var actionGroup by remember { mutableStateOf<SimilarityGroup?>(null) }
    var ungroupTarget by remember { mutableStateOf<SimilarityGroup?>(null) }
    var preview by interaction::preview
    // Keep the result/cached scan alive while comparing. Returning does not
    // trigger a second scan or mutate the active sorting group's cursor.
    fun verifiedGroup(group: SimilarityGroup): Boolean = when (group.kind) {
        SimilarityKind.BURST -> group in bursts
        SimilarityKind.DUPLICATE_FOLDERS -> duplicateResult != null &&
            group.photos.all { it in verifiedDuplicateMembers }
        SimilarityKind.EXACT -> group in combinedResult.exact.groups
        else -> group in result?.groups.orEmpty() && group.kind in categories
    }
    ungroupTarget?.let { group ->
        val full = burstUngroup?.reviewGroup?.invoke(group)
        if (burstUngroup != null && full != null && verifiedGroup(group) && burstUngroup.canReview(full) &&
            originalAccess && photoAccess == MediaAccess.FULL) {
            BurstUngroupDialog(full, burstUngroup, onClose = { ungroupTarget = null })
            return
        }
        LaunchedEffect(group) { ungroupTarget = null }
    }
    comparing?.let { group ->
        val anchor = group.photos.first()
        val available = availableFor(group)
        val references = remember(group, available) { group.photos.drop(1).filter { it in available } }
        if (verifiedGroup(group) && group.photos.all { it in available && isCurrent(it) } && references.isNotEmpty()) {
            Dialog(onDismissRequest = interaction::closeComparison,
                properties = DialogProperties(usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false)) {
                OrganizerFullscreenDialogBars()
                SimilarityComparison(anchor, references,
                    isCurrent, onClose = interaction::closeComparison, currentLabel = "A · first photo", actions = actions,
                    viewState = interaction.comparisonView)
            }
            return
        }
        LaunchedEffect(group) { interaction.closeComparison() }
    }
    preview?.let { (group, opened) ->
        val available = availableFor(group)
        if (verifiedGroup(group) && group.photos.all { it in available && isCurrent(it) } && opened in available) {
            GalleryPhotoPreview(remember(group, available) { group.photos.filter { it in available } }, opened,
                isCurrent, onClose = { interaction.closePreview() }, session = interaction.previewSession)
            return
        }
        LaunchedEffect(opened) { interaction.closePreview() }
    }
    if (actions != null) actionGroup?.let { group ->
        if (verifiedGroup(group) && group.photos.all { it in available && isCurrent(it) }) {
            ComparisonActionDialog(group.photos, actions, emptySet(), onClose = { actionGroup = null })
        } else LaunchedEffect(group) { actionGroup = null }
    }
    if (showPriority || selectedDuplicateSet != null) {
        val sets = if (showPriority) duplicateSets else listOfNotNull(selectedDuplicateSet)
        if (actions?.applyExactDuplicates != null && sets.isNotEmpty() &&
            sets.all { set -> set.copies.all { it in availableDuplicates && isCurrent(it) } }) {
            DuplicateKeepPlanDialog(sets, showPriority, actions, onClose = {
                showPriority = false; selectedDuplicateSet = null
            })
            return
        }
        LaunchedEffect(sets) { showPriority = false; selectedDuplicateSet = null }
    }
    selectedDuplicatePair?.let { pair ->
        if (actions?.applyDuplicateFolders != null && pair.photos.all { it in availableDuplicates && isCurrent(it) }) {
            DuplicateFolderDecisionDialog(pair, actions, onClose = { selectedDuplicatePair = null })
            return
        }
        LaunchedEffect(pair) { selectedDuplicatePair = null }
    }
    val current = result
    val evidence = when (kind) {
        SimilarityKind.DUPLICATE_FOLDERS -> combinedResult.exact
        SimilarityKind.VISUAL -> combinedResult.visual
        SimilarityKind.SIMILAR -> combinedResult.similar
        else -> combinedResult.burst
    }
    val resultsAvailable = evidence.completion !in listOf(ComparisonCompletion.FAILED,
        ComparisonCompletion.NOT_APPLICABLE, ComparisonCompletion.NOT_RUN)
    val duplicateAlbumListState = rememberLazyListState()
    // These are the existing controls and text, rendered once. At ordinary
    // heights they remain fixed; at short heights the same content is the
    // first item of the active bounded lazy list.
    val resultHeader: @Composable ColumnScope.() -> Unit = {
        scrollingScopeControls?.invoke()
        Text("${combinedResult.snapshot.photos.size} photos · ${combinedResult.snapshot.videos.size} videos",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            categories.forEach { category ->
                val evidence = when (category) {
                    SimilarityKind.DUPLICATE_FOLDERS -> combinedResult.exact
                    SimilarityKind.VISUAL -> combinedResult.visual
                    SimilarityKind.SIMILAR -> combinedResult.similar
                    else -> combinedResult.burst
                }
                val label = if (category == SimilarityKind.DUPLICATE_FOLDERS) "Exact duplicates" else category.label
                FilterChip(selected = kind == category, onClick = { chooseKind(category) },
                    modifier = Modifier.testTag("similarityCategory:${category.name}"),
                    label = { Text(comparisonCategoryLabel(label, evidence)) })
            }
        }
        val detail = when (evidence.completion) {
            ComparisonCompletion.COMPLETE -> null
            ComparisonCompletion.PARTIAL -> "Analysis incomplete · some files or comparisons could not be verified."
            ComparisonCompletion.FAILED -> "This stage failed. Other verified results remain available."
            ComparisonCompletion.NOT_APPLICABLE -> "Not enough applicable files in this scope."
            ComparisonCompletion.NOT_RUN -> "Not scanned. Choose this tool from Scan tools."
        }
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("comparisonStageStatus")) }
        if (kind in listOf(SimilarityKind.VISUAL, SimilarityKind.SIMILAR) &&
            evidence.completion in listOf(ComparisonCompletion.COMPLETE, ComparisonCompletion.PARTIAL)) {
            FilterChip(selected = showQuality, onClick = { showQuality = !showQuality },
                label = { Text("Quality hints") })
        }
        // A failed exact stage must not hide the permission action
        // that could make a subsequent explicit scan successful.
        if (kind == SimilarityKind.DUPLICATE_FOLDERS && !originalAccess) {
            Text("Original access may be required to check all copies. No location is collected.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onOriginalAccess,
                modifier = Modifier.testTag("duplicateOriginalAccess")) { Text("Allow original access") }
        }
        if (resultsAvailable) {
            if (kind == SimilarityKind.BURST) {
                Text("Recognized burst sequences in accessible, included sources · no image analysis.",
                    style = MaterialTheme.typography.bodySmall)
                if (burstUngroup?.physicalRepairBlocked == true)
                    Text("File changes paused. Finish the active operation or verify any unresolved repair from Home.",
                        modifier = Modifier.testTag("burstUngroupRecoveryBlocked"), style = MaterialTheme.typography.bodySmall)
                if (burstUngroup != null && !originalAccess && photoAccess == MediaAccess.FULL)
                    TextButton(onClick = onOriginalAccess) { Text("Allow original access for rename verification") }
            } else if (kind != SimilarityKind.DUPLICATE_FOLDERS) {
                Text("Related photos only. Compare before choosing.", style = MaterialTheme.typography.bodySmall)
                if (kind == SimilarityKind.SIMILAR && current?.similarSearchApproximate == true)
                    Text("Larger scopes use indexed candidate retrieval; some similar shots may be missed.",
                        style = MaterialTheme.typography.bodySmall)
                if (current?.cacheUnavailable == true)
                    Text("Scan cache unavailable; next scan may take longer.", style = MaterialTheme.typography.bodySmall)
            }
            if (kind == SimilarityKind.DUPLICATE_FOLDERS) {
                fun countLabel(n: Int) = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)
                val completed = duplicateResult
                val scopeCount = completed?.scopeCount
                val candidateCount = completed?.candidateCount
                Text(if (completed != null && scopeCount != null && candidateCount != null)
                    "${countLabel(scopeCount)} in scope · ${countLabel(candidateCount)} candidates" +
                        if (completed.reused > 0) " · ${countLabel(completed.reused)} reused" else ""
                    else "Exact original files in the current source and time filters.",
                    style = MaterialTheme.typography.bodySmall)
                if (duplicateResult != null) {
                        Text("${duplicateInventory.groups} groups · ${duplicateInventory.copies} copies · ${duplicateInventory.extraCopies} extra",
                            modifier = Modifier.testTag("duplicateInventory"), style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(selected = duplicateByFile, onClick = { duplicateByFile = true },
                                leadingIcon = if (duplicateByFile) { { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) } } else null,
                                modifier = Modifier.testTag("duplicateByFile"), label = { Text("By file") })
                            FilterChip(selected = !duplicateByFile, onClick = { duplicateByFile = false },
                                leadingIcon = if (!duplicateByFile) { { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) } } else null,
                                modifier = Modifier.testTag("duplicateByFolder"), label = { Text("By folder") })
                            if (actions?.applyExactDuplicates != null && duplicateSourceAlbums.isNotEmpty())
                                TextButton(onClick = { showPriority = true }, modifier = Modifier.testTag("duplicateFolderPriority")) {
                                    Text("Folder priority")
                                }
                        }
                        if (duplicateResult?.cacheUnavailable == true)
                            Text("Scan cache unavailable; next scan may take longer.", style = MaterialTheme.typography.bodySmall)
                        duplicateResult?.skipped?.takeIf { it > 0 }?.let {
                            Text("$it files could not be verified.", style = MaterialTheme.typography.bodySmall)
                        }
                        if (duplicateByFile) {
                            if (duplicateSets.isEmpty()) Text("No verified duplicates found.")
                        } else if (chooseDuplicateAlbum && duplicateAnchor == null) {
                            Text("Choose a folder to see all other folders with matching copies.")
                        } else {
                            if (chooseDuplicateAlbum) TextButton(onClick = { interaction.duplicateAnchor = null }) { Text("Choose another folder") }
                            if (duplicatePairs.isEmpty()) Text("No cross-folder duplicates found.")
                        }
                }
            } else if ((kind == SimilarityKind.BURST || current != null) && groups.isEmpty()) {
                Text(if (kind == SimilarityKind.BURST) "No recognized burst sequences found." else "No verified matches found in this category.")
            }
        }
    }
    fun LazyListScope.addShortHeader() {
        if (shortWindow) item(key = headerKey) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp),
                content = resultHeader)
        }
    }
    Column(Modifier.fillMaxSize().testTag("similarityResults").semantics { testTagsAsResourceId = true },
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!shortWindow) resultHeader()
        val showAlbumList = resultsAvailable && kind == SimilarityKind.DUPLICATE_FOLDERS &&
            duplicateResult != null && !duplicateByFile && chooseDuplicateAlbum && duplicateAnchor == null
        val showFileList = resultsAvailable && kind == SimilarityKind.DUPLICATE_FOLDERS &&
            duplicateResult != null && duplicateByFile && duplicateSets.isNotEmpty()
        val showPairList = resultsAvailable && kind == SimilarityKind.DUPLICATE_FOLDERS &&
            duplicateResult != null && !duplicateByFile && duplicatePairs.isNotEmpty()
        val showGroupList = resultsAvailable && kind != SimilarityKind.DUPLICATE_FOLDERS &&
            (kind == SimilarityKind.BURST || current != null) && groups.isNotEmpty()
        when {
            showAlbumList -> {
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("duplicateFolderAlbums"),
                    state = duplicateAlbumListState) {
                    addShortHeader()
                    items(duplicateSourceAlbums, key = { albumKey(it) }) { album ->
                        TextButton(onClick = { interaction.duplicateAnchor = album }, modifier = Modifier.fillMaxWidth()) {
                            Text("${album.path} · ${album.volume}")
                        }
                    }
                }
            }
            showFileList -> {
                val coverGroup = remember(duplicateSets) {
                    SimilarityGroup(SimilarityKind.DUPLICATE_FOLDERS, duplicateSets.map { it.cover })
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("duplicateFileList"),
                    state = duplicateFileListState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    addShortHeader()
                    items(duplicateSets, key = { it.cover.uri.toString() }) { set ->
                        DuplicateFileResult(set, onPreview = { photo ->
                            if (photo in availableDuplicates && isCurrent(photo)) preview = coverGroup to photo
                        }, canManage = actions?.applyExactDuplicates != null, onManage = { selectedDuplicateSet = set }, actions = actions)
                        // Exact sets have the same photo inspection and sorting entry
                        // as the former exact-photo tab. Videos remain in file/folder
                        // decisions; never feed them to a photo-only A/B renderer.
                        val exactGroup = combinedResult.exact.groups.singleOrNull {
                            it.kind == SimilarityKind.EXACT && it.photos.size == set.copies.size &&
                                it.photos.toSet() == set.copies.toSet()
                        }
                        if (exactGroup != null && exactGroup.photos.all { it.kind == MediaKind.PHOTO }) {
                            val eligibleCount = maxEligibleGroupMembers(exactGroup.photos, sortEligibleByMode.values)
                            if (onGroup != null) Text(
                                groupSortEligibilityLabel(eligibleCount),
                                modifier = Modifier.testTag("groupSortEligibility:${exactGroup.id}"),
                                style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    if (verifiedGroup(exactGroup) && exactGroup.photos.all(isCurrent)) comparing = exactGroup
                                }, modifier = Modifier.weight(1f).testTag("similarityCompare:${exactGroup.id}")) {
                                    Text("Compare A/B")
                                }
                                if (onGroup != null) FilledTonalButton(
                                    enabled = eligibleCount >= 2,
                                    onClick = {
                                        if (verifiedGroup(exactGroup) && exactGroup.photos.all(isCurrent)) onGroup(exactGroup)
                                    }, modifier = Modifier.weight(1f).testTag("similaritySort:${exactGroup.id}")) {
                                    Text("Sort group")
                                }
                            }
                        }
                    }
                }
            }
            showPairList -> {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)
                    .testTag("duplicateFolderPairs"), state = duplicateListState,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    addShortHeader()
                    items(duplicatePairs, key = { albumKey(it.first) + ":" + albumKey(it.second) }) { pair ->
                        val covers = pair.previewPhotos
                        val previewGroup = remember(pair) { SimilarityGroup(SimilarityKind.DUPLICATE_FOLDERS, covers) }
                        fun openCover(photo: GalleryPhoto) {
                            if (photo in availableDuplicates && isCurrent(photo)) preview = previewGroup to photo
                        }
                        Column(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${pair.exactSets.size} matching files · ${pair.photos.size} copies",
                                    style = MaterialTheme.typography.titleSmall)
                                DuplicatePairAlbums(pair)
                                if (actions != null) DuplicateLocalSummary(pair.photos, actions)
                                // Lazy, horizontally browsable, one representative per exact set.
                                LazyRow(Modifier.fillMaxWidth().testTag("duplicateCoverStrip"),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items(covers, key = { it.uri.toString() }) { photo ->
                                        Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp))
                                            .testTag("duplicatePreview:${photo.uri}")
                                            .semantics { contentDescription = "Preview ${photo.name}" }
                                            .clickable { openCover(photo) }) {
                                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    if (actions?.applyDuplicateFolders != null) FilledTonalButton(
                                        onClick = { selectedDuplicatePair = pair },
                                        modifier = Modifier.testTag("manageDuplicateFolders")
                                    ) { Text("Choose folders to keep") }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            showGroupList -> {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)
                    .testTag("similarityResultsList"), state = resultListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    addShortHeader()
                    items(groups, key = { it.id }) { group ->
                        // Keep scanned members available for inspection, while
                        // the Sort action follows the exact live deck membership.
                        val eligibleCount = remember(group, sortEligibleByMode) {
                            maxEligibleGroupMembers(group.photos, sortEligibleByMode.values)
                        }
                        Column(Modifier.fillMaxWidth().testTag("similarityGroup:${group.id}")) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("${group.photos.size} photos", style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.align(Alignment.CenterVertically))
                                    Text(Formatter.formatShortFileSize(context,
                                        group.photos.sumOf { it.size.coerceAtLeast(0) }) +
                                        if (group.photos.any { it.size <= 0 }) " + unknown sizes" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.align(Alignment.CenterVertically))
                                }
                                if (onGroup != null) Text(
                                    groupSortEligibilityLabel(eligibleCount),
                                    modifier = Modifier.testTag("groupSortEligibility:${group.id}"),
                                    style = MaterialTheme.typography.bodySmall)
                                if (group.kind == SimilarityKind.BURST) {
                                    val first = group.photos.first()
                                    Text("${first.path} · ${first.volume}", style = MaterialTheme.typography.bodySmall)
                                    Text("Burst frames may differ; inspect individual photos before discarding.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                if (group.kind != SimilarityKind.EXACT && group.exactCopies > 0)
                                    Text("${group.exactCopies} exact copies included", style = MaterialTheme.typography.labelSmall)
                                if (showQuality) group.suggested?.let { photo ->
                                    Text("Quality candidate: ${photo.name} · resolution, edge detail, exposure",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    group.photos.take(3).forEachIndexed { index, photo ->
                                        Box(Modifier.weight(1f).aspectRatio(.85f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .testTag("similarityPreview:${group.id}:${photo.uri}")
                                            .semantics { contentDescription = "Preview ${photo.name}" }
                                            .clickable {
                                                if (isCurrent(photo)) preview = group to photo
                                            }) {
                                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 256, ContentScale.Crop, photo)
                                            if (index == 2 && group.photos.size > 3) {
                                                Text("+${group.photos.size - 3}",
                                                    Modifier.align(Alignment.Center).clip(RoundedCornerShape(8.dp))
                                                        .background(Color.Black.copy(alpha = .75f)).padding(8.dp),
                                                    color = Color.White, style = MaterialTheme.typography.titleMedium)
                                            }
                                        }
                                    }
                                }
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { if (group.photos.all { it in availableFor(group) }) comparing = group },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("similarityCompare:${group.id}"),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text("Compare A/B")
                                    }
                                    if (actions != null) FilledTonalButton(
                                        enabled = group.kind != SimilarityKind.BURST || group.photos.all { it in photos },
                                        onClick = { actionGroup = group },
                                        modifier = Modifier.testTag("comparisonGroupActions:${group.id}")) { Text("Actions") }
                                }
                                val burstAvailable = group.kind == SimilarityKind.BURST && burstUngroup != null
                                if (burstAvailable || onGroup != null) FlowRow(Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (burstAvailable && burstUngroup != null) {
                                        val canReview = burstUngroup.reviewGroup(group)?.let(burstUngroup.canReview) == true
                                        val selectableCount = group.photos.count(burstUngroup.canSelect)
                                        val reason = when {
                                            !foreground -> "Return to Compare to continue."
                                            photoAccess != MediaAccess.FULL -> "Full photo access required."
                                            !originalAccess -> "Original access required."
                                            burstUngroup.physicalRepairBlocked -> "Photo changes are currently blocked."
                                            !canReview -> "Group or access changed; refresh or finish the active operation."
                                            selectableCount == 0 -> "No scanned frames eligible to rename. Check local decisions or rescan."
                                            else -> null
                                        }
                                        Column {
                                            FilledTonalButton(enabled = reason == null,
                                                onClick = { ungroupTarget = group },
                                                modifier = Modifier.testTag("burstUngroupOpen:${group.id}")) {
                                                Text("Ungroup frames")
                                            }
                                            reason?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                                            if (reason == null && selectableCount < group.photos.size)
                                                Text("$selectableCount of ${group.photos.size} scanned frames eligible",
                                                    style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    if (onGroup != null) FilledTonalButton(
                                        enabled = eligibleCount >= 2,
                                        onClick = {
                                            if (verifiedGroup(group) && group.photos.all(isCurrent)) onGroup(group)
                                        },
                                        modifier = Modifier.testTag("similaritySort:${group.id}")) {
                                        Text(if (group.kind == SimilarityKind.BURST) "Sort frames" else "Sort group")
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            shortWindow -> LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("similarityResultsList"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                addShortHeader()
            }
        }
        if (resultsAvailable) Spacer(Modifier.height(12.dp))
    }
}
