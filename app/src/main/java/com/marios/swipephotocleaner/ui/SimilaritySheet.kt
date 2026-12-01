package com.marios.swipephotocleaner.ui

import android.text.format.Formatter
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** In-memory exact-input result. Narrowing a complete-link partition can
 * expose a different valid group, so regroup from reusable fingerprints. */
internal class SimilaritySession {
    private var input: Set<GalleryPhoto> = emptySet()
    private var cached: SimilarityResult? = null
    var category: SimilarityKind? = null
    var index: Int = 0
    var offset: Int = 0
    var comparing by mutableStateOf<SimilarityGroup?>(null)
    val comparisonView = ComparisonViewState()
    val directComparisonView = ComparisonViewState()
    var preview by mutableStateOf<Pair<SimilarityGroup, GalleryPhoto>?>(null)
    val previewSession = GalleryPreviewSession()
    fun closePreview() { preview = null; previewSession.clear() }
    fun resultFor(photos: List<GalleryPhoto>): SimilarityResult? {
        val result = cached ?: return null
        val current = photos.toHashSet()
        return result.takeIf { current == input }
    }
    fun save(photos: List<GalleryPhoto>, result: SimilarityResult) {
        input = photos.toHashSet(); cached = result
    }
    fun closeComparison() { comparing = null; comparisonView.clear() }
    fun clear() { input = emptySet(); cached = null; category = null; index = 0; offset = 0; closeComparison(); closePreview() }
}

/** Lives with the root sorting route while Review temporarily replaces the deck. */
internal class SortSimilarityState {
    var activeGroup by mutableStateOf<SimilarityGroup?>(null)
    var showSimilarity by mutableStateOf(false)
    var scanPhotos by mutableStateOf(emptyList<GalleryPhoto>())
    val session = SimilaritySession()
    var comparison by mutableStateOf<Pair<GalleryPhoto, List<GalleryPhoto>>?>(null)
    val comparisonView = ComparisonViewState()
    fun closeComparison() { comparison = null; comparisonView.clear() }
}
internal class SortSimilarityRoute {
    private var key: String? = null
    private var state = SortSimilarityState()
    fun stateFor(scopeKey: String): SortSimilarityState {
        if (key != scopeKey) { key = scopeKey; state = SortSimilarityState() }
        return state
    }
    fun clear() { key = null; state = SortSimilarityState() }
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
    session: SimilaritySession? = null
) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    var attempt by remember { mutableIntStateOf(0) }
    var progress by remember(photos, attempt) { mutableStateOf(SimilarityProgress("Checking photos", 0, photos.size)) }
    var result by remember(photos, attempt) { mutableStateOf(session?.resultFor(photos)) }
    var failed by remember(photos, attempt) { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(true) }
    var kind by remember { mutableStateOf(session?.category ?: result?.groups?.firstOrNull()?.kind ?: SimilarityKind.EXACT) }
    val resultListState = rememberLazyListState(session?.index ?: 0, session?.offset ?: 0)
    LaunchedEffect(kind, resultListState, session) {
        session?.category = kind
        snapshotFlow { resultListState.firstVisibleItemIndex to resultListState.firstVisibleItemScrollOffset }
            .collect { (index, offset) -> session?.index = index; session?.offset = offset }
    }
    val localSession = remember { SimilaritySession() }
    val interaction = session ?: localSession
    var comparing by interaction::comparing
    val available = remember(photos) { photos.toHashSet() }
    var actionGroup by remember { mutableStateOf<SimilarityGroup?>(null) }
    var preview by interaction::preview
    // Backgrounding pauses analysis without dismissing the user's route.
    // On resume the root still renews and revalidates the MediaStore snapshot;
    // exact cached results/selection are reusable only for the same input.
    LaunchedEffect(photos, attempt, foreground) {
        if (!foreground || result != null || failed) return@LaunchedEffect
        try {
            val scanned = SimilarityScanner(context.applicationContext).scan(photos) {
                withContext(Dispatchers.Main.immediate) { progress = it }
            }
            result = scanned
            session?.save(photos, scanned)
            kind = SimilarityKind.entries.firstOrNull { k -> scanned.groups.any { it.kind == k } }
                ?: SimilarityKind.EXACT
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        catch (_: LinkageError) { failed = true }
        catch (_: OutOfMemoryError) { failed = true }
    }
    // Keep the result/cached scan alive while comparing. Returning does not
    // trigger a second scan or mutate the active sorting group's cursor.
    comparing?.let { group ->
        val anchor = group.photos.first()
        val references = remember(group, available) { group.photos.drop(1).filter { it in available } }
        if (anchor in available && isCurrent(anchor) && references.isNotEmpty()) {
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
        if (opened in available) {
            GalleryPhotoPreview(remember(group, available) { group.photos.filter { it in available } }, opened,
                isCurrent, onClose = { interaction.closePreview() }, session = interaction.previewSession)
            return
        }
        LaunchedEffect(opened) { interaction.closePreview() }
    }
    if (actions != null) actionGroup?.let { group ->
        if (group.photos.all { it in available }) {
            ComparisonActionDialog(group.photos, actions, emptySet(), onClose = { actionGroup = null })
            return
        }
        LaunchedEffect(group) { actionGroup = null }
    }
    // Reserve the status-bar region above the sheet. Its own window uses
    // contrast appropriate to the dimmed theme chrome behind it.
    ModalBottomSheet(onDismissRequest = onClose,
        modifier = Modifier.statusBarsPadding(),
        scrimColor = OrganizerPhotoSheetScrim,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = !LocalOrganizerDark.current,
            isAppearanceLightNavigationBars = !LocalOrganizerDark.current),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // A modal owns a separate accessibility tree; expose the result
        // identifiers here as well as on the underlying sorting route.
        Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
            .padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Find similar photos", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text(if (result == null && !failed) "Cancel" else "Done") }
            }
            val current = result
            if (failed) {
                Text("Unable to complete scan. Your photos and decisions are unchanged.")
                TextButton(onClick = { session?.clear(); attempt++ }) { Text("Retry scan") }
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
            } else {
                Text(if (wholeGallery) "Possible matches only. Compare to inspect; nothing is sorted."
                    else "Possible matches only. Compare before sorting.",
                    modifier = Modifier.organizerEntrance("similarity-result-summary"),
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { session?.clear(); attempt++ }) { Text("Rescan") }
                    FilterChip(selected = showQuality, onClick = { showQuality = !showQuality },
                        label = { Text("Quality hints") })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimilarityKind.entries.forEach { category ->
                        val count = current.groups.count { it.kind == category }
                        FilterChip(selected = kind == category, onClick = { kind = category },
                            modifier = Modifier.testTag("similarityCategory:${category.name}"),
                            label = { Text("${category.label} ($count)") })
                    }
                }
                if (current.skipped > 0) Text("${current.skipped} photos could not be fully checked.",
                    style = MaterialTheme.typography.bodySmall)
                if (current.aiUnavailable) Text("AI unavailable for some photos. Exact, visual and cached matches may still be available.",
                    style = MaterialTheme.typography.bodySmall)
                if (current.cacheUnavailable) Text("Scan cache unavailable; next scan may take longer.",
                    style = MaterialTheme.typography.bodySmall)
                val groups = current.groups.filter { it.kind == kind }
                if (groups.isEmpty()) Text("No matches found in this category.")
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)
                    .testTag("similarityResultsList"), state = resultListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groups, key = { it.id }) { group ->
                        // Keep scanned members available for inspection, while
                        // the Sort action follows the exact live deck membership.
                        val eligibleCount = remember(group, sortEligible) {
                            group.photos.count { it in sortEligible }
                        }
                        OutlinedCard(modifier = Modifier.fillMaxWidth()
                            .testTag("similarityGroup:${group.id}")) {
                            Column(Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${group.photos.size} photos", style = MaterialTheme.typography.titleMedium)
                                if (onGroup != null) Text(
                                    "$eligibleCount eligible to sort" + if (eligibleCount < 2) " · at least 2 required" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                Text(Formatter.formatShortFileSize(context,
                                    group.photos.sumOf { it.size.coerceAtLeast(0) }) +
                                    if (group.photos.any { it.size <= 0 }) " + unknown sizes" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                Text("Potential reclaimable size: " + Formatter.formatShortFileSize(context, group.potentialBytes) +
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
                                            .clip(RoundedCornerShape(10.dp)).clickable {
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
                                    Button(onClick = { if (group.photos.all { it in available }) comparing = group },
                                        modifier = Modifier.weight(1f).testTag("similarityCompare:${group.id}")) {
                                        Text("Compare A/B")
                                    }
                                    if (actions != null) FilledTonalButton(onClick = { actionGroup = group },
                                        modifier = Modifier.weight(1f)) { Text("Actions") }
                                    if (onGroup != null) FilledTonalButton(
                                        enabled = eligibleCount >= 2,
                                        onClick = { onGroup(group) },
                                        modifier = Modifier.weight(1f).testTag("similaritySort:${group.id}")) {
                                        Text("Sort group")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
