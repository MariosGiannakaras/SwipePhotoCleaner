package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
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
    val matches = RetainedScan<SimilarityResult, SimilarityProgress>()
    val duplicates = RetainedScan<DuplicateFolderScan, DuplicateScanProgress>()
    val combined = RetainedScan<ComparisonAnalysisResult, ComparisonProgress>()
    var combinedCacheMode = ScanCacheMode.REUSE
    var matchCacheMode = ScanCacheMode.REUSE
    var duplicateCacheMode = ScanCacheMode.REUSE
    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        matches.invalidateAccess(photo, video, original)
        duplicates.invalidateAccess(photo, video, original)
        combined.invalidateAccess(photo, video, original)
    }
    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) {
        matches.invalidateUnavailable(missing)
        duplicates.invalidateUnavailable(missing)
        combined.invalidateUnavailable(missing)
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
        matchCacheMode = ScanCacheMode.REUSE; duplicateCacheMode = ScanCacheMode.REUSE
        combinedCacheMode = ScanCacheMode.REUSE
        matches.reset(); duplicates.reset(); combined.reset(); index = 0; offset = 0
        closeComparison(); closePreview()
    }
    fun clear() { invalidateScope(); category = null; duplicateAnchor = null }
}

/** Lives with the root sorting route while Review temporarily replaces the deck. */
internal class SortSimilarityState(scope: CoroutineScope? = null) {
    var activeGroup by mutableStateOf<SimilarityGroup?>(null)
    var showSimilarity by mutableStateOf(false)
    var scanPhotos by mutableStateOf(emptyList<GalleryPhoto>())
    val session = SimilaritySession(scope)
    var comparison by mutableStateOf<Pair<GalleryPhoto, List<GalleryPhoto>>?>(null)
    val comparisonView = ComparisonViewState()
    fun closeComparison() { comparison = null; comparisonView.clear() }
}
/** One current source scope per configured sorting mode. Visiting another pair
 * must not cancel an independent scan. Explicit changes to the same mode,
 * removed/edited pairs and actual access or input invalidation still retire it. */
internal class SortSimilarityRoute(private val scope: CoroutineScope? = null) {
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
        return SortSimilarityState(scope).also { entries[baseMode] = Entry(scopeKey, inputs, it) }
    }

    fun retire(baseMode: String) { entries.remove(baseMode)?.state?.session?.clear() }

    // Only an authoritative Room list can remove a mode. Reorder/alias
    // changes are not changes to the photo eligibility of a pair.
    fun reconcilePairs(pairs: List<FolderPair>) {
        val current = pairs.associate { "pair:${it.id}" to it.inputs() }
        entries.keys.filter { it != "keep-trash" &&
            (it !in current || entries[it]?.pairInputs != current[it]) }.forEach(::retire)
    }

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) =
        entries.values.forEach { it.state.session.invalidateAccess(photo, video, original) }
    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) =
        entries.values.forEach { it.state.session.invalidateUnavailable(missing) }
    fun clear() { entries.keys.toList().forEach(::retire) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SimilaritySheet(
    photos: List<GalleryPhoto>,
    onGroup: ((SimilarityGroup) -> Unit)? = null,
    sortEligible: Set<GalleryPhoto> = emptySet(),
    onClose: () -> Unit,
    isCurrent: (GalleryPhoto) -> Boolean,
    wholeGallery: Boolean = false,
    actions: ComparisonActions? = null,
    session: SimilaritySession? = null,
    burstPhotos: List<GalleryPhoto> = photos,
    duplicatePhotos: List<GalleryPhoto> = photos,
    standalone: SimilarityKind? = null,
    onRefreshGallery: () -> Unit, burstUngroup: BurstUngroupActions? = null,
    operationLabel: String? = null,
    combinedResult: ComparisonAnalysisResult? = null,
    onCombinedRescan: (ScanCacheMode) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    fun originalGranted() = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    var originalAccess by remember { mutableStateOf(originalGranted()) }
    LaunchedEffect(lifecycleState) { originalAccess = originalGranted() }
    val requestOriginal = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        originalAccess = granted && originalGranted()
    }
    val localScope = rememberCoroutineScope()
    val localSession = remember { SimilaritySession(localScope) }
    val interaction = session ?: localSession
    val jobScope = interaction.scope ?: localScope
    fun operationTitle(action: String): String =
        operationLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { "$action · ${it.take(72)}" } ?: action
    val photoAccess = mediaReadAccess(context, com.marios.swipephotocleaner.core.MediaKind.PHOTO)
    val videoAccess = mediaReadAccess(context, com.marios.swipephotocleaner.core.MediaKind.VIDEO)
    val matchKey = remember(photos, originalAccess, photoAccess, videoAccess) {
        ScanInput(photos.toHashSet(), originalAccess, photoAccess, videoAccess)
    }
    var attempt by remember { mutableIntStateOf(0) }
    val matchScan = interaction.matches
    val unified = combinedResult != null
    val result = if (unified) combinedResult?.visualScan else matchScan.result.takeIf { matchScan.input == matchKey }
    val failed = matchScan.input == matchKey && matchScan.failed
    val matchCancelled = matchScan.input == matchKey && matchScan.cancelled
    val matchGeneration = matchScan.attemptGeneration
    val progress = matchScan.progress.takeIf { matchScan.input == matchKey }
        ?: SimilarityProgress("Checking photos", 0, photos.size)
    val compareOnly = standalone == SimilarityKind.VISUAL
    val duplicateOnly = standalone == SimilarityKind.DUPLICATE_FOLDERS
    val categories = if (unified) listOf(SimilarityKind.DUPLICATE_FOLDERS, SimilarityKind.VISUAL, SimilarityKind.SIMILAR, SimilarityKind.BURST)
        else if (compareOnly) listOf(SimilarityKind.VISUAL, SimilarityKind.SIMILAR)
        else if (duplicateOnly) listOf(SimilarityKind.DUPLICATE_FOLDERS) else SimilarityKind.entries
    var showQuality by remember(standalone) { mutableStateOf(standalone == null) }
    var kind by remember(standalone) { mutableStateOf(
        session?.category?.takeIf { it in categories }
            ?: standalone ?: result?.groups?.firstOrNull()?.kind ?: SimilarityKind.EXACT) }
    // Persist an explicit category in its owner at the same time as the
    // click. A transient gallery refresh or a late match publication must
    // not restore the previous category before the next effect runs.
    fun chooseKind(next: SimilarityKind) {
        kind = next
        interaction.category = next
    }
    val resultListState = rememberLazyListState(session?.index ?: 0, session?.offset ?: 0)
    LaunchedEffect(kind, resultListState, session) {
        session?.category = kind
        snapshotFlow { resultListState.firstVisibleItemIndex to resultListState.firstVisibleItemScrollOffset }
            .collect { (index, offset) -> session?.index = index; session?.offset = offset }
    }
    var comparing by interaction::comparing
    val bursts = if (unified) combinedResult?.burst?.groups.orEmpty() else remember(burstPhotos) { burstGroups(burstPhotos) }
    val duplicateInput = remember(duplicatePhotos, actions?.exclusions) {
        duplicatePhotos.filter { actions == null ||
            !com.marios.swipephotocleaner.core.FolderRules.isExcluded(it.path, actions.exclusions) }
    }
    var duplicateAttempt by remember { mutableIntStateOf(0) }
    val duplicateKey = remember(duplicateInput, originalAccess, photoAccess, videoAccess) {
        ScanInput(duplicateInput.toHashSet(), originalAccess, photoAccess, videoAccess)
    }
    val duplicateScan = interaction.duplicates
    // A changed verified input also invalidates the currently hidden category.
    // STOP/START with identical input must keep both retained jobs/results.
    LaunchedEffect(matchKey, duplicateKey, interaction) {
        if (!unified) {
            matchScan.invalidateInput(matchKey)
            duplicateScan.invalidateInput(duplicateKey)
        }
    }
    val duplicateResult = if (unified) combinedResult?.exactScan else duplicateScan.result.takeIf { duplicateScan.input == duplicateKey }
    val duplicateProgress = duplicateScan.progress.takeIf { duplicateScan.input == duplicateKey }
        ?: DuplicateScanProgress(DuplicateScanStage.HASHING, 0, 0)
    val duplicateFailed = duplicateScan.input == duplicateKey && duplicateScan.failed
    val duplicateCancelled = duplicateScan.input == duplicateKey && duplicateScan.cancelled
    val duplicateGeneration = duplicateScan.attemptGeneration
    fun rescanDuplicates(mode: ScanCacheMode = interaction.duplicateCacheMode) {
        interaction.duplicateCacheMode = mode
        onRefreshGallery()
        duplicateScan.reset()
        duplicateAttempt++
    }
    fun rescanMatches(mode: ScanCacheMode = interaction.matchCacheMode) {
        interaction.matchCacheMode = mode
        onRefreshGallery()
        // A new visual scan is not a request to cancel/reset the independent
        // byte-exact duplicate scan or its verified result.
        matchScan.reset()
        interaction.closeComparison()
        interaction.closePreview()
        attempt++
    }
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
    val availableBursts = remember(burstPhotos) { burstPhotos.toHashSet() }
    val availableDuplicates = remember(duplicateInput) { duplicateInput.toHashSet() }
    fun availableFor(group: SimilarityGroup) = when (group.kind) {
        SimilarityKind.BURST -> availableBursts
        SimilarityKind.DUPLICATE_FOLDERS -> availableDuplicates
        SimilarityKind.EXACT -> if (unified) availableDuplicates else available
        else -> available
    }
    LaunchedEffect(duplicateKey, duplicateAttempt, interaction.scopeRevision, foreground, kind == SimilarityKind.DUPLICATE_FOLDERS) {
        if (unified || !foreground || kind != SimilarityKind.DUPLICATE_FOLDERS) return@LaunchedEffect
        val app = context.applicationContext
        val frozen = duplicateInput.toList()
        val mode = interaction.duplicateCacheMode
        duplicateScan.start(jobScope, duplicateKey, DuplicateScanProgress(DuplicateScanStage.HASHING, 0, 0),
            onPublished = { interaction.duplicateCacheMode = ScanCacheMode.REUSE }) { update ->
            val exactAttempt = duplicateScan.attemptGeneration
            notifiedOperation(app, operationTitle("Checking duplicates"), { result: DuplicateFolderScan ->
                "${exactDuplicateSets(result.groups).size} verified groups · ${result.skipped} files not verified"
            }, onCancel = { duplicateScan.cancel(duplicateKey, exactAttempt) }) { notice ->
                scanDuplicateFolders(app, frozen, mode) { progress ->
                    update(progress)
                    notice.progress(when (progress.stage) {
                        DuplicateScanStage.WAITING -> "Waiting for duplicate analysis"
                        DuplicateScanStage.VERIFYING -> "Verifying matching files"
                        DuplicateScanStage.HASHING -> "Checking candidate files"
                    }, progress.done, progress.total)
                }
            }
        }
    }
    var selectedDuplicatePair by remember(duplicateResult, originalAccess) { mutableStateOf<DuplicateFolderPair?>(null) }
    var selectedDuplicateSet by remember(duplicateResult, originalAccess) { mutableStateOf<ExactDuplicateSet?>(null) }
    var showPriority by remember(duplicateResult, originalAccess) { mutableStateOf(false) }
    var actionGroup by remember { mutableStateOf<SimilarityGroup?>(null) }
    var ungroupTarget by remember { mutableStateOf<SimilarityGroup?>(null) }
    var preview by interaction::preview
    // Start only from a foreground, verified gallery; the retained job can
    // finish while the Activity is stopped or its gallery is being refreshed.
    val matching = kind != SimilarityKind.BURST && kind != SimilarityKind.DUPLICATE_FOLDERS
    LaunchedEffect(matchKey, attempt, interaction.scopeRevision, foreground, matching) {
        if (unified || !foreground || !matching) return@LaunchedEffect
        val app = context.applicationContext
        val frozen = photos.toList()
        val mode = interaction.matchCacheMode
        matchScan.start(jobScope, matchKey, SimilarityProgress("Checking photos", 0, frozen.size),
            onPublished = { interaction.matchCacheMode = ScanCacheMode.REUSE }) { update ->
            val exactAttempt = matchScan.attemptGeneration
            notifiedOperation(app, operationTitle("Comparing photos"), { result: SimilarityResult ->
                val groupSummary = if (compareOnly)
                    "${result.groups.count { it.kind in listOf(SimilarityKind.VISUAL, SimilarityKind.SIMILAR) }} related groups"
                    else "${result.groups.size} match groups"
                "$groupSummary · ${result.skipped} photos not fully checked" +
                    if (result.aiUnavailable) " · AI incomplete" else ""
            }, onCancel = { matchScan.cancel(matchKey, exactAttempt) }) { notice ->
                SimilarityScanner(app).scan(frozen, mode) { progress ->
                    update(progress)
                    notice.progress(progress.stage, progress.done, progress.total)
                }
            }
        }
    }
    LaunchedEffect(result) {
        if (unified) return@LaunchedEffect
        val scanned = result ?: return@LaunchedEffect
        // Read the current selected category, not the matching Boolean
        // captured before this effect was scheduled.
        if (kind != SimilarityKind.BURST && kind != SimilarityKind.DUPLICATE_FOLDERS &&
            (session?.category == null || scanned.groups.none { it.kind == kind }))
            chooseKind(categories.firstOrNull { k -> scanned.groups.any { it.kind == k } } ?: categories.first())
    }
    // Keep the result/cached scan alive while comparing. Returning does not
    // trigger a second scan or mutate the active sorting group's cursor.
    fun verifiedGroup(group: SimilarityGroup): Boolean = when (group.kind) {
        SimilarityKind.BURST -> group in bursts
        SimilarityKind.DUPLICATE_FOLDERS -> duplicateResult != null &&
            group.photos.all { it in verifiedDuplicateMembers }
        SimilarityKind.EXACT -> if (unified) group in combinedResult?.exact?.groups.orEmpty()
            else group in result?.groups.orEmpty() && group.kind in categories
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
            return
        }
        LaunchedEffect(group) { actionGroup = null }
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
    // Reserve the status-bar region above the sheet. Its own window uses
    // contrast appropriate to the dimmed theme chrome behind it.
    val resultsContent: @Composable () -> Unit = {
        val surfaceModifier = if (standalone != null) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding()
        Column(surfaceModifier.testTag("similarityResults").semantics { testTagsAsResourceId = true },
            verticalArrangement = Arrangement.spacedBy(if (standalone != null) 4.dp else 8.dp)) {
            if (standalone == null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Find similar photos", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                CompactScanAction("Close", Icons.Default.Close, onClose,
                    modifier = Modifier.testTag("similarityClose"))
            }
            val current = result
            if (combinedResult != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${combinedResult.snapshot.photos.size} photos · ${combinedResult.snapshot.videos.size} videos",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    ScanOptionsMenu("comparisonRescan", onSelect = onCombinedRescan)
                }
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
                            label = { Text("$label (${evidence.groups.size})") })
                    }
                }
                val evidence = when (kind) {
                    SimilarityKind.DUPLICATE_FOLDERS -> combinedResult.exact
                    SimilarityKind.VISUAL -> combinedResult.visual
                    SimilarityKind.SIMILAR -> combinedResult.similar
                    else -> combinedResult.burst
                }
                val detail = when (evidence.completion) {
                    ComparisonCompletion.COMPLETE -> null
                    ComparisonCompletion.PARTIAL -> "Analysis incomplete · some files or comparisons could not be verified."
                    ComparisonCompletion.FAILED -> "This stage failed. Other verified results remain available."
                    ComparisonCompletion.NOT_APPLICABLE -> "Not enough applicable files in this scope."
                }
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("comparisonStageStatus")) }
                if (kind in listOf(SimilarityKind.VISUAL, SimilarityKind.SIMILAR)) {
                    FilterChip(selected = showQuality, onClick = { showQuality = !showQuality },
                        label = { Text("Quality hints") })
                }
                if (evidence.completion in listOf(ComparisonCompletion.FAILED, ComparisonCompletion.NOT_APPLICABLE))
                    return@Column
            }
            if (standalone == null && (current == null || failed || !matching)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = matching, onClick = { chooseKind(SimilarityKind.EXACT) },
                        label = { Text("Find matches") })
                    FilterChip(selected = kind == SimilarityKind.BURST, onClick = { chooseKind(SimilarityKind.BURST) },
                        modifier = Modifier.testTag("similarityCategory:BURST"), label = { Text("Burst shots (${bursts.size})") })
                    FilterChip(selected = kind == SimilarityKind.DUPLICATE_FOLDERS,
                        onClick = { chooseKind(SimilarityKind.DUPLICATE_FOLDERS) }, modifier = Modifier.testTag("similarityCategory:DUPLICATE_FOLDERS"),
                        label = { Text(SimilarityKind.DUPLICATE_FOLDERS.label + if (duplicateResult != null) " (${duplicateSets.size})" else "") })
                }
            }
            if (kind == SimilarityKind.BURST) {
                Text("Recognized burst sequences in accessible, included sources · no image analysis.",
                    style = MaterialTheme.typography.bodySmall)
                if (burstUngroup?.physicalRepairBlocked == true)
                    Text("File changes paused. Verify the previous photo repair from Home.",
                        modifier = Modifier.testTag("burstUngroupRecoveryBlocked"), style = MaterialTheme.typography.bodySmall)
                if (burstUngroup != null && !originalAccess && photoAccess == MediaAccess.FULL)
                    TextButton(onClick = { requestOriginal.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
                        Text("Allow original access for rename verification")
                    }
            } else if (kind == SimilarityKind.DUPLICATE_FOLDERS) {
                // Independent byte scan, deliberately no image model.
            } else if (unified) {
                // Common stage status and scan controls are rendered above.
            } else if (matchCancelled) {
                Text("Scan cancelled. No photos or decisions changed.",
                    modifier = Modifier.testTag("similarityScanCancelled"))
                CompactScanAction("Start again", Icons.Default.Refresh, onClick = {
                    matchScan.reset(); attempt++
                }, modifier = Modifier.testTag("similarityStartAgain"))
            } else if (failed) {
                Text("Unable to complete scan. Your photos and decisions are unchanged.")
                CompactScanAction("Retry scan", Icons.Default.Refresh, onClick = { rescanMatches() })
            } else if (current == null) {
                Text("${progress.stage} · ${progress.done} / ${progress.total}",
                    Modifier.organizerEntrance(progress.stage))
                if (progress.total > 0) key(progress.stage) {
                    val fraction by animateFloatAsState(
                        (progress.done.toFloat() / progress.total).coerceIn(0f, 1f),
                        tween(150, easing = OrganizerMotion.exit), label = "similarity stage progress")
                    LinearProgressIndicator(progress = { fraction },
                        modifier = Modifier.fillMaxWidth().testTag("similarityProgress"))
                }
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (wholeGallery) "Checking all accessible photos. No photos are changed."
                    else "Checking only the current source and time filters. No photos are changed.",
                    style = MaterialTheme.typography.bodySmall)
                CompactScanAction("Cancel scan", Icons.Default.Close,
                    onClick = { matchScan.cancel(matchKey, matchGeneration) },
                    enabled = matchScan.input == matchKey,
                    modifier = Modifier.testTag("similarityCancelScan"))
            } else {
                Text(if (compareOnly) "Related photos only. Compare before choosing."
                    else if (wholeGallery) "Possible matches only. Compare to inspect; nothing is sorted."
                    else "Possible matches only. Compare before sorting.",
                    modifier = Modifier.organizerEntrance("similarity-result-summary"),
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    ScanOptionsMenu("similarityRescan", onSelect = { rescanMatches(it) })
                    FilterChip(selected = showQuality, onClick = { showQuality = !showQuality },
                        label = { Text("Quality hints") })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categories.forEach { category ->
                        val count = when (category) {
                            SimilarityKind.BURST -> bursts.size
                            SimilarityKind.DUPLICATE_FOLDERS -> duplicateSets.size
                            else -> current.groups.count { it.kind == category }
                        }
                        FilterChip(selected = kind == category, onClick = { chooseKind(category) },
                            leadingIcon = if (kind == category) { { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) } } else null,
                            modifier = Modifier.testTag("similarityCategory:${category.name}"),
                            label = { Text(category.label +
                                if (category == SimilarityKind.DUPLICATE_FOLDERS && duplicateResult == null) "" else " ($count)") })
                    }
                }
                if (current.skipped > 0) Text("${current.skipped} photos could not be fully checked.",
                    style = MaterialTheme.typography.bodySmall)
                if (current.aiUnavailable) Text("AI unavailable for some photos. Exact, visual and cached matches may still be available.",
                    style = MaterialTheme.typography.bodySmall)
                if (current.cacheUnavailable) Text("Scan cache unavailable; next scan may take longer.",
                    style = MaterialTheme.typography.bodySmall)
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
                if (!originalAccess) {
                    Text("Original access may be required to check all copies. No location is collected.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { requestOriginal.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) },
                        modifier = Modifier.testTag("duplicateOriginalAccess")) { Text("Allow original access") }
                }
                when {
                    duplicateCancelled -> {
                        Text("Duplicate scan cancelled. No files changed.",
                            modifier = Modifier.testTag("duplicateScanCancelled"))
                        CompactScanAction("Start again", Icons.Default.Refresh, onClick = {
                            duplicateScan.reset(); duplicateAttempt++
                        }, modifier = Modifier.testTag("duplicateStartAgain"))
                    }
                    duplicateFailed -> {
                        Text("Unable to complete duplicate scan. No files changed.")
                        CompactScanAction("Retry duplicates", Icons.Default.Refresh, onClick = { rescanDuplicates() })
                    }
                    duplicateResult == null -> {
                        val (stage, checked, total) = duplicateProgress
                        Text(when {
                            stage == DuplicateScanStage.WAITING -> "Waiting for duplicate analysis…"
                            stage == DuplicateScanStage.VERIFYING && total > 0 -> "Verifying matching files · ${countLabel(checked)}/${countLabel(total)}"
                            stage == DuplicateScanStage.VERIFYING -> "Finishing duplicate check…"
                            total <= 0 -> "Finding matching sizes in ${countLabel(duplicateInput.size)} files…"
                            else -> "Checking candidates · ${countLabel(checked)}/${countLabel(total)}"
                        }, modifier = Modifier.testTag("duplicateScanProgress"))
                        if (stage == DuplicateScanStage.HASHING && total > 0) Text(
                            "${countLabel(total)} of ${countLabel(duplicateInput.size)} files share a size. Not confirmed duplicates.",
                            style = MaterialTheme.typography.bodySmall)
                        if (total > 0) {
                            LinearProgressIndicator(progress = { (checked.toFloat() / total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth())
                        } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        CompactScanAction("Cancel scan", Icons.Default.Close,
                            onClick = { duplicateScan.cancel(duplicateKey, duplicateGeneration) },
                            enabled = duplicateScan.input == duplicateKey,
                            modifier = Modifier.testTag("duplicateCancelScan"))
                    }
                    else -> {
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
                            if (!unified) ScanOptionsMenu("duplicateRescan", onSelect = { rescanDuplicates(it) })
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
                            LazyColumn(Modifier.fillMaxWidth().then(if (standalone != null) Modifier.weight(1f) else Modifier.heightIn(max = 400.dp))) {
                                items(duplicateSourceAlbums) { album ->
                                    TextButton(onClick = { interaction.duplicateAnchor = album }, modifier = Modifier.fillMaxWidth()) {
                                        Text("${album.path} · ${album.volume}")
                                    }
                                }
                            }
                        } else {
                            if (chooseDuplicateAlbum) TextButton(onClick = { interaction.duplicateAnchor = null }) { Text("Choose another folder") }
                            if (duplicatePairs.isEmpty()) Text("No cross-folder duplicates found.")
                        }
                    }
                }
                if (duplicateResult != null && duplicateByFile && duplicateSets.isNotEmpty()) {
                    val coverGroup = remember(duplicateSets) {
                        SimilarityGroup(SimilarityKind.DUPLICATE_FOLDERS, duplicateSets.map { it.cover })
                    }
                    LazyColumn(Modifier.fillMaxWidth().then(if (standalone != null) Modifier.weight(1f) else Modifier.heightIn(max = 400.dp)).testTag("duplicateFileList"),
                        state = duplicateFileListState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(duplicateSets, key = { it.cover.uri.toString() }) { set ->
                            DuplicateFileResult(set, onPreview = { photo ->
                                if (photo in availableDuplicates && isCurrent(photo)) preview = coverGroup to photo
                            }, canManage = actions?.applyExactDuplicates != null, onManage = { selectedDuplicateSet = set }, actions = actions)
                            // Exact sets have the same photo inspection and sorting entry
                            // as the former exact-photo tab. Videos remain in file/folder
                            // decisions; never feed them to a photo-only A/B renderer.
                            val exactGroup = combinedResult?.exact?.groups?.singleOrNull {
                                it.kind == SimilarityKind.EXACT && it.photos.size == set.copies.size &&
                                    it.photos.toSet() == set.copies.toSet()
                            }
                            if (exactGroup != null && exactGroup.photos.all { it.kind == MediaKind.PHOTO }) {
                                val eligibleCount = exactGroup.photos.count { it in sortEligible }
                                if (onGroup != null) Text(
                                    "$eligibleCount eligible to sort" + if (eligibleCount < 2) " · at least 2 required" else "",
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
                if (duplicateResult != null && !duplicateByFile && duplicatePairs.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().then(if (standalone != null) Modifier.weight(1f) else Modifier.heightIn(max = 400.dp))
                    .testTag("duplicateFolderPairs"), state = duplicateListState,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            } else if (kind == SimilarityKind.BURST || current != null) {
                val groups = if (kind == SimilarityKind.BURST) bursts else current?.groups.orEmpty().filter { it.kind == kind }
                if (groups.isEmpty()) Text(if (kind == SimilarityKind.BURST) "No recognized burst sequences found." else if (unified) "No verified matches found in this category." else "No matches found in this category.")
                else LazyColumn(Modifier.fillMaxWidth().then(if (standalone != null) Modifier.weight(1f) else Modifier.heightIn(max = 400.dp))
                    .testTag("similarityResultsList"), state = resultListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groups, key = { it.id }) { group ->
                        // Keep scanned members available for inspection, while
                        // the Sort action follows the exact live deck membership.
                        val eligibleCount = remember(group, sortEligible) {
                            group.photos.count { it in sortEligible }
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
                                    "$eligibleCount eligible to sort" + if (eligibleCount < 2) " · at least 2 required" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                if (group.kind == SimilarityKind.BURST) {
                                    val first = group.photos.first()
                                    Text("${first.path} · ${first.volume}", style = MaterialTheme.typography.bodySmall)
                                    Text("Burst frames may differ; inspect individual photos before discarding.",
                                        style = MaterialTheme.typography.bodySmall)
                                } else if (!compareOnly && !unified) Text("Potential reclaimable size: " + Formatter.formatShortFileSize(context, group.potentialBytes) +
                                    if (group.unknownSizes) " + unknown sizes" else "",
                                    style = MaterialTheme.typography.bodySmall)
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
                                        modifier = Modifier.weight(1f).testTag("similarityCompare:${group.id}")) {
                                        Text("Compare A/B")
                                    }
                                    if (actions != null) FilledTonalButton(
                                        enabled = group.kind != SimilarityKind.BURST || group.photos.all { it in photos },
                                        onClick = { actionGroup = group },
                                        modifier = Modifier.weight(1f)) { Text("Actions") }
                                    if (group.kind == SimilarityKind.BURST && burstUngroup != null)
                                        FilledTonalButton(enabled = foreground && originalAccess &&
                                            photoAccess == MediaAccess.FULL &&
                                            burstUngroup.reviewGroup(group)?.let(burstUngroup.canReview) == true &&
                                            group.photos.any(burstUngroup.canSelect),
                                            onClick = { ungroupTarget = group },
                                            modifier = Modifier.testTag("burstUngroupOpen:${group.id}")) {
                                            Text("Ungroup frames")
                                        }
                                    if (onGroup != null) FilledTonalButton(
                                        enabled = eligibleCount >= 2,
                                        onClick = { onGroup(group) },
                                        modifier = Modifier.weight(1f).testTag("similaritySort:${group.id}"),
                                        contentPadding = if (group.kind == SimilarityKind.BURST)
                                            PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                        else ButtonDefaults.ContentPadding) {
                                        Text(if (group.kind == SimilarityKind.BURST) "Sort frames" else "Sort group")
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    if (standalone != null) resultsContent()
    else ModalBottomSheet(onDismissRequest = onClose,
        modifier = Modifier.statusBarsPadding(),
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { resultsContent() }
}
