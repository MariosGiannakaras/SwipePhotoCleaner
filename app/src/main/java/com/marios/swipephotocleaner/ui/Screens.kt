package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.operationLocked
import com.marios.swipephotocleaner.data.burstGroups
import com.marios.swipephotocleaner.data.burstDeckMembers
import com.marios.swipephotocleaner.data.nextAfterInspectedPhoto
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.data.archivedUnresolved
import android.net.Uri
import androidx.compose.ui.text.style.TextAlign
import android.text.format.Formatter
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.ui.platform.LocalDensity
import com.marios.swipephotocleaner.core.calendarRange
import com.marios.swipephotocleaner.core.dateFilterLabel
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.SortWorkProgress
import com.marios.swipephotocleaner.core.stoppedMoveSummary
import com.marios.swipephotocleaner.core.baseSortMode
import com.marios.swipephotocleaner.core.historicalOutsideScope
import com.marios.swipephotocleaner.core.matchesHistoryScope
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.MediaTypeFilter
import com.marios.swipephotocleaner.core.matchesSortTime
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.zIndex
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.state.ToggleableState
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.SortCursor
import com.marios.swipephotocleaner.core.SortKey
import com.marios.swipephotocleaner.core.SortOrder
import com.marios.swipephotocleaner.data.sortKey
import androidx.activity.compose.BackHandler
import com.marios.swipephotocleaner.data.BatchReceipt
import com.marios.swipephotocleaner.data.OperationReceipt
import com.marios.swipephotocleaner.data.RepairHistorySnapshot
import com.marios.swipephotocleaner.data.OrganizerConfig
import com.marios.swipephotocleaner.data.ExcludedFolder
import com.marios.swipephotocleaner.data.asFolderRules
import androidx.compose.material.icons.filled.Add
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.mediaKindForUri
import com.marios.swipephotocleaner.data.KeepReview
import com.marios.swipephotocleaner.data.LocalUndoResult
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.matches
import com.marios.swipephotocleaner.data.hasDecisionIdentity
import com.marios.swipephotocleaner.data.decisionIdentity
import com.marios.swipephotocleaner.data.matchesSource
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.SimilarityGroup

/** Shared navigation affordance: a real Material action, mirrored for RTL.
 * Stable accessibility identity and a full 48dp target even on narrow screens. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun NavigateBackButton(onClick: () -> Unit, modifier: Modifier = Modifier,
                                onDarkSurface: Boolean = false) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp)
        .testTag("navigateBack").semantics {
            testTagsAsResourceId = true
            contentDescription = "Back"
        }) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null,
            tint = if (onDarkSurface) Color.White else MaterialTheme.colorScheme.onSurface)
    }
}

/** Compact scope selector for list/result screens. No persistent chip
 * surface or duplicated label; the chevron advertises the same picker
 * interaction as Sort's intentionally tonal scope controls. */
@Composable
internal fun CompactScopeButton(label: String, onClick: () -> Unit,
                                modifier: Modifier = Modifier, enabled: Boolean = true,
                                icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    TextButton(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        if (icon != null) {
            CompactMenuIcon(icon)
            Spacer(Modifier.width(4.dp))
        }
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 200.dp))
        Icon(Icons.Default.KeyboardArrowDown, contentDescription = null,
            modifier = Modifier.size(18.dp))
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun Header(
    title: String,
    onBack: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    onDarkSurface: Boolean = false,
    trailingText: String? = null,
    subtitle: String? = null,
    onReviewAll: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (onReviewAll != null) 52.dp else 58.dp)
            .padding(horizontal = if (onReviewAll != null) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) NavigateBackButton(onBack, onDarkSurface = onDarkSurface)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (trailingText != null) Text(trailingText, Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodyMedium)
        if (onReviewAll != null) IconButton(onClick = onReviewAll,
            modifier = Modifier.size(48.dp).testTag("homeAllPending").semantics { testTagsAsResourceId = true }) {
            Icon(Icons.Default.Checklist, contentDescription = "Review all pending")
        }
        if (onSettings != null) IconButton(onClick = onSettings,
            modifier = Modifier.size(48.dp).testTag("homeSettings").semantics {
                testTagsAsResourceId = true
                contentDescription = "Settings"
            }) {
            Icon(Icons.Default.Settings, contentDescription = null)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    pairs: List<FolderPair>,
    pending: List<PendingDecision>,
    photos: List<GalleryPhoto>,
    onCreate: () -> Unit,
    onEdit: (Long) -> Unit,
    onSort: (Long?) -> Unit,
    onReview: (String?, Boolean) -> Unit,
    onSettings: () -> Unit,
    onReorder: (List<Long>, (Boolean) -> Unit) -> Unit,
    batchReceipt: BatchReceipt? = null,
    onDismissBatchReceipt: (String) -> Unit = {},
    onCompare: () -> Unit = {},
    progressKeys: Set<String> = emptySet(),
    aliases: Map<String, String> = emptyMap(),
    storageHeader: @Composable () -> Unit = {},
    onReviewAll: () -> Unit = { onReview(null, false) },
    onReviewMoves: () -> Unit = { onReview(null, false) },
    animateEntrance: Boolean = false,
    entranceReady: Boolean = true,
    entranceAwaitingCallback: Boolean = false,
    entranceSuppressed: Boolean = false,
    animateStorage: Boolean = true,
    onEntranceStarted: () -> Unit = {},
    onDateRepair: () -> Unit = {},
    canStopMove: Boolean = false,
    moveStopRequested: Boolean = false,
    onStopMove: (String) -> Unit = {}
) {
    val entrance = rememberHomeEntrance(animateEntrance, entranceReady, onEntranceStarted,
        awaitingCallback = entranceAwaitingCallback, suppressed = entranceSuppressed)
    val actionablePending = remember(pending) { pending.filterNot { it.archivedUnresolved } }
    val archivedCount = pending.size - actionablePending.size
    val activePaths = remember(pairs) { pairs.flatMap { it.destinationPaths() }.toSet() }
    val previews = remember(activePaths, pending, photos) { destinationPreviews(activePaths, pending, photos) }
    val pendingCounts = remember(pending) {
        actionablePending.filter { it.target == "folder" }.groupingBy { it.destinationPath }.eachCount()
    }
    val listState = rememberLazyListState()
    val reorder = rememberPairReorder(pairs, listState, onReorder)
    Column(Modifier.semantics { testTagsAsResourceId = true }) {
        Header("SwipePhotoCleaner", onSettings = onSettings, onReviewAll = onReviewAll)
        // Running and unresolved outcomes must stay prominent even when the list scrolls.
        BatchStatusStrip(batchReceipt?.takeIf { it.status != "completed" || it.verified != it.total },
            onDismissBatchReceipt, canStopMove = canStopMove,
            moveStopRequested = moveStopRequested, onStopMove = onStopMove)
        LazyColumn(
            Modifier.fillMaxSize().testTag("homeList").pairReorderGestures(reorder),
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "storage-usage") {
                Box(Modifier.fillMaxWidth().then(
                    if (animateStorage) Modifier.homeEntrance(entrance, 0) else Modifier
                )) { storageHeader() }
            }
            item(key = "whole-gallery-modes") {
                val trashCount = actionablePending.count { it.target == "trash" }
                Box(Modifier.fillMaxWidth().homeEntrance(entrance, 1)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HomeMode(Modifier.fillMaxWidth(), "Keep / Trash", Icons.Default.Swipe,
                            "homeKeepTrash", { onSort(null) }, trashCount) { onReview(null, true) }
                        HomeMode(Modifier.fillMaxWidth(), "Compare", Icons.Default.Compare, "homeCompare", onCompare)
                        HomeMode(Modifier.fillMaxWidth(), "Date Repair", Icons.Default.DateRange, "homeDateRepair", onDateRepair)
                    }
                }
            }
            if (archivedCount > 0) item(key = "archived-warning") {
                TextButton(onClick = onReviewAll, modifier = Modifier.fillMaxWidth()) {
                    Text("$archivedCount archived unresolved · Review all",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            item(key = "pair-header") {
                BoxWithConstraints(Modifier.fillMaxWidth().homeEntrance(entrance, 2)) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val titleStyle = MaterialTheme.typography.titleMedium
                    val actionStyle = MaterialTheme.typography.labelLarge
                    fun widthOf(label: String, style: androidx.compose.ui.text.TextStyle) =
                        with(density) { measurer.measure(AnnotatedString(label), style = style,
                            softWrap = false, maxLines = 1).size.width.toDp() }
                    val required = widthOf("Folder sorting", titleStyle) + widthOf("Review moves", actionStyle) +
                        widthOf("New setup", actionStyle) + 64.dp
                    @Composable fun actions() {
                        TextButton(onClick = onReviewMoves,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("homePendingMoves"),
                            contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Review moves") }
                        TextButton(onClick = onCreate,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("homeNewPair"),
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New setup")
                        }
                    }
                    if (maxWidth >= required) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Folder sorting", Modifier.weight(1f), style = titleStyle)
                            actions()
                        }
                    } else Column {
                        Text("Folder sorting", style = titleStyle)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
                    }
                }
            }
            if (pairs.isEmpty()) item {
                Text("Choose one or two destination folders to start sorting.",
                    Modifier.homeEntrance(entrance, 3), style = MaterialTheme.typography.bodyMedium)
            }
            items(reorder.visiblePairs, key = { it.id }) { pair ->
                val dragged = reorder.dragId == pair.id
                val settling = reorder.settlement?.id == pair.id
                Card(Modifier.fillMaxWidth()
                    .homeEntrance(entrance, 3)
                    .animateItem(fadeInSpec = tween(OrganizerMotion.CHANGE_MS, easing = OrganizerMotion.exit), fadeOutSpec = null,
                        placementSpec = if (dragged || settling) null else
                            tween(OrganizerMotion.CHANGE_MS, easing = OrganizerMotion.placement))
                    .zIndex(if (dragged || settling) 1f else 0f)
                    .graphicsLayer {
                        translationY = reorder.translation(pair.id)
                    }
                    .then(if (dragged) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(14.dp)) else Modifier)
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction("Move pair up") { reorder.moveBy(pair.id, -1) },
                            CustomAccessibilityAction("Move pair down") { reorder.moveBy(pair.id, 1) }
                        )
                    }
                    .testTag("pairCard:${pair.id}"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val named = !pair.name.isNullOrBlank()
                        val pairTitle = pairDisplayName(pair, aliases)
                        val separateTitle = named && (pairTitle.length > 14 || LocalDensity.current.fontScale > 1.1f)
                        if (separateTitle) Text(pairTitle, Modifier.fillMaxWidth()
                            .onGloballyPositioned { reorder.setTitle(pair.id, it) },
                            style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val gripActive = dragged || reorder.pressedId == pair.id
                            Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (gripActive) MaterialTheme.colorScheme.primaryContainer
                                    else Color.Transparent)
                                .onGloballyPositioned { reorder.setHandle(pair.id, it) }
                                .testTag("pairDragHandle:${pair.id}")
                                .semantics {
                                    contentDescription = "Drag to reorder"
                                    stateDescription = if (dragged) "Dragging" else "Ready"
                                    customActions = listOf(
                                        CustomAccessibilityAction("Move pair up") { reorder.moveBy(pair.id, -1) },
                                        CustomAccessibilityAction("Move pair down") { reorder.moveBy(pair.id, 1) }
                                    )
                                }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.DragIndicator, contentDescription = null,
                                    tint = if (gripActive) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                            }
                            if (named && !separateTitle) {
                                Text(pairTitle, Modifier.weight(1f)
                                    .onGloballyPositioned { reorder.setTitle(pair.id, it) },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            val sortPress = remember { MutableInteractionSource() }
                            FilledTonalButton(onClick = { onSort(pair.id) }, modifier = (if (!named || separateTitle)
                                Modifier.weight(1f) else Modifier).heightIn(min = 48.dp)
                                .testTag("pairSort:${pair.id}").organizerPressScale(sortPress), interactionSource = sortPress,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                                Text(sortActionLabel("pair:${pair.id}", progressKeys),
                                    style = MaterialTheme.typography.labelLarge)
                            }
                            IconButton(onClick = { onEdit(pair.id) },
                                modifier = Modifier.size(48.dp).testTag("pairEdit:${pair.id}")) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val leftName = folderDisplayName(pair.leftPath, aliases)
                        val rightName = folderDisplayName(pair.rightPath, aliases)
                        if (pair.isSingleDestination()) {
                            DestinationCard(pair.leftPath, leftName, "Both swipes",
                                pendingCounts[pair.leftPath] ?: 0, previews[pair.leftPath],
                                Modifier.fillMaxWidth(), compact = false) { onReview(pair.leftPath, false) }
                        } else BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val density = LocalDensity.current
                            val measurer = rememberTextMeasurer()
                            val titleStyle = MaterialTheme.typography.titleSmall
                            val pathStyle = MaterialTheme.typography.labelSmall
                            // The mirrored header needs room for arrow, cover and gaps in each column.
                            val textWidth = with(density) { ((maxWidth - 8.dp) / 2 - 68.dp).roundToPx() }
                            fun fits(name: String, path: String): Boolean {
                                if (textWidth <= 0) return false
                                val constraints = Constraints(maxWidth = textWidth)
                                return !measurer.measure(AnnotatedString(name), style = titleStyle,
                                    maxLines = 1, softWrap = false, constraints = constraints).hasVisualOverflow &&
                                    !measurer.measure(AnnotatedString(path), style = pathStyle,
                                        maxLines = 1, softWrap = false, constraints = constraints).hasVisualOverflow
                            }
                            if (maxWidth >= 340.dp && density.fontScale <= 1.2f &&
                                fits(leftName, pair.leftPath) && fits(rightName, pair.rightPath)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DestinationCard(pair.leftPath, leftName, "Left swipe",
                                        pendingCounts[pair.leftPath] ?: 0, previews[pair.leftPath], Modifier.weight(1f), true
                                    ) { onReview(pair.leftPath, false) }
                                    DestinationCard(pair.rightPath, rightName, "Right swipe",
                                        pendingCounts[pair.rightPath] ?: 0, previews[pair.rightPath], Modifier.weight(1f), true
                                    ) { onReview(pair.rightPath, false) }
                                }
                            } else Column {
                                DestinationCard(pair.leftPath, leftName, "Left swipe",
                                    pendingCounts[pair.leftPath] ?: 0, previews[pair.leftPath], Modifier.fillMaxWidth(), false
                                ) { onReview(pair.leftPath, false) }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                DestinationCard(pair.rightPath, rightName, "Right swipe",
                                    pendingCounts[pair.rightPath] ?: 0, previews[pair.rightPath], Modifier.fillMaxWidth(), false
                                ) { onReview(pair.rightPath, false) }
                            }
                        }

                    }
                }
            }
            // A removed or edited pair never makes its queued destinations inaccessible.
            val oldPaths = pending.filter { it.target == "folder" && !it.archivedUnresolved }
                .mapNotNull { it.destinationPath }
                .filter { it !in activePaths }.distinct()
            if (oldPaths.isNotEmpty()) {
                item { Text("Other pending folders", Modifier.testTag("pendingFoldersHeader").homeEntrance(entrance, 3),
                    style = MaterialTheme.typography.titleMedium) }
                items(oldPaths) { path ->
                    Card(Modifier.fillMaxWidth().homeEntrance(entrance, 3).clip(RoundedCornerShape(14.dp)).organizerClickable(onClick = { onReview(path, false) })
                        .testTag("pendingFolder:$path"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f)) {
                                Text(folderDisplayName(path, aliases), style = MaterialTheme.typography.titleSmall)
                                Text(path, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            PendingBadge(pendingCounts[path] ?: 0)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeMode(modifier: Modifier, title: String,
                     icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, onClick: () -> Unit,
                     trashCount: Int? = null, onTrash: () -> Unit = {}) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .organizerClickable(role = Role.Button, scaleOnTouch = true, onClick = onClick)
                .testTag(tag).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            if (trashCount != null) {
                // Sibling actions rather than nested clickables: the badge only opens Trash Review.
                val color = if (trashCount > 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                Row(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .organizerClickable(role = Role.Button, onClick = onTrash)
                    .semantics { contentDescription = "Pending trash ($trashCount)" }
                    .testTag("homePendingTrash").padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$trashCount pending", color = color, style = MaterialTheme.typography.labelMedium)
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null,
                        tint = color, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun PendingBadge(count: Int, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$count pending", modifier = modifier, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DestinationCard(
    path: String, name: String, direction: String, count: Int, preview: GalleryPhoto?,
    modifier: Modifier, compact: Boolean, onClick: () -> Unit
) {
    val clickable = modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
        .organizerClickable(label = "Review $direction destination: $path", role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "$direction · $name · $path · $count pending" }
        .testTag("folderPreview:$path")
    val left = direction == "Left swipe"
    @Composable fun cover() {
        // Keep the path-owned native node and its bounds stable when Room
        // changes the newest queued URI or clears the cover. The decoded
        // content underneath it remains independently keyed by photo revision.
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(6.dp))
            .testTag("folderCover:$path").semantics {
                stateDescription = if (preview == null) "Empty cover" else "Folder cover"
            }) {
            if (preview != null) GalleryImage(preview.uri, Modifier.fillMaxSize(), 300,
                ContentScale.Crop, preview) { FolderCoverPlaceholder(Modifier.fillMaxSize()) }
            else FolderCoverPlaceholder(Modifier.fillMaxSize())
        }
    }
    @Composable fun arrow() {
        Icon(if (left) Icons.AutoMirrored.Filled.ArrowBack else Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = direction, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
    @Composable fun RowScope.identity(mirrored: Boolean) {
        Column(Modifier.weight(1f), horizontalAlignment = if (mirrored) Alignment.End else Alignment.Start) {
            Text(name, style = MaterialTheme.typography.titleSmall,
                textAlign = if (mirrored) TextAlign.End else TextAlign.Start)
            Text(path, modifier = Modifier.testTag("folderPath:$path"), style = MaterialTheme.typography.labelSmall,
                textAlign = if (mirrored) TextAlign.End else TextAlign.Start,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (direction == "Both swipes") {
        Row(clickable.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                cover()
                Text(name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                Text(path, modifier = Modifier.testTag("folderPath:$path"),
                    style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                PendingBadge(count, Modifier.testTag("folderPending:$path"))
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
    } else if (compact) {
        Column(clickable.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (left) { arrow(); cover() }
                identity(!left)
                if (!left) { cover(); arrow() }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) { PendingBadge(count, Modifier.testTag("folderPending:$path")) }
        }
    } else {
        Row(clickable.padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            arrow()
            cover()
            identity(false)
            PendingBadge(count, Modifier.testTag("folderPending:$path"))
        }
    }
}

@Composable
private fun FolderCoverPlaceholder(modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Folder, contentDescription = "Folder",
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PairEditorScreen(
    pair: FolderPair?,
    knownPaths: List<String>,
    photos: List<GalleryPhoto>,
    exclusions: Map<String, Boolean>,
    onSave: (String, String, Boolean, Boolean, String?, String?) -> Unit,
    onBack: () -> Unit,
    saving: Boolean = false,
    aliases: Map<String, String> = emptyMap(),
    pending: List<PendingDecision> = emptyList(),
    removalBlocked: Boolean = false,
    onRemove: (FolderPair, Int, Int) -> Unit = { _, _, _ -> }
) {
    val savedSingle = pair?.isSingleDestination() == true
    val initialRight = if (savedSingle) "" else pair?.rightPath.orEmpty()
    val initialShowRight = !savedSingle && pair?.showRightSource == true
    var showSecondEditor by rememberSaveable(pair?.id) { mutableStateOf(!savedSingle) }
    var left by rememberSaveable(pair?.id) { mutableStateOf(pair?.leftPath ?: "") }
    var right by rememberSaveable(pair?.id) { mutableStateOf(initialRight) }
    var leftDraft by rememberSaveable(pair?.id) { mutableStateOf<String?>(null) }
    var rightDraft by rememberSaveable(pair?.id) { mutableStateOf<String?>(null) }
    var showLeft by rememberSaveable(pair?.id) { mutableStateOf(pair?.showLeftSource ?: false) }
    var showRight by rememberSaveable(pair?.id) { mutableStateOf(initialShowRight) }
    var pickerFor by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRemoval by remember { mutableStateOf<FolderPair?>(null) }
    var confirmedLeft by remember { mutableIntStateOf(0) }
    var confirmedRight by remember { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun openPicker(side: String) {
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        pickerFor = side
    }
    fun updatePath(side: String, path: String) {
        if (side == "left") {
            if (FolderRules.normalize(left)?.let(FolderRules::directoryKey) != FolderRules.normalize(path)?.let(FolderRules::directoryKey)) leftDraft = null
            left = path
        } else {
            if (FolderRules.normalize(right)?.let(FolderRules::directoryKey) != FolderRules.normalize(path)?.let(FolderRules::directoryKey)) rightDraft = null
            right = path
        }
    }
    var discardDraft by rememberSaveable { mutableStateOf(false) }
    val dirty = left != pair?.leftPath.orEmpty() || right != initialRight ||
        showLeft != (pair?.showLeftSource ?: false) || showRight != initialShowRight ||
        leftDraft != null || rightDraft != null
    fun closeEditor() {
        if (!saving) { if (dirty) discardDraft = true else onBack() }
    }
    BackHandler(enabled = dirty || saving) { closeEditor() }
    val l = FolderRules.normalize(left)
    val r = FolderRules.normalize(right)
    val sameDestination = l != null && r != null && FolderRules.sameDirectory(l, r)
    val resolved = FolderRules.resolveDestinations(left, right)
    val singleDraft = resolved?.let { FolderRules.sameDirectory(it.first, it.second) } == true
    val leftPathError = when {
        left.isNotBlank() && l == null -> "Use a valid relative folder path."
        l != null && !OrganizerConfig.validPath(l) -> "Folder path must be at most 1024 characters."
        else -> null
    }
    val rightPathInputError = when {
        right.isNotBlank() && r == null -> "Use a valid relative folder path."
        r != null && !OrganizerConfig.validPath(r) -> "Folder path must be at most 1024 characters."
        else -> null
    }
    val leftNameError = if (!OrganizerConfig.validAliasDraft(leftDraft))
        "Folder name must be at most 200 characters." else null
    val rightNameError = if (!OrganizerConfig.validAliasDraft(rightDraft))
        "Folder name must be at most 200 characters." else null
    val duplicateError = if (sameDestination) "Choose a different folder for the right swipe." else null
    val rightPathError = rightPathInputError ?: duplicateError
    // Keep the existing footer message precedence and Save guard; only the
    // individual field's error state/semantics have independent ownership.
    val leftError = leftPathError ?: leftNameError
    val rightError = rightPathInputError ?: rightNameError ?: duplicateError
    val canSave = !saving && resolved != null && leftError == null && rightError == null
    val covers = remember(l, r, pending, photos) {
        destinationPreviews(listOfNotNull(l, r).toSet(), pending, photos)
    }
    val formScroll = rememberScrollState()
    val shortScroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().semantics { testTagsAsResourceId = true }) {
        // Use the post-inset viewport, not orientation or device identity.
        // On very short windows the header and footer must not consume the
        // entire body. Keep one stable composition and one active scroll
        // container so fields/drafts and focus survive the IME transition.
        val fontScale = LocalDensity.current.fontScale
        val shortHeight = maxHeight < 240.dp * (fontScale / 1.5f).coerceIn(1f, 4f / 3f)
        Column(Modifier.fillMaxSize().then(if (shortHeight)
            Modifier.testTag("pairEditorForm").verticalScroll(shortScroll) else Modifier)) {
            Header(when {
                pair == null -> "New setup"
                savedSingle -> "Edit single"
                else -> "Edit pair"
            }, ::closeEditor)
            Column(
                Modifier.fillMaxWidth().then(if (shortHeight) Modifier else
                    Modifier.weight(1f).testTag("pairEditorForm").verticalScroll(formScroll)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showSecondEditor) TextButton(enabled = !saving, onClick = {
                    val oldLeft = left; left = right; right = oldLeft
                    val oldDraft = leftDraft; leftDraft = rightDraft; rightDraft = oldDraft
                    val oldFlag = showLeft; showLeft = showRight; showRight = oldFlag
                }) {
                    Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Swap left and right")
                }
                if (l != null && r != null && !sameDestination &&
                    (FolderRules.isWithin(l, r) || FolderRules.isWithin(r, l))) Text(
                    "Destinations overlap as parent and child. Check which source folders are visible.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                PairDestinationEditor("Left", left, l, leftDraft, { leftDraft = it },
                    { updatePath("left", it) }, { openPicker("left") },
                    aliases, l?.let { covers[it] }, leftPathError, leftNameError, showLeft,
                    { showLeft = it }, exclusions, saving, bothSwipes = singleDraft && l != null,
                    shortHeight = shortHeight)
                if (showSecondEditor) {
                    PairDestinationEditor("Right", right, r, rightDraft, { rightDraft = it },
                        { updatePath("right", it) }, { openPicker("right") },
                        aliases, r?.let { covers[it] }, rightPathError, rightNameError, showRight,
                        { showRight = it }, exclusions, saving, bothSwipes = singleDraft && r != null,
                        shortHeight = shortHeight)
                } else TextButton(enabled = !saving, onClick = { showSecondEditor = true },
                    modifier = Modifier.align(Alignment.CenterHorizontally).testTag("pairEditorAddSecond")) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add second folder")
                }
                Text("Swipe exclusions override source selection. Pending photos keep their original destinations.",
                    style = MaterialTheme.typography.bodySmall)
                if (pair != null) TextButton(
                    onClick = {
                        focusManager.clearFocus(force = true)
                        keyboard?.hide()
                        confirmedLeft = pending.count { it.target == "folder" && it.destinationPath == pair.leftPath }
                        confirmedRight = if (savedSingle) 0 else pending.count {
                            it.target == "folder" && it.destinationPath == pair.rightPath
                        }
                        confirmRemoval = pair
                    },
                    enabled = !saving && !removalBlocked,
                    modifier = Modifier.align(Alignment.CenterHorizontally).testTag("pairEditorRemove"),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Icon(Icons.Default.Delete, contentDescription = null); Spacer(Modifier.width(8.dp)); Text(if (savedSingle) "Remove single" else "Remove pair") }
            }
            // Keep validation visible beside the disabled Save action even when
            // the corresponding field is below the fold or has a long path.
            (leftError ?: rightError)?.let { message ->
                Text(message, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("pairEditorValidation"),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (singleDraft) Text("Both swipes move to this folder.",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("pairEditorSingleHint"), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
            val saveLabel = when {
                saving -> "Saving…"
                singleDraft -> "Save single"
                resolved != null -> "Save pair"
                else -> "Save"
            }
            val savePress = remember { MutableInteractionSource() }
            Button(
                interactionSource = savePress,
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboard?.hide()
                    onSave(left, right, showLeft, showRight, leftDraft, rightDraft)
                },
                enabled = canSave,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("pairEditorSave")
                    .semantics { contentDescription = saveLabel }
                    .organizerPressScale(savePress, enabled = canSave)
            ) { Text(saveLabel) }
        }
    }
    if (discardDraft) AlertDialog(onDismissRequest = { discardDraft = false },
        title = { Text("Discard unsaved changes?") },
        text = { Text("Your saved sorting setup and pending decisions will not change.") },
        confirmButton = { TextButton(onClick = { discardDraft = false; onBack() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { discardDraft = false }) { Text("Continue editing") } })
    if (pickerFor != null) FolderPicker(knownPaths, photos, aliases = aliases, onChoose = { path ->
        updatePath(pickerFor.orEmpty(), path)
        pickerFor = null
    }, onClose = { pickerFor = null })
    confirmRemoval?.let { saved ->
        AlertDialog(
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { if (!saving) confirmRemoval = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(if (saved.isSingleDestination()) "Remove single?" else "Remove pair?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Only the saved sorting configuration will be removed. No files or folders will be deleted. Unsaved edits will be discarded.")
                    if (confirmedLeft + confirmedRight > 0) {
                        Text("Pending photos", style = MaterialTheme.typography.titleSmall)
                        Text("${folderDisplayName(saved.leftPath, aliases)} · $confirmedLeft pending\n${saved.leftPath}")
                        if (!saved.isSingleDestination())
                            Text("${folderDisplayName(saved.rightPath, aliases)} · $confirmedRight pending\n${saved.rightPath}")
                        Text("All pending photos stay queued. Review them through another pair or Pending folders on Home.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoval = null
                    onRemove(saved, confirmedLeft, confirmedRight)
                }, enabled = !saving && !removalBlocked,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirmRemovePair").semantics { testTagsAsResourceId = true }) {
                        Text(if (saved.isSingleDestination()) "Remove single" else "Remove pair")
                    }
            },
            dismissButton = { TextButton(onClick = { confirmRemoval = null }) { Text("Cancel") } }
        )
    }
}

/** Re-request visibility only when the focused field enters the short
 * viewport or receives focus there. Compose handles ordinary text scrolling. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun pairEditorFieldVisibility(shortHeight: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(shortHeight, focused) {
        if (shortHeight && focused) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    return Modifier.bringIntoViewRequester(requester).onFocusChanged { focused = it.hasFocus }
}

@Composable
private fun PairDestinationEditor(
    side: String, path: String, normalized: String?, aliasDraft: String?, onAlias: (String) -> Unit,
    onPath: (String) -> Unit, onPicker: () -> Unit, aliases: Map<String, String>, cover: GalleryPhoto?,
    pathError: String?, nameError: String?, showSource: Boolean, onSource: (Boolean) -> Unit,
    exclusions: Map<String, Boolean>, saving: Boolean, bothSwipes: Boolean = false,
    shortHeight: Boolean = false
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(if (bothSwipes) "← →" else if (side == "Left") "←" else "→", Modifier.padding(8.dp),
                        style = MaterialTheme.typography.titleMedium)
                }
                Column(Modifier.weight(1f)) {
                    OutlinedTextField(aliasDraft ?: normalized?.let { folderDisplayName(it, aliases) }.orEmpty(),
                        onAlias, enabled = !saving && normalized != null, singleLine = true,
                        label = { Text("Folder name") }, isError = nameError != null,
                        modifier = Modifier.fillMaxWidth().testTag("pairEditor${side}Name")
                            .then(pairEditorFieldVisibility(shortHeight))
                            .semantics { if (nameError != null) error(nameError) })
                    Text(if (bothSwipes) "Both swipes" else "$side swipe", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FolderTreeThumbnail(cover, 44.dp)
                OutlinedTextField(path, onPath, enabled = !saving, modifier = Modifier.weight(1f)
                    .testTag("pairEditor${side}Path")
                    .then(pairEditorFieldVisibility(shortHeight))
                    .semantics { if (pathError != null) error(pathError) },
                    label = { Text("Destination path") }, isError = pathError != null,
                    trailingIcon = {
                        IconButton(onClick = onPicker, enabled = !saving,
                            modifier = Modifier.size(48.dp).testTag("pairEditor${side}Picker")
                                .semantics { contentDescription = "Choose ${side.lowercase()} folder" }) {
                            Icon(Icons.Default.Folder, contentDescription = null)
                        }
                    })
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val allowed = normalized != null && !FolderRules.isExcluded(normalized, exclusions)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = showSource && allowed, enabled = !saving && allowed,
                        role = Role.Switch, onValueChange = onSource)
                    .testTag("pairEditor${side}Source"),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (bothSwipes) "Include subfolders as sources" else "Include as source")
                    if (normalized != null && !allowed)
                        Text("Excluded from swipe sources", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Only the row handles input; the drawn switch remains passive.
                Switch(checked = showSource && allowed, enabled = !saving && allowed,
                    onCheckedChange = null, modifier = Modifier.testTag("pairEditor${side}SourceVisual"))
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    exclusions: List<ExcludedFolder>,
    knownPaths: List<String>,
    photos: List<GalleryPhoto>,
    accessDescription: String,
    onSetExcluded: (String, Boolean) -> Unit,
    onManageAccess: () -> Unit,
    onBack: () -> Unit,
    notificationAvailability: com.marios.swipephotocleaner.data.OperationNotificationAvailability =
        com.marios.swipephotocleaner.data.OperationNotificationAvailability(false, false),
    onManageNotifications: () -> Unit = {},
    onRequestOperationNotifications: () -> Unit = {},
    appearance: Appearance = Appearance.SYSTEM,
    onAppearanceChange: (Appearance) -> Unit = {},
    aliases: Map<String, String> = emptyMap(),
    configuration: OrganizerConfig? = null,
    configTransfer: ConfigTransferSession,
    onExportConfiguration: (OrganizerConfig) -> Unit,
    onReadConfiguration: () -> Unit,
    history: List<OperationReceipt> = emptyList(),
    repairHistory: kotlinx.coroutines.flow.Flow<RepairHistorySnapshot?>? = null,
    onImportConfiguration: (OrganizerConfig, (ConfigImportCompletion?) -> Unit) -> Unit = { _, done -> done(null) },
    mediaManagementSupported: Boolean = false,
    mediaManagementGranted: Boolean = false,
    onManageMedia: () -> Unit = {},
    allFilesGranted: Boolean = false,
    onManageAllFiles: () -> Unit = {}
) {
    val context = LocalContext.current
    val installedVersion = remember(context.applicationContext) {
        try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            InstalledVersion(info.versionName ?: "Unavailable", info.longVersionCode.toString())
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            InstalledVersion("Unavailable", "Unavailable")
        } catch (_: SecurityException) {
            InstalledVersion("Unavailable", "Unavailable")
        }
    }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val rules = remember(exclusions) { exclusions.asFolderRules() }
    val rows = remember(knownPaths, exclusions) {
        FolderRules.directoryTree(knownPaths + exclusions.map { it.path },
            exclusions.filter { it.excluded }.map { it.path })
    }
    val summaries = remember(photos) { folderTreeSummaries(photos) }
    val branchLabel = remember(photos) { if (photos.any { it.kind == MediaKind.VIDEO }) "items" else "photos" }
    val mixedBranches = remember(rules) { FolderRules.mixedExclusionBranches(rules) }
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        Header("Settings", onBack)
        LazyColumn(Modifier.fillMaxSize().testTag("settingsList"), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Swipe exclusions", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showPicker = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp)); Text("Add folder")
                    }
                }
                Text("Hide already organized folders from swipe sessions. They remain available as destinations and in other tools.",
                    style = MaterialTheme.typography.bodySmall)
            }
            items(rows, key = { FolderRules.directoryKey(it.path) }) { row ->
                val hidden = FolderRules.isExcluded(row.path, rules)
                val summary = summaries[FolderRules.directoryKey(row.path)]
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FolderTreeIndent(row.depth)
                    FolderTreeThumbnail(summary?.cover, 36.dp)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (row.depth == 0 && folderDisplayName(row.path, aliases) == row.path.trimEnd('/').substringAfterLast('/')) row.path else folderDisplayName(row.path, aliases),
                            style = MaterialTheme.typography.bodyMedium)
                        if (FolderRules.directoryKey(row.path) in aliases) Text(row.path, style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.Center) {
                            FolderExclusionStateLabel(FolderRules.exclusionState(row.path, rules),
                                modifier = Modifier.testTag("settingsExclusionState:${row.path}"),
                                mixed = FolderRules.directoryKey(row.path) in mixedBranches)
                            Text("${summary?.count ?: 0} $branchLabel in branch",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val action = if (hidden) "Include" else "Exclude"
                    TextButton(
                        onClick = { onSetExcluded(row.path, !hidden) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("exclusionToggle:${row.path}")
                            .semantics { contentDescription = "$action ${row.path}" },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) { Text(action) }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Text("Access", style = MaterialTheme.typography.titleMedium)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    @Composable fun permissionHeader(title: String, action: String, onClick: () -> Unit,
                        modifier: Modifier = Modifier) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(title, Modifier.align(Alignment.CenterVertically),
                                style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)) { Text(action) }
                        }
                    }
                    permissionHeader("Photo access", "Manage access", onManageAccess)
                    accessDescription.lines().forEach { description ->
                        Text(description, style = MaterialTheme.typography.bodySmall)
                    }
                    if (mediaManagementSupported) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        permissionHeader("Media management",
                            if (mediaManagementGranted) "Manage media permission" else "Allow media management",
                            onManageMedia, Modifier.testTag("manageMediaSettings"))
                        Text(if (mediaManagementGranted) "Allowed in Android settings" else "Not allowed",
                            Modifier.testTag("manageMediaState"), style = MaterialTheme.typography.bodyMedium)
                        Text("Optional access to reduce repeated Android confirmations. Review and confirm your selection in the app first. Files go to system trash, never permanent deletion.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    permissionHeader("All files access",
                        if (allFilesGranted) "Manage all files access" else "Allow all files access",
                        onManageAllFiles, Modifier.testTag("manageAllFilesSettings"))
                    Text(if (allFilesGranted) "Allowed in Android settings" else "Not allowed",
                        Modifier.testTag("manageAllFilesState"), style = MaterialTheme.typography.bodyMedium)
                    Text("Optional. May allow moving shared media from folders owned by other apps, such as WhatsApp. Review and confirm moves as usual. This grant is broader than photo access; turn it off to use selected-only gallery access.",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    permissionHeader("Operation notifications", "Manage notifications", onManageNotifications)
                    Text(notificationAvailability.label, Modifier.testTag("operationNotificationState"),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Text("Appearance", style = MaterialTheme.typography.titleMedium)
                BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                    val compact = maxWidth >= 270.dp && LocalDensity.current.fontScale <= 1.3f
                    val choiceContent: @Composable (Appearance, Modifier) -> Unit = { choice, modifier ->
                        val selected = appearance == choice
                        Surface(modifier.heightIn(min = 48.dp)
                            .selectable(selected = selected, role = Role.RadioButton,
                                onClick = { onAppearanceChange(choice) })
                            .testTag("appearance:${choice.name}"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically) {
                                if (selected) {
                                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(choice.label, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    if (compact) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Appearance.entries.forEach { choiceContent(it, Modifier.weight(1f)) }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Appearance.entries.forEach { choiceContent(it, Modifier.fillMaxWidth()) }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Text("Backup and history", style = MaterialTheme.typography.titleMedium)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(enabled = configuration != null, onClick = { configTransfer.open(); onRequestOperationNotifications() },
                        modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Export / import")
                    }
                    FilledTonalButton(onClick = { showHistory = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Operation history")
                    }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Text("About", style = MaterialTheme.typography.titleMedium)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Version ${installedVersion.name}", Modifier.testTag("appVersion"),
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Build ${installedVersion.build}", Modifier.testTag("appBuild"),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (configTransfer.visible && configuration != null) ConfigTransferDialog(
        session = configTransfer, onExport = { onExportConfiguration(configuration) },
        onRead = onReadConfiguration, onImport = onImportConfiguration)
    if (showHistory) AlertDialog(onDismissRequest = { showHistory = false },
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("operationHistoryDialog"),
        title = { Text("Operation history") },
        text = {
            val repairs = repairHistory?.collectAsState(initial = null)?.value
            val entries = remember(history, repairs) { operationHistoryCards(history, repairs) }
            Column {
                if (repairs == null) Text("Repair history loading or unavailable.")
                if (entries.isEmpty() && repairs != null) Text("No recorded operations.")
                else if (entries.isNotEmpty()) androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 440.dp).testTag("operationHistoryList")) {
                items(entries.size, key = { entries[it].key }) { index ->
                    val entry = entries[index]
                    var expanded by remember(entry.key) { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("operationHistory:${entry.key}")) {
                        Text(entry.title, style = MaterialTheme.typography.titleSmall)
                        Text(entry.summary)
                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.updatedAt)),
                            style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { expanded = !expanded },
                            modifier = Modifier.testTag("operationHistoryDetails:${entry.key}")) {
                            Text(if (expanded) "Hide details" else "Show details")
                        }
                        if (expanded) entry.details.forEach { detail ->
                            Text(detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 3.dp))
                        }
                    }
                    HorizontalDivider()
                }
            }
            }
        }, confirmButton = { TextButton(onClick = { showHistory = false },
            modifier = Modifier.testTag("operationHistoryDone")) { Text("Done") } })
    if (showPicker) FolderPicker(knownPaths, photos, exclusions = true, aliases = aliases,
        exclusionRules = rules, onToggleExclusion = onSetExcluded, onChoose = {
            onSetExcluded(it, true)
            showPicker = false
        }, onClose = { showPicker = false })
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SortDeckScreen(
    pair: FolderPair?,
    photos: List<GalleryPhoto>,
    pending: List<PendingDecision>,
    kept: List<KeepReview>,
    exclusions: Map<String, Boolean>,
    viewModel: OrganizerViewModel,
    onClose: () -> Unit,
    permissionRevision: Int = 0,
    galleryReady: Boolean = true,
    galleryFailed: Boolean = false,
    photoAccess: MediaAccess = MediaAccess.FULL,
    videoAccess: MediaAccess = MediaAccess.DENIED,
    photoFailed: Boolean = false,
    videoFailed: Boolean = false,
    onGrantPhoto: () -> Unit = {},
    onGrantVideo: () -> Unit = {},
    onRetryGallery: () -> Unit = {},
    onReviewDestination: (String?, Boolean) -> Unit = { _, _ -> },
    aliases: Map<String, String> = emptyMap(),
    similarityRoute: SortSimilarityRoute = SortSimilarityRoute(),
    localReviews: List<DecisionEvent> = emptyList(),
    undoEvents: List<DecisionEvent> = emptyList(),
    processedEvents: List<DecisionEvent> = emptyList(),
    preserveTerminalKey: String? = null,
    onPreserveTerminal: (String) -> Unit = {},
    expectedGroupId: String? = null,
    onGroupChanged: (String?) -> Unit = {}
) {
    val baseMode = if (pair == null) "keep-trash" else "pair:" + pair.id
    var storedScope by remember(baseMode) { mutableStateOf(viewModel.sortScope(baseMode)) }
    val scope = storedScope ?: SortScope()
    val scopeAccessDenied = when (scope.mediaType) {
        MediaTypeFilter.PHOTOS -> photoAccess == MediaAccess.DENIED
        MediaTypeFilter.VIDEOS -> videoAccess == MediaAccess.DENIED
        MediaTypeFilter.ALL -> photoAccess == MediaAccess.DENIED && videoAccess == MediaAccess.DENIED
    }
    val scopeGalleryFailed = galleryFailed || when (scope.mediaType) {
        MediaTypeFilter.PHOTOS -> photoFailed
        MediaTypeFilter.VIDEOS -> videoFailed
        MediaTypeFilter.ALL -> photoFailed || videoFailed
    }
    val scopeGalleryReady = galleryReady && !scopeAccessDenied && !scopeGalleryFailed
    val scopeRevision by viewModel.scopeRevision.collectAsState()
    val savingModes by viewModel.scopeSavingModes.collectAsState()
    val scopeSaving = baseMode in savingModes
    LaunchedEffect(baseMode, scopeRevision) {
        storedScope = viewModel.sortScope(baseMode)
    }
    val scopeReady = storedScope != null
    val groupState = remember(baseMode, scope, pair, permissionRevision, similarityRoute) {
        similarityRoute.stateFor(baseMode, scope.cursorKey(baseMode), pair)
    }
    var activeGroup by groupState::activeGroup
    if (scopeReady && !scopeSaving && sortGroupContextLost(expectedGroupId, activeGroup?.id)) {
        // Activity state can survive process death while the exact group
        // does not. Never render an actionable wider deck in that case.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(24.dp)
                .semantics { testTagsAsResourceId = true }.testTag("sortGroupUnavailable"),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Sorting group unavailable", style = MaterialTheme.typography.titleMedium)
                Text("The previous group could not be restored. No other photos have been included. Return and choose the group again.")
                TextButton(onClick = onClose, modifier = Modifier.testTag("sortGroupUnavailableBack")) { Text("Return") }
            }
        }
        return
    }
    val modeKey = remember(baseMode, scope, activeGroup?.id) {
        scope.cursorKey(baseMode) + (activeGroup?.let { ":similar:" + it.id } ?: "")
    }
    val reopenTerminal = preserveTerminalKey != modeKey
    val onReview: (String?, Boolean) -> Unit = { path, trash ->
        onPreserveTerminal(modeKey)
        onReviewDestination(path, trash)
    }
    var showAlbums by rememberSaveable(baseMode) { mutableStateOf(false) }
    var showDates by remember { mutableStateOf(false) }
    var showOrder by remember { mutableStateOf(false) }
    var showCustomPeriod by rememberSaveable { mutableStateOf(false) }
    var showSummary by remember { mutableStateOf(false) }
    var showTypes by remember { mutableStateOf(false) }
    var showQueues by remember { mutableStateOf(false) }
    var showDecisionMenu by remember { mutableStateOf(false) }
    // A passive catalog refresh must not close the read-only browser.
    // Scope or actual access changes still retire it; no old tiles remain
    // actionable while a fresh permission/batch snapshot is pending.
    var showAlbumJump by remember(modeKey, photoAccess, videoAccess) { mutableStateOf(false) }
    var showRevisitMenu by remember { mutableStateOf(false) }
    var reviewedAction by remember { mutableStateOf<String?>(null) }
    var showReviewed by remember { mutableStateOf(false) }
    var showProcessed by remember { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf<DecisionEvent?>(null) }
    var infoPhoto by remember(modeKey) { mutableStateOf<GalleryPhoto?>(null) }
    var playingVideo by remember(modeKey) { mutableStateOf<GalleryPhoto?>(null) }
    val infoSession = remember(modeKey, infoPhoto) { PhotoInfoSession() }
    val videoSession = remember(modeKey, playingVideo) { VideoPreviewSession() }
    var now by remember(scope.range, permissionRevision) { mutableStateOf(Instant.now()) }
    LaunchedEffect(scope.range, permissionRevision) {
        while (scope.range != SortRange.ALL) {
            delay(60_000)
            now = Instant.now()
        }
    }
    var anchor by remember(modeKey) { mutableStateOf<SortKey?>(null) }
    var cursorLoaded by remember(modeKey) { mutableStateOf(false) }
    var cursorFailed by remember(modeKey) { mutableStateOf(false) }
    var cursorAttempt by remember(modeKey) { mutableIntStateOf(0) }
    var localQueued by remember(modeKey) { mutableStateOf(setOf<String>()) }
    var localCommitting by remember(modeKey) { mutableStateOf(false) }
    val isCommitting = localCommitting || viewModel.repairUiBusy
    var decisionCommit by remember(modeKey) { mutableStateOf(false) }
    // A history lookup belongs to this mounted Sort route, not a detached
    // ViewModel callback that can replace a newer filter after navigation.
    val dateReadScope = rememberCoroutineScope()
    val latestDateScope by rememberUpdatedState(Triple(baseMode, storedScope, modeKey))
    var retiringPhoto by remember(modeKey, permissionRevision) { mutableStateOf<GalleryPhoto?>(null) }
    var retiringBurstSize by remember(modeKey, permissionRevision) { mutableIntStateOf(0) }
    LaunchedEffect(modeKey, scopeReady, cursorAttempt) {
        cursorLoaded = false
        cursorFailed = false
        if (!scopeReady) return@LaunchedEffect
        viewModel.progress(modeKey).fold(
            onSuccess = { anchor = it; cursorLoaded = true },
            onFailure = { cursorFailed = true }
        )
    }
    // Browsing changes only the anchor; do not rebuild the deck on every frame.
    val undoPhotos = remember(photos) { photos.associateBy { it.uri.toString() } }
    val undoPending = remember(pending) { pending.associateBy { it.photoUri } }
    val undoBatches = remember(undoEvents) {
        undoEvents.groupBy { it.decisionBatchId ?: "single:${it.id}" }
    }
    val undoEvent = remember(undoEvents, undoPhotos, undoPending, undoBatches) {
        undoEvents.firstOrNull { event ->
            val batch = undoBatches.getValue(event.decisionBatchId ?: "single:${event.id}")
            batch.first() == event && batch.all { member ->
                undoPhotos[member.photoUri]?.let(member::matches) == true &&
                    undoPending[member.photoUri]?.operationLocked != true
            }
        }
    }
    val reviewByUri = remember(localReviews) { localReviews.associateBy { it.photoUri } }
    val comparisonActions = ComparisonActions(
        remember(pending) { pending.associateBy { it.photoUri } }, reviewByUri,
        remember(kept) { kept.associateBy { it.photoUri } }, exclusions, remember(photos) { photos.map { it.path }.distinct() }, photos, aliases,
        { viewModel.isGalleryPhotoCurrent(it, permissionRevision) },
        { items, action, path, rows, reviews, done -> viewModel.comparisonAction(items, action, path, permissionRevision, rows, reviews, done, enforceSwipeExclusions = true) }, onReview,
        { folders, first, second, rows, reviews, done ->
            viewModel.decideDuplicateFolders(folders, first, second, permissionRevision, rows, reviews, done, enforceSwipeExclusions = true)
        },
        { plan, rows, reviews, done ->
            viewModel.decideExactDuplicates(plan, permissionRevision, rows, reviews, done, enforceSwipeExclusions = true)
        }
    )
    val reviewedUris = remember(photos, reviewByUri, pair) { photos.mapNotNull { photo ->
        val uri = photo.uri.toString()
        uri.takeIf { reviewByUri[uri]?.let { it.matches(photo) && (pair == null || it.action != "keep") } == true }
    }.toSet() }
    val historyKeys = remember(baseMode, scope) { scope.historyCursorKeys(baseMode) }
    val processedForScope = remember(processedEvents, historyKeys, activeGroup?.id) {
        processedEvents.filter { matchesHistoryScope(it.modeKey, historyKeys, activeGroup?.id) }
    }
    val processedByUri = remember(processedEvents, baseMode) {
        processedEvents.filter { it.state == "processed" && it.modeKey?.let(::baseSortMode) == baseMode }
            .groupBy { it.photoUri }
    }
    val processedUris = remember(photos, processedByUri) { photos.mapNotNull { photo ->
        photo.uri.toString().takeIf { uri -> processedByUri[uri]?.any { it.matches(photo) } == true }
    }.toSet() }
    val savedPendingUris = remember(pending) { pending.map { it.photoUri }.toSet() }
    LaunchedEffect(savedPendingUris, reviewedUris) {
        localQueued = localQueued - (savedPendingUris + reviewedUris)
    }
    val pendingUris = remember(savedPendingUris, localQueued) { savedPendingUris + localQueued }
    val visibleSources = remember(photos, pair, exclusions, scope.mediaType) {
        photos.filter {
            scope.mediaType.includes(it.kind) && (if (pair == null) !FolderRules.isExcluded(it.path, exclusions)
            else FolderRules.isVisibleSource(
                it.path, pair.leftPath, pair.rightPath,
                pair.showLeftSource, pair.showRightSource, exclusions
            ))
        }
    }
    val datedSources = remember(visibleSources, scope, now) {
        visibleSources.filter { scope.matchesTime(it.captureMs, it.modifiedMs, now, ZoneId.systemDefault(), it.addedMs) }
    }
    val remaining = remember(datedSources, pendingUris, reviewedUris, processedUris) {
        datedSources.filter {
            val uri = it.uri.toString()
            uri !in pendingUris && uri !in reviewedUris && uri !in processedUris
        }
    }
    val groupPhotos = remember(activeGroup) { activeGroup?.photos?.toHashSet() }
    // A subtree toggle can leave the dated lists and selected folder keys
    // equal; its flag is independently part of both membership caches.
    val scoped = remember(datedSources, scope.folders, scope.includeSubfolders, scope.noAlbumsSelected, scope.allExcept, groupPhotos) {
        datedSources.filter { scope.containsFolder(it.volume, it.path) && (groupPhotos == null || it in groupPhotos) }
    }
    val baseOptions = remember(remaining, scope.folders, scope.includeSubfolders, scope.noAlbumsSelected, scope.allExcept) {
        remaining.filter { scope.containsFolder(it.volume, it.path) }
    }
    val options = remember(baseOptions, groupPhotos, scope.order) {
        val items = if (groupPhotos == null) baseOptions else baseOptions.filter { it in groupPhotos }
        if (scope.order == SortOrder.NEWEST) items else items.sortedWith(
            compareByDescending<GalleryPhoto> { it.sortKey(scope.order).captureMs }
                .thenByDescending { it.id }.thenByDescending { it.volume })
    }
    // Recognize full accessible sequences before applying the live deck
    // filter; never silently fold a collision hidden by an earlier decision.
    val allBursts = remember(photos, exclusions) {
        burstGroups(photos.filter { !FolderRules.isExcluded(it.path, exclusions) })
    }
    val deckBursts = remember(options, allBursts, activeGroup) {
        if (activeGroup == null) burstDeckMembers(options, allBursts) else emptyMap()
    }
    val foldedMembers = remember(deckBursts) {
        deckBursts.values.flatMap { it.drop(1) }.toHashSet()
    }
    val deckOptions = remember(options, foldedMembers) { options.filterNot { it in foldedMembers } }
    // Exact album aggregates are only needed for a visible sheet or a selected label.
    val needsAlbums = showAlbums || scope.folders.size == 1
    val albums = remember(needsAlbums, visibleSources, remaining, scope.includeSubfolders) {
        if (needsAlbums) sourceAlbums(visibleSources, remaining, scope.includeSubfolders) else emptyList()
    }
    // Show exact current classifications plus verified historical work for
    // this scope. A moved photo still visible here counts only once.
    val pendingByUri = remember(pending) { pending.associateBy { it.photoUri } }
    val counts = rememberSortScopeCounts(scoped, pendingByUri, reviewedUris, processedUris, reviewByUri)
    val (currentPending, blockedCount, currentProcessed, keptCount, deferredCount) = counts
    val processedCount = processedForScope.size
    // Membership is independent of current classification. A processed photo
    // queued again, deferred, kept or blocked is still the same current item.
    val processedOutsideScope = remember(scoped, processedForScope) {
        val history = processedForScope.map { it.photoUri to it.identity }
        val historyUris = processedForScope.mapTo(HashSet()) { it.photoUri }
        val currentMembership = scoped.asSequence()
            .filter { it.uri.toString() in historyUris && it.hasDecisionIdentity() }
            .map { it.uri.toString() to it.decisionIdentity() }.toSet()
        historicalOutsideScope(history, currentMembership)
    }
    val scopeProgress = SortWorkProgress(scoped.size, currentPending, keptCount, currentProcessed, processedOutsideScope)
    val classifiedFraction = scopeProgress.fraction
    val knownBytes = remember(options) { options.sumOf { it.size.coerceAtLeast(0L) } }
    val unknownSizes = remember(options) { options.any { it.size <= 0L } }
    val context = LocalContext.current
    val sourceLabel = if (scope.noAlbumsSelected) "No albums selected" else if (scope.allExcept) "All except ${scope.folders.size}" else when (scope.folders.size) {
        0 -> scope.mediaType.allSourcesLabel
        1 -> albums.firstOrNull { it.key in scope.folders }?.let { folderDisplayName(it.path, aliases) } ?: "Unavailable album"
        else -> "${scope.folders.size} albums"
    }
    fun setScope(updated: SortScope) {
        val normalized = updated.normalized()
        if (scopeReady && normalized != scope && !isCommitting) {
            localCommitting = true
            viewModel.saveSortScope(baseMode, normalized) { saved ->
                if (saved) {
                    // Changing scope explicitly retires the previous group.
                    onGroupChanged(null)
                    storedScope = normalized
                }
                localCommitting = false
            }
        }
    }
    val cursorKeys = remember(deckOptions, scope.order) { deckOptions.map { it.sortKey(scope.order) } }
    val resolvedAnchor = remember(anchor, deckBursts, scope.order) {
        val representative = deckBursts.entries.firstOrNull { (_, members) ->
            members.any { it.sortKey(scope.order) == anchor }
        }?.key
        representative?.sortKey(scope.order) ?: anchor
    }
    val index = remember(cursorKeys, resolvedAnchor) { SortCursor.nextIndex(cursorKeys, resolvedAnchor) }
    // Never show the first image as an actionable swipe before saved progress loads.
    val current = if (scopeReady && cursorLoaded && scopeGalleryReady && !scopeSaving) deckOptions.getOrNull(index) else null
    val next = if (scopeReady && cursorLoaded && scopeGalleryReady && !scopeSaving) deckOptions.getOrNull(index + 1) else null
    val previous = if (cursorLoaded && current != null && index > 0) deckOptions.getOrNull(index - 1) else null

    var lastReadyGallery by remember(modeKey, cursorAttempt) { mutableStateOf<List<GalleryPhoto>?>(null) }
    var firstReadyCursor by remember(modeKey, cursorAttempt) { mutableStateOf(true) }
    var lastRevealRevision by remember(modeKey, cursorAttempt) { mutableIntStateOf(-1) }

    val currentBurst = deckBursts[current].orEmpty()
    // The route owns the exact comparison across a temporary Review handoff.
    var comparison by groupState::comparison
    val requested = comparison
    val canCompare = activeGroup != null && current != null && options.size > 1 &&
        !isCommitting && scopeGalleryReady
    if (requested != null) {
        val currentMembers = remember(scoped) { scoped.toHashSet() }
        val validReferences = remember(requested, currentMembers) {
            requested.second.filter { it != requested.first && it in currentMembers }
        }
        if (scopeGalleryReady && requested.first in currentMembers && validReferences.isNotEmpty()) {
            SimilarityComparison(
                current = requested.first, references = validReferences,
                isCurrent = { viewModel.isGalleryPhotoCurrent(it, permissionRevision) },
                onClose = groupState::closeComparison, actions = comparisonActions,
                viewState = groupState.comparisonView
            )
            return
        }
        if (scopeGalleryReady) LaunchedEffect(requested) { groupState.closeComparison() }
    }

    val physicalWorking by viewModel.working.collectAsState()
    val canNavigateDeck = scopeReady && cursorLoaded && !cursorFailed &&
        scopeGalleryReady && !scopeSaving && !isCommitting && !physicalWorking
    fun rememberPhoto(item: GalleryPhoto, atEnd: Boolean = false,
                      onSaved: (Boolean) -> Unit = {}): Boolean {
        if (!canNavigateDeck || item !in deckOptions) return false
        if (!viewModel.isGalleryPhotoCurrent(item, permissionRevision)) {
            viewModel.report("Gallery access or photo information changed. Review the photo again.")
            return false
        }
        val previousAnchor = anchor
        val nextCursor = if (atEnd) SortCursor.END else item.sortKey(scope.order)
        localCommitting = true
        anchor = nextCursor
        viewModel.saveProgress(modeKey, item, permissionRevision, scope.order, atEnd) { saved ->
            if (!saved) anchor = previousAnchor
            else if (atEnd) onPreserveTerminal(modeKey)
            localCommitting = false
            onSaved(saved)
        }
        return true
    }

    // First authoritative ready snapshot may reopen a terminal or exhausted
    // missing cursor on a fresh ordinary visit, never on a Review handoff or
    // group. Persist exactly the revealed card so returning cannot resurrect
    // the old END. Later observations reveal only genuinely new eligible cards.
    LaunchedEffect(modeKey, canNavigateDeck, photos, permissionRevision, cursorAttempt) {
        if (!canNavigateDeck) return@LaunchedEffect
        val before = lastReadyGallery
        if (activeGroup != null || index < deckOptions.size || deckOptions.isEmpty()) {
            firstReadyCursor = false
            lastReadyGallery = photos
            return@LaunchedEffect
        }
        val freshEnd = firstReadyCursor && reopenTerminal &&
            SortCursor.reopenedAnchor(resolvedAnchor, ordinary = true, ordered = cursorKeys) == null
        val reveal = if (freshEnd) deckOptions.firstOrNull() else if (before != null && before != photos) {
            val known = before.toHashSet()
            deckOptions.firstOrNull { candidate ->
                candidate !in known || deckBursts[candidate].orEmpty().any { it !in known }
            }
        } else null
        if (reveal == null) {
            firstReadyCursor = false
            lastReadyGallery = photos
            return@LaunchedEffect
        }
        // A superseded permission revision can reject a cursor save. Keep
        // the old authoritative baseline until success; retry only on a new
        // revision, not a tight loop on a failed Room/provider operation.
        if (lastRevealRevision == permissionRevision) return@LaunchedEffect
        lastRevealRevision = permissionRevision
        rememberPhoto(reveal, onSaved = { saved ->
            if (saved) {
                firstReadyCursor = false
                lastReadyGallery = photos
            }
        })
    }

    fun choose(right: Boolean): Boolean {
        if (isCommitting) return false
        val photo = current ?: return false
        if (!viewModel.isGalleryPhotoCurrent(photo, permissionRevision)) {
            viewModel.report("Gallery access or photo information changed. Review the photo again.")
            return false
        }
        val destination = pair?.destinationForSwipe(right)
        if (pair != null && destination != null && FolderRules.sameDirectory(photo.path, destination)) {
            viewModel.report(if (pair.isSingleDestination()) "Photo already belongs to that folder."
                else "Photo already belongs to that folder. Choose the other side.")
            return false
        }
        val members = currentBurst.ifEmpty { listOf(photo) }
        val uris = members.map { it.uri.toString() }.toSet()
        val nextCursor = next?.let { it.sortKey(scope.order) } ?: SortCursor.END
        localCommitting = true
        decisionCommit = true
        localQueued = localQueued + uris
        anchor = nextCursor
        // Room commits every member and the cursor atomically.
        val complete: (Boolean) -> Unit = { saved ->
            if (!saved) {
                localQueued = localQueued - uris
                anchor = photo.sortKey(scope.order)
            } else if (nextCursor == SortCursor.END) onPreserveTerminal(modeKey)
            decisionCommit = false
            localCommitting = false
        }
        if (members.size > 1)
            viewModel.decideBurst(members, destination, pair == null, right, modeKey, nextCursor, permissionRevision, scope.order, complete)
        else viewModel.decide(photo, destination, pair == null, right, modeKey, nextCursor, permissionRevision, scope.order, complete)
        return true
    }

    val pendingTrash = pair == null
    val queues = remember(pair, pending) {
        if (pair == null) listOf(null to pending.count { it.target == "trash" && !it.archivedUnresolved })
        else pair.destinationPaths().map { path ->
            path to pending.count { it.target == "folder" && it.destinationPath == path && !it.archivedUnresolved }
        }
    }
    val pendingCount = queues.sumOf { it.second }
    val undoAvailable = undoEvent != null && undoBelongsToMode(undoEvent.modeKey, baseMode)
    val canUndo = undoAvailable && !isCommitting
    // Preserve the normal appearance across brief decision persistence only;
    // native enabled semantics and all actual input guards remain unchanged.
    val holdChrome = decisionCommit || retiringPhoto != null
    val tonal = MaterialTheme.colorScheme
    val defaultTonal = ButtonDefaults.filledTonalButtonColors()
    val stableTonal = defaultTonal.copy(
        disabledContainerColor = defaultTonal.containerColor,
        disabledContentColor = defaultTonal.contentColor
    )
    val defaultTonalIcon = IconButtonDefaults.filledTonalIconButtonColors()
    val stableTonalIcon = defaultTonalIcon.copy(
        disabledContainerColor = defaultTonalIcon.containerColor,
        disabledContentColor = defaultTonalIcon.contentColor
    )
    val defaultMoreIcon = IconButtonDefaults.iconButtonColors()
    val stableMoreIcon = defaultMoreIcon.copy(
        disabledContainerColor = defaultMoreIcon.containerColor,
        disabledContentColor = defaultMoreIcon.contentColor
    )
    val filterAvailable = !scopeSaving && cursorLoaded
    val sourceAvailable = filterAvailable && scopeGalleryReady
    val groupExitAvailable = !scopeSaving && activeGroup != null
    fun undo(event: DecisionEvent) {
        localCommitting = true
        viewModel.undoLast(event, permissionRevision) { result ->
            if (result == LocalUndoResult.RESTORED || result == LocalUndoResult.CURSOR_UNCHANGED) {
                localQueued = localQueued - undoBatches.getValue(event.decisionBatchId ?: "single:${event.id}").map { it.photoUri }.toSet()
                if (result == LocalUndoResult.RESTORED && event.modeKey == modeKey) {
                    event.previousCursor()?.let { anchor = SortKey(it.anchorCaptureMs, it.anchorId, it.anchorVolume) }
                }
            }
            localCommitting = false
        }
    }
    fun deferCurrent() {
        val photo = current ?: return
        if (isCommitting) return
        val previous = anchor
        val nextCursor = next?.let { it.sortKey(scope.order) } ?: SortCursor.END
        localCommitting = true
        localQueued = localQueued + photo.uri.toString()
        anchor = nextCursor
        viewModel.defer(photo, modeKey, nextCursor, permissionRevision, scope.order) { saved ->
            if (!saved) {
                localQueued = localQueued - photo.uri.toString()
                anchor = previous
            } else if (nextCursor == SortCursor.END) onPreserveTerminal(modeKey)
            localCommitting = false
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .semantics { testTagsAsResourceId = true }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close sorting", tint = MaterialTheme.colorScheme.onSurface)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (pair == null) "Keep / Trash" else pairDisplayName(pair, aliases),
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(when {
                    scopeSaving -> "Saving source filter…"
                    !scopeReady || cursorFailed -> "Saved progress unavailable"
                    scopeGalleryFailed -> "Gallery unavailable"
                    scopeAccessDenied -> "Media access not granted"
                    !scopeGalleryReady || !cursorLoaded -> "Loading media…"
                    else -> (activeGroup?.let { it.kind.label + " · " } ?: "") +
                        "${options.size} remaining · " + Formatter.formatShortFileSize(context, knownBytes) +
                        (if (unknownSizes) " + unknown sizes" else "")
                },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            Box {
                FilledTonalIconButton(enabled = !isCommitting, colors = if (holdChrome) stableTonalIcon else defaultTonalIcon, onClick = {
                    if (pendingTrash) onReview(null, true) else showQueues = true
                }, modifier = Modifier.size(48.dp).testTag("sortPending")) {
                    BadgedBox(badge = {
                        if (pendingCount > 0) Badge { Text(pendingCount.toString()) }
                    }) {
                        Icon(if (pendingTrash) Icons.Default.Delete else Icons.Default.Folder,
                            contentDescription = if (pendingTrash) "Pending trash ($pendingCount)"
                                else "Pending folders ($pendingCount)", tint = MaterialTheme.colorScheme.onSurface)
                    }
                }
                DropdownMenu(expanded = showQueues, onDismissRequest = { showQueues = false }) {
                    queues.forEach { (path, count) ->
                        CompactMenuItem(text = {
                            Column {
                                Text("${path?.let { folderDisplayName(it, aliases) } ?: "Pending trash"} ($count)")
                                if (path != null) Text(path, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }, leadingIcon = { CompactMenuIcon(if (path == null) Icons.Default.Delete else Icons.Default.Folder) },
                            onClick = { showQueues = false; onReview(path, pendingTrash) })
                    }
                    if (!pendingTrash) {
                        val trashCount = pending.count { it.target == "trash" && !it.archivedUnresolved }
                        if (trashCount > 0) CompactMenuItem(text = { Text("Pending trash ($trashCount)") },
                            leadingIcon = { CompactMenuIcon(Icons.Default.Delete) },
                            onClick = { showQueues = false; onReview(null, true) })
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            Box {
                FilledTonalButton(enabled = !isCommitting && filterAvailable,
                    colors = if (holdChrome && filterAvailable) stableTonal else defaultTonal,
                    onClick = { showDates = true },
                    modifier = Modifier.testTag("sortTimeFilter"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(scope.dateFilterLabel(), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = showDates, onDismissRequest = { showDates = false }) {
                    SortRange.entries.forEach { range ->
                        if (startsDateMenuSection(range)) HorizontalDivider()
                        CompactMenuItem(text = { Text(range.label) },
                            leadingIcon = { CompactMenuIcon(dateRangeMenuIcon(range)) },
                            trailingIcon = { CompactMenuCheck(range == scope.range) },
                            onClick = {
                                showDates = false
                                when (range) {
                                    SortRange.CUSTOM -> showCustomPeriod = true
                                    SortRange.SINCE_LAST -> if (!isCommitting && !scopeSaving) {
                                        val requestedScope = Triple(baseMode, storedScope, modeKey)
                                        localCommitting = true
                                        dateReadScope.launch {
                                            val result = try { viewModel.readLastReview(baseMode) }
                                            finally { localCommitting = false }
                                            ensureActive()
                                            if (latestDateScope != requestedScope) return@launch
                                            result.fold(
                                                onSuccess = { last ->
                                                    if (last == null) viewModel.report("No previous review is recorded for this mode.")
                                                    else setScope(scope.copy(range = range, periodStart = last, periodEnd = null))
                                                },
                                                onFailure = { viewModel.report("Could not read review history. Try again.") }
                                            )
                                        }
                                    }
                                    else -> setScope(scope.copy(range = range, periodStart = null, periodEnd = null))
                                }
                            })
                    }
                }
            }
            Box {
                FilledTonalButton(enabled = !isCommitting && filterAvailable,
                    colors = if (holdChrome && filterAvailable) stableTonal else defaultTonal,
                    onClick = { showTypes = true },
                    modifier = Modifier.testTag("sortMediaTypeFilter"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(scope.mediaType.label, style = MaterialTheme.typography.bodyMedium)
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = showTypes, onDismissRequest = { showTypes = false }) {
                    MediaTypeFilter.entries.forEach { type ->
                        CompactMenuItem(text = { Text(type.label) },
                            leadingIcon = { CompactMenuIcon(when (type) {
                                MediaTypeFilter.ALL -> Icons.Default.Collections
                                MediaTypeFilter.PHOTOS -> Icons.Default.Photo
                                MediaTypeFilter.VIDEOS -> Icons.Default.Videocam
                            }) },
                            trailingIcon = { CompactMenuCheck(type == scope.mediaType) },
                            onClick = { showTypes = false; setScope(scope.copy(mediaType = type)) })
                    }
                }
            }
            if (activeGroup != null) {
                TextButton(
                    enabled = canCompare,
                    onClick = {
                        current?.takeIf { viewModel.isGalleryPhotoCurrent(it, permissionRevision) }
                            ?.let { comparison = it to options }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    ),
                    modifier = Modifier.testTag("sortCompare")
                ) { Text(if (canCompare) "Compare A/B" else "Compare (2+ needed)") }
            }
            if (activeGroup != null) FilledTonalButton(
                enabled = !isCommitting && groupExitAvailable,
                colors = if (holdChrome && groupExitAvailable) stableTonal else defaultTonal,
                onClick = { activeGroup = null; groupState.closeComparison(); onGroupChanged(null) },
                modifier = Modifier.testTag("sortClearGroup"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Clear group", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (scope.mediaType == MediaTypeFilter.ALL && !scopeAccessDenied) {
            if (photoAccess != MediaAccess.FULL) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (photoAccess == MediaAccess.DENIED) "Photos not included — access required" else "Selected photos only",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                TextButton(onClick = onGrantPhoto) { Text("Manage") }
            }
            if (videoAccess != MediaAccess.FULL) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (videoAccess == MediaAccess.DENIED) "Videos not included — access required" else "Selected videos only",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                TextButton(onClick = onGrantVideo) { Text("Manage") }
            }
        }
        if (scope.mediaType == MediaTypeFilter.VIDEOS && videoAccess == MediaAccess.LIMITED)
            Text("Only selected videos are visible.", Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (pair?.isSingleDestination() == true) {
                Text("←", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(folderDisplayName(pair.leftPath, aliases), Modifier.weight(1f), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("→", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val left = pair?.leftPath?.let { folderDisplayName(it, aliases) } ?: "Trash"
                val right = pair?.rightPath?.let { folderDisplayName(it, aliases) } ?: "Keep"
                // Reserve direction glyphs outside the ellipsizing names.
                // Short labels keep the original one-line, photo-first chrome.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("←", Modifier.testTag("sortLeftDirection"),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(left, Modifier.weight(1f).testTag("sortLeftDestination"), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(right, Modifier.weight(1f).testTag("sortRightDestination"), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("→", Modifier.testTag("sortRightDirection"),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val shownBurstSize = if (retiringPhoto != null) retiringBurstSize else currentBurst.size
        if (shownBurstSize > 1) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Burst · $shownBurstSize photos", style = MaterialTheme.typography.titleSmall)
                    Text("Swipe sorts all $shownBurstSize", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(enabled = !isCommitting && retiringPhoto == null, onClick = {
                    val group = SimilarityGroup(SimilarityKind.BURST, currentBurst)
                    activeGroup = group
                    onGroupChanged(group.id)
                }, modifier = Modifier.testTag("sortBurstOpen")) { Text("Review individually") }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(PhotoStage).testTag("sortPhotoStage")) {
            // A scope/permission switch cancels the old pointer and bitmap composition.
            key(modeKey, permissionRevision) {
                SwipePhoto(
                    photo = current,
                    nextPhoto = next,
                    leftName = pair?.destinationForSwipe(false)?.let { folderDisplayName(it, aliases) } ?: "Trash",
                    rightName = pair?.destinationForSwipe(true)?.let { folderDisplayName(it, aliases) } ?: "Keep",
                    onLeft = { choose(false) },
                    onRight = { choose(true) },
                    onNext = { next?.let { rememberPhoto(it) } == true },
                    onPrevious = { previous?.let { rememberPhoto(it) } == true },
                    previousPhoto = previous,
                    keepTrashMode = pair == null,
                    onRetiringPhoto = {
                        retiringBurstSize = if (it == null) 0 else deckBursts[it]?.size ?: 0
                        retiringPhoto = it
                    },
                    onInfo = { photo ->
                        if (!isCommitting && viewModel.isGalleryPhotoCurrent(photo, permissionRevision))
                            infoPhoto = photo
                    },
                    modifier = Modifier.fillMaxSize(),
                    emptyContent = {
                        val presentation = sortEmptyPresentation(scoped.size, options.size, counts, scope, activeGroup != null, processedOutsideScope)
                        val ready = scopeReady && cursorLoaded && !cursorFailed && scopeGalleryReady && !scopeSaving
                        Column(Modifier.align(Alignment.Center).padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(when {
                                scopeSaving -> "Saving source filter…"
                                !scopeReady || cursorFailed -> "Unable to read saved sorting progress."
                                scopeAccessDenied -> "Allow access to this media type."
                                scopeGalleryFailed -> "Unable to read gallery."
                                cursorLoaded && scopeGalleryReady -> presentation.message
                                else -> "Loading progress…"
                            }, color = Color.White, textAlign = TextAlign.Center)
                            if (ready) presentation.detail?.let {
                                Text(it, color = Color.White, textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (scopeSaving) {
                                // Await the durable preference write, including after re-entry.
                            } else if (!scopeReady || cursorFailed) {
                                TextButton(onClick = {
                                    if (!scopeReady) storedScope = viewModel.sortScope(baseMode)
                                    else cursorAttempt++
                                }) { Text("Retry progress", color = Color.White) }
                            } else if (scopeAccessDenied) {
                                if (scope.mediaType != MediaTypeFilter.VIDEOS && photoAccess == MediaAccess.DENIED)
                                    TextButton(onClick = onGrantPhoto) { Text("Allow photo access", color = Color.White) }
                                if (scope.mediaType != MediaTypeFilter.PHOTOS && videoAccess == MediaAccess.DENIED)
                                    TextButton(onClick = onGrantVideo) { Text("Allow video access", color = Color.White) }
                            } else if (scopeGalleryFailed) {
                                TextButton(onClick = onRetryGallery) { Text("Retry gallery", color = Color.White) }
                            } else if (ready) {
                                when (presentation.reason) {
                                    SortEmptyReason.CURSOR_END -> TextButton(enabled = !isCommitting,
                                        onClick = { rememberPhoto(deckOptions.first()) }) {
                                        Text(if (scope.order == SortOrder.NEWEST) "Start from newest" else "Start from beginning", color = Color.White)
                                    }
                                    SortEmptyReason.NO_ALBUMS -> TextButton(enabled = !isCommitting,
                                        onClick = { showAlbums = true }) { Text("Choose albums", color = Color.White) }
                                    SortEmptyReason.NO_MATCH -> {
                                        if (scope.range != SortRange.ALL) TextButton(enabled = !isCommitting,
                                            onClick = { setScope(scope.copy(range = SortRange.ALL)) }) {
                                            Text("Clear date filter", color = Color.White)
                                        }
                                        if (scope.folders.isNotEmpty()) TextButton(enabled = !isCommitting,
                                            onClick = { showAlbums = true }) { Text("Choose albums", color = Color.White) }
                                    }
                                    SortEmptyReason.CLASSIFIED -> {
                                        if (presentation.review) TextButton(enabled = !isCommitting,
                                            onClick = { onReview(null, false) }) { Text("Review pending", color = Color.White) }
                                        if (presentation.revisit || presentation.revisitProcessed) TextButton(enabled = !isCommitting,
                                            onClick = { showRevisitMenu = true }) { Text("Revisit media", color = Color.White) }
                                    }
                                    SortEmptyReason.GROUP_EMPTY, SortEmptyReason.WAITING_FOR_DECISION -> Unit
                                }
                            }
                        }
                    }
                )
            }
        }
        // Retirement metadata belongs to the current authorized/ready deck only.
        (retiringPhoto ?: current)?.takeIf {
            scopeReady && cursorLoaded && !cursorFailed && scopeGalleryReady && !scopeSaving
        }?.let { photo ->
            // Reserve the video action height only in the mixed/media filter,
            // so changing media kind cannot resize the gesture viewport.
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                .heightIn(min = if (scope.mediaType == MediaTypeFilter.ALL) 48.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (photo.size > 0L) Formatter.formatShortFileSize(context, photo.size) else "Size unknown",
                    Modifier.weight(1f).padding(vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (photo.kind == MediaKind.VIDEO) {
                    TextButton(enabled = !isCommitting && retiringPhoto == null, onClick = {
                        if (retiringPhoto == null && viewModel.isGalleryPhotoCurrent(photo, permissionRevision)) playingVideo = photo
                    }) { Text("Play video" + (photo.durationMs?.let { " · " + durationLabel(it) } ?: "")) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                enabled = canUndo,
                onClick = {
                    undoEvent?.let { event ->
                        if (event.modeKey == modeKey && event == undoEvents.firstOrNull()) undo(event) else confirmUndo = event
                    }
                },
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    disabledContainerColor = if (holdChrome && undoAvailable) tonal.surfaceContainerHigh else tonal.surfaceContainerLow,
                    disabledContentColor = if (holdChrome && undoAvailable) tonal.onSurface else tonal.onSurface.copy(alpha = 0.38f)
                ),
                modifier = Modifier.size(48.dp)
            ) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo") }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = { showAlbums = true },
                enabled = !isCommitting && sourceAvailable,
                colors = if (holdChrome && sourceAvailable) stableTonal else defaultTonal,
                modifier = Modifier.weight(1f).testTag("sortSourceAlbums"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(sourceLabel, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
            }
            Box {
                IconButton(onClick = { showDecisionMenu = true }, enabled = !isCommitting,
                    modifier = Modifier.testTag("sortOptions"),
                    colors = if (holdChrome) stableMoreIcon else defaultMoreIcon) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Local decisions")
                }
                DropdownMenu(showDecisionMenu || showOrder || showRevisitMenu, onDismissRequest = {
                    showDecisionMenu = false; showOrder = false; showRevisitMenu = false
                }) {
                    when {
                        showOrder -> {
                            SortOrder.entries.forEach { order ->
                                if (order == SortOrder.LARGEST) HorizontalDivider()
                                CompactMenuItem(text = { Text(order.label) },
                                    leadingIcon = { CompactMenuIcon(when (order) {
                                        SortOrder.NEWEST, SortOrder.LARGEST -> Icons.Default.ArrowDownward
                                        SortOrder.OLDEST, SortOrder.SMALLEST -> Icons.Default.ArrowUpward
                                    }) },
                                    trailingIcon = { CompactMenuCheck(scope.order == order) },
                                    onClick = { showOrder = false; setScope(scope.copy(order = order)) })
                            }
                            HorizontalDivider()
                            CompactMenuItem(text = { Text("Back") }, leadingIcon = { CompactMenuIcon(Icons.AutoMirrored.Filled.ArrowBack) }, onClick = { showOrder = false; showDecisionMenu = true })
                        }
                        showRevisitMenu -> {
                            CompactMenuItem(text = { Text("Kept") }, leadingIcon = { CompactMenuIcon(Icons.Default.Check) }, onClick = {
                                showRevisitMenu = false; reviewedAction = "keep"; showReviewed = true
                            })
                            CompactMenuItem(text = { Text("Deferred") }, leadingIcon = { CompactMenuIcon(Icons.Default.AccessTime) }, onClick = {
                                showRevisitMenu = false; reviewedAction = "defer"; showReviewed = true
                            })
                            CompactMenuItem(text = { Text("Processed") }, leadingIcon = { CompactMenuIcon(Icons.Default.Checklist) }, onClick = {
                                showRevisitMenu = false; showProcessed = true
                            })
                            HorizontalDivider()
                            CompactMenuItem(text = { Text("Back") }, leadingIcon = { CompactMenuIcon(Icons.AutoMirrored.Filled.ArrowBack) }, onClick = {
                                showRevisitMenu = false; showDecisionMenu = true
                            })
                        }
                        else -> {
                            if (undoEvent != null && !undoBelongsToMode(undoEvent.modeKey, baseMode)) {
                                CompactMenuItem(text = { Text("Undo previous workflow decision") },
                                    leadingIcon = { CompactMenuIcon(Icons.AutoMirrored.Filled.Undo) },
                                    enabled = !isCommitting,
                                    onClick = { showDecisionMenu = false; confirmUndo = undoEvent })
                            }
                            CompactMenuItem(text = { Text("Sort order · ${scope.order.label}") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.FilterList) },
                                onClick = { showDecisionMenu = false; showOrder = true })
                            CompactMenuItem(text = { Text("Go to start") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.ArrowUpward) },
                                modifier = Modifier.testTag("sortGoToStart").semantics { testTagsAsResourceId = true },
                                enabled = canNavigateDeck && deckOptions.isNotEmpty() && index != 0,
                                onClick = { showDecisionMenu = false; deckOptions.firstOrNull()?.let { rememberPhoto(it) } })
                            CompactMenuItem(text = { Text("Browse album") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.Collections) },
                                modifier = Modifier.testTag("sortBrowseAlbum").semantics { testTagsAsResourceId = true },
                                enabled = canNavigateDeck && deckOptions.isNotEmpty(),
                                onClick = { showDecisionMenu = false; showAlbumJump = true })
                            HorizontalDivider()
                            CompactMenuItem(text = { Text(if (currentBurst.size > 1) "Defer individually in burst review" else "Decide later") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.AccessTime) },
                                enabled = current != null && scopeGalleryReady && currentBurst.size <= 1,
                                onClick = { showDecisionMenu = false; deferCurrent() })
                            CompactMenuItem(text = { Text("Revisit media") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.History) },
                                onClick = { showDecisionMenu = false; showRevisitMenu = true })
                            HorizontalDivider()
                            CompactMenuItem(text = { Text("Session summary") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.Checklist) },
                                onClick = { showDecisionMenu = false; showSummary = true })
                            // Vertical browsing replaces ordinary Skip. Retain the distinct
                            // last-item cursor-end action (no decision, no media change).
                            if (current != null && next == null) CompactMenuItem(text = { Text("Skip to end") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.SkipNext) },
                                modifier = Modifier.testTag("sortSkipToEnd").semantics { testTagsAsResourceId = true },
                                enabled = canNavigateDeck,
                                onClick = { showDecisionMenu = false; current?.let { rememberPhoto(it, atEnd = true) } })
                        }
                    }
                }
            }
        }
        LinearProgressIndicator(
            progress = { classifiedFraction },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                .height(3.dp).testTag("sortProgress").semantics { contentDescription = "Classified share including verified past operations for this scope" },
            color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
        )
    }
    if (showCustomPeriod) {
        val zone = ZoneId.systemDefault()
        CalendarRangeDialog(initial = scope.calendarRange(zone), zone = zone,
            onDismiss = { showCustomPeriod = false },
            onApply = { chosen ->
                val (start, end) = chosen.bounds(zone)
                showCustomPeriod = false
                setScope(scope.copy(range = SortRange.CUSTOM, periodStart = start, periodEnd = end))
            })
    }
    if (showAlbumJump && scopeReady && cursorLoaded && !cursorFailed && !scopeSaving) {
        SortAlbumJumpDialog(deckOptions, current, deckBursts, scope.order, canNavigateDeck,
            ready = scopeGalleryReady, failed = scopeGalleryFailed || scopeAccessDenied,
            isCurrent = { viewModel.isGalleryPhotoCurrent(it, permissionRevision) },
            onJump = { photo -> rememberPhoto(photo, onSaved = { saved -> if (saved) showAlbumJump = false }) },
            onClose = { showAlbumJump = false })
    }
    if (showSummary) AlertDialog(onDismissRequest = { showSummary = false }, title = { Text("Sort session summary") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${scoped.size} in current scope")
            Text("${options.size} unclassified · $currentPending pending")
            Text("$keptCount kept · $deferredCount deferred · $currentProcessed processed in scope")
            if (blockedCount > 0) Text("$blockedCount blocked by unverified pending decisions; inspect Review.")
            Text("$processedCount verified operations linked to this source scope, ${scopeProgress.processedOutsideScope} outside its current media (distinct identities).")
            if (scope.range == SortRange.SINCE_LAST) Text("Added since last review uses MediaStore addition time and the last classification in this sorting mode when the filter was chosen, not capture date. Older unreviewed media remain available under All dates.")
            Text("The bar includes current classifications and prior verified work, counted once. Deferred and blocked media are not complete. Use Revisit media to resume previous decisions.")
        } }, confirmButton = { TextButton(onClick = { showSummary = false; onReview(null, false) }) { Text("Review pending") } },
        dismissButton = { TextButton(onClick = { showSummary = false }) { Text("Done") } })
    confirmUndo?.let { event ->
        val photo = photos.firstOrNull { event.matches(it) }
        AlertDialog(onDismissRequest = { confirmUndo = null },
            title = { Text("Undo last local decision?") },
            text = { Text("${undoWorkflowLabel(event.modeKey, baseMode, pair?.let { pairDisplayName(it, aliases) })} · " +
                (if (event.decisionBatchId != null) "${undoBatches[event.decisionBatchId]?.size ?: 0} photos · grouped decision. " else "${photo?.name ?: "Media unavailable"} · ${event.action}. ") +
                (if (event != undoEvents.firstOrNull()) "Newer unavailable decisions are retained. " else "") +
                "This does not reverse any completed file operation.") },
            confirmButton = { TextButton(enabled = !isCommitting && event == undoEvent,
                onClick = { confirmUndo = null; undo(event) }) { Text("Undo") } },
            dismissButton = { TextButton(onClick = { confirmUndo = null }) { Text("Cancel") } })
    }
    if (showReviewed) {
        val legacy = remember(kept, reviewByUri) { kept.map { it.photoUri }.toSet() - reviewByUri.keys }
        val entries = remember(photos, reviewByUri, legacy, savedPendingUris, reviewedAction) {
            photos.filter { photo ->
                val uri = photo.uri.toString()
                val review = reviewByUri[uri]
                uri !in savedPendingUris &&
                    (review?.let { it.matches(photo) && it.action == reviewedAction } == true ||
                        (reviewedAction == "keep" && uri in legacy))
            }
        }
        AlertDialog(onDismissRequest = { if (!isCommitting) showReviewed = false },
            title = { Text(if (reviewedAction == "defer") "Deferred media" else "Kept media") },
            text = {
                if (entries.isEmpty()) Text(if (reviewedAction == "defer") "No accessible deferred media." else "No accessible kept media.")
                else androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(entries.size, key = { entries[it].uri.toString() }) { index ->
                        val photo = entries[index]
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            GalleryImage(photo.uri, Modifier.size(54.dp), 128, ContentScale.Crop, photo)
                            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                Text(photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(reviewByUri[photo.uri.toString()]?.action ?: "Legacy Keep · identity unverified",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(enabled = !isCommitting, onClick = {
                                localCommitting = true
                                viewModel.revisit(photo, permissionRevision) { saved ->
                                    if (saved) {
                                        localQueued = localQueued - photo.uri.toString()
                                        showReviewed = false
                                        if (photo in datedSources && scope.containsFolder(photo.volume, photo.path) &&
                                            (groupPhotos == null || photo in groupPhotos)) {
                                            viewModel.saveProgress(modeKey, photo, permissionRevision, scope.order) { positioned ->
                                                if (positioned) anchor = photo.sortKey(scope.order)
                                                localCommitting = false
                                            }
                                        } else localCommitting = false
                                    } else localCommitting = false
                                }
                            }) { Text("Revisit") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showReviewed = false }, enabled = !isCommitting) { Text("Done") } })
    }
    if (showProcessed) {
        val entries = remember(scoped, processedUris, pendingUris, reviewedUris) {
            scoped.filter { photo -> val uri = photo.uri.toString()
                uri in processedUris && uri !in pendingUris && uri !in reviewedUris }
        }
        AlertDialog(onDismissRequest = { if (!isCommitting) showProcessed = false },
            title = { Text("Revisit processed media") },
            text = {
                if (entries.isEmpty()) Text("No accessible processed media in this scope. Change the source filters to revisit other photos.")
                else androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(entries.size, key = { entries[it].uri.toString() }) { index ->
                        val photo = entries[index]
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            GalleryImage(photo.uri, Modifier.size(54.dp), 128, ContentScale.Crop, photo)
                            Text(photo.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            TextButton(enabled = !isCommitting && scopeGalleryReady, onClick = {
                                localCommitting = true
                                viewModel.revisitProcessed(photo, baseMode, permissionRevision) { saved ->
                                    if (saved) {
                                        showProcessed = false
                                        viewModel.saveProgress(modeKey, photo, permissionRevision, scope.order) { positioned ->
                                            if (positioned) anchor = photo.sortKey(scope.order)
                                            localCommitting = false
                                        }
                                    } else localCommitting = false
                                }
                            }) { Text("Revisit") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showProcessed = false }, enabled = !isCommitting) { Text("Done") } })
    }
    if (showAlbums) {
        val alternateAlbums = remember(visibleSources, remaining, scope.includeSubfolders) {
            sourceAlbums(visibleSources, remaining, !scope.includeSubfolders)
        }
        SourceAlbumSheet(if (scope.includeSubfolders) alternateAlbums else albums,
            scope.folders, remaining.size, scopeGalleryReady,
            galleryFailed = scopeGalleryFailed, onRetryGallery = onRetryGallery, aliases = aliases,
            allLabel = scope.mediaType.allSourcesLabel,
            noAlbumsSelected = scope.noAlbumsSelected,
            includeSubfolders = scope.includeSubfolders,
            albumsWithSubfolders = if (scope.includeSubfolders) albums else alternateAlbums,
            allExcept = scope.allExcept,
            onApply = { folders, none, subfolders, allExcept ->
                setScope(scope.copy(folders = folders, noAlbumsSelected = none, includeSubfolders = subfolders, allExcept = allExcept))
                showAlbums = false
            }, onDismiss = { showAlbums = false })
    }
    // Temporary permission refresh must not discard the exact read-only route.
    // Once the authoritative cursor/snapshot resolves, close obsolete identities.
    val previewReady = scopeGalleryReady && scopeReady && cursorLoaded && !scopeSaving
    LaunchedEffect(current, previewReady, scopeAccessDenied) {
        if (scopeAccessDenied || previewReady && playingVideo != current) playingVideo = null
        if (scopeAccessDenied || previewReady && infoPhoto != current) infoPhoto = null
    }
    playingVideo?.takeIf { previewReady && it == current && viewModel.isGalleryPhotoCurrent(it, permissionRevision) }?.let { video ->
        VideoPlaybackDialog(video, videoSession) { playingVideo = null }
    }
    infoPhoto?.takeIf { previewReady && it == current && viewModel.isGalleryPhotoCurrent(it, permissionRevision) }?.let { photo ->
        PhotoInfoSheet(photo, infoSession,
            onQueueTrash = if (photo.kind != MediaKind.VIDEO && canNavigateDeck && retiringPhoto == null) {
                {
                    if (canNavigateDeck && !localCommitting && !viewModel.repairUiBusy && infoPhoto == photo &&
                        current == photo && viewModel.isGalleryPhotoCurrent(photo, permissionRevision)) {
                        val uri = photo.uri.toString()
                        // Unlike a directional burst swipe, this action classifies only the
                        // inspected record. Recompute its successor without skipping burst siblings.
                        if (photo in options) {
                            val nextPhoto = nextAfterInspectedPhoto(options, foldedMembers, currentBurst, photo)
                            val nextCursor = nextPhoto?.sortKey(scope.order) ?: SortCursor.END
                            localCommitting = true
                            decisionCommit = true
                            infoPhoto = null
                            localQueued = localQueued + uri
                            anchor = nextCursor
                            viewModel.localAction(photo, "trash", null, permissionRevision, modeKey,
                                com.marios.swipephotocleaner.data.SortProgress(modeKey, nextCursor.captureMs,
                                    nextCursor.id, nextCursor.volume), scope.order) { saved ->
                                if (!saved) {
                                    localQueued = localQueued - uri
                                    anchor = photo.sortKey(scope.order)
                                } else if (nextCursor == SortCursor.END) onPreserveTerminal(modeKey)
                                decisionCommit = false
                                localCommitting = false
                            }
                        } else viewModel.report("Gallery access or photo information changed. Review the photo again.")
                    }
                }
            } else null, onClose = { infoPhoto = null })
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReviewScreen(
    path: String?,
    isTrash: Boolean,
    pending: List<PendingDecision>,
    photos: List<GalleryPhoto>,
    selectionMode: Boolean,
    selected: Set<String>,
    initialScroll: Int,
    initialScrollOffset: Int,
    onToggleMode: () -> Unit,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onSetSelection: (Set<String>) -> Unit,
    onPreview: (String, Int, Int) -> Unit,
    onChangeDestination: (List<PendingDecision>, String) -> Unit,
    onRemove: (List<PendingDecision>) -> Unit,
    onExecute: (Set<String>) -> Unit,
    onBack: () -> Unit,
    busy: Boolean = false,
    batchReceipt: BatchReceipt? = null,
    onDismissBatchReceipt: (String) -> Unit = {},
    aliases: Map<String, String> = emptyMap(),
    filter: ReviewFilter = ReviewFilter(),
    visibleQueue: List<PendingDecision>? = null,
    onFilter: (ReviewFilter) -> Unit = {},
    onQueueTrash: (List<PendingDecision>) -> Unit = {},
    onKeep: (List<PendingDecision>) -> Unit = {},
    canExecute: (PendingDecision) -> Boolean = { true },
    onScrollChanged: (Int, Int) -> Unit = { _, _ -> },
    onRetryVerification: () -> Unit = {},
    onArchiveUnresolved: (List<PendingDecision>) -> Unit = {},
    unavailableRows: List<PendingDecision> = emptyList(),
    assessments: Map<String, ReviewAssessment> = emptyMap(),
    onManageReviewAccess: () -> Unit = {},
    showUnavailable: Boolean = false,
    onToggleUnavailable: () -> Unit = {},
    eligibleSelection: Set<String>? = null,
    checkingAvailability: Boolean = false,
    availabilityCheckFailed: Boolean = false,
    onRemoveUnavailable: (List<PendingDecision>) -> Unit = {},
    runningReceiptMatchesQueue: Boolean = true,
    physicalRepairBlocked: Boolean = false,
    canStopMove: Boolean = false,
    moveStopRequested: Boolean = false,
    onStopMove: (String) -> Unit = {}
) {
    val queueContext = reviewQueueContext(path, isTrash, filter, aliases)
    // The matching running receipt is an aggregate display, never authority.
    // Do not compose mutable thumbnails, selection controls, or provisional
    // missing/locked warnings while Android/provider verification is in flight.
    // Back remains available and terminal receipts restore the live queue.
    if (batchReceipt?.status == "running" && runningReceiptMatchesQueue) {
        Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            Header(queueContext.title, onBack, subtitle = queueContext.path)
            ReviewBatchProgress(batchReceipt, Modifier.weight(1f).fillMaxWidth(),
                canStopMove, moveStopRequested, onStopMove)
        }
        return
    }
    val wholeQueue = remember(pending, isTrash, path) { reviewQueue(pending, path, isTrash) }
    val matchedQueue = remember(wholeQueue, filter) { filter.apply(wholeQueue) }
    val targetQueue = remember(wholeQueue, filter.target, filter.destination, filter.state) {
        ReviewFilter(target = filter.target, destination = filter.destination,
            state = if (filter.state == "quarantined") "quarantined" else "all").apply(wholeQueue)
    }
    val queue = visibleQueue ?: matchedQueue
    val counts = remember(targetQueue, matchedQueue, assessments, queue, unavailableRows) {
        val statuses = if (assessments.isNotEmpty()) assessments.values.map { it.availability }
            else matchedQueue.map {
                when {
                    it.operationLocked -> ReviewAvailability.LOCKED
                    it in unavailableRows -> ReviewAvailability.UNAVAILABLE
                    else -> ReviewAvailability.READY
                }
            }
        reviewCounts(targetQueue.size, statuses, queue.size)
    }
    val unavailableReasons = unavailableRows.mapNotNull { assessments[it.photoUri]?.reason }.toSet()
    val allQueues = path == null && !isTrash
    val destinationGroups = remember(wholeQueue, filter) { reviewDestinationGroups(wholeQueue, filter) }
    var showDestinations by remember { mutableStateOf(false) }
    fun groupName(group: ReviewDestinationGroup): String = when {
        group.target == "trash" -> "Trash"
        group.destination != null -> folderDisplayName(group.destination, aliases)
        group.target == "folder" -> "All moves"
        else -> "All pending"
    }
    val currentGroup = destinationGroups.first { it.selectedBy(filter) }
    val context = LocalContext.current
    val selectedRows = remember(queue, selected) { queue.filter { it.photoUri in selected } }
    val selectedBytes = selectedRows.sumOf { (it.sourceSize ?: 0L).coerceAtLeast(0L) }
    val selectedUnknown = selectedRows.any { it.sourceSize == null || it.sourceSize <= 0L }
    var showFilters by remember { mutableStateOf(false) }
    var confirmTrashQueue by remember { mutableStateOf<List<PendingDecision>?>(null) }
    var confirmKeep by remember { mutableStateOf<List<PendingDecision>?>(null) }
    var confirmRemove by remember { mutableStateOf<List<PendingDecision>?>(null) }
    var confirmUnavailable by remember { mutableStateOf<List<PendingDecision>?>(null) }
    var unavailableDetails by remember { mutableStateOf<PendingDecision?>(null) }
    val includesVideo = remember(targetQueue) { targetQueue.any { mediaKindForUri(Uri.parse(it.photoUri)) == MediaKind.VIDEO } }
    // Empty queues must render browse state immediately, even before the root's
    // asynchronous selection reconciliation effect has run.
    val showSelection = selectionMode && queue.isNotEmpty()
    var pressedUri by remember(queue) { mutableStateOf<String?>(null) }
    val selectableUris = eligibleSelection ?: remember(queue) {
        queue.filter { !it.operationLocked }.map { it.photoUri }.toSet()
    }
    val allSelected = selectableUris.isNotEmpty() && selected.containsAll(selectableUris)
    val photosByUri = remember(photos) { photos.associateBy { it.uri.toString() } }
    val selectedVerified = selectedRows.isNotEmpty() && selectedRows.all { pendingPhoto(it, photosByUri) != null }
    val selectedBlocked = selectedRows.any { !canExecute(it) }
    var overflow by remember { mutableStateOf(false) }
    var changeDestination by remember { mutableStateOf(false) }
    var changeFolderPicker by remember { mutableStateOf(false) }
    var destinationRows by remember { mutableStateOf<List<PendingDecision>>(emptyList()) }
    var destinationText by rememberSaveable { mutableStateOf("") }
    var showingErrors by remember { mutableStateOf(false) }
    val problemEntries = remember(queue) { queue.filter { it.operationLocked || !it.errorMessage.isNullOrBlank() } }
    val archivedCount = wholeQueue.count { it.archivedUnresolved }
    var confirmArchive by remember { mutableStateOf<List<PendingDecision>?>(null) }
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = initialScroll,
        initialFirstVisibleItemScrollOffset = initialScrollOffset
    )

    val latestScroll by rememberUpdatedState(onScrollChanged)
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .collect { (index, offset) -> latestScroll(index, offset) }
    }
    var previousFilter by remember { mutableStateOf(filter) }
    LaunchedEffect(filter) {
        if (previousFilter != filter) {
            previousFilter = filter
            if (queue.isNotEmpty()) gridState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Header(queueContext.title, onBack, subtitle = queueContext.path)
            }
            TextButton(
                onClick = onToggleMode,
                enabled = showSelection || selectableUris.isNotEmpty(),
                modifier = Modifier.testTag("reviewSelectionToggle")
            ) {
                Text(if (showSelection) "Done" else "Select")
            }
        }
        // Keep the review grid dominant at compact heights. Search and all
        // filters share one explicit editor; editing never clears a live
        // selection until the user applies a changed filter.
        val reviewCountsContent: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Text(if (filter.state == "quarantined") "${counts.total} archived unresolved" else if (includesVideo) {
                    if (counts.total == 1) "1 pending item" else "${counts.total} pending items"
                } else if (counts.total == 1) "1 pending photo" else "${counts.total} pending photos",
                    Modifier.testTag("reviewTotalCount"))
                if (filter != ReviewFilter()) Text("${counts.matching} of ${counts.total} match filters",
                    style = MaterialTheme.typography.labelMedium)
                if (counts.ready != counts.matching || counts.visible != counts.matching)
                    Text("${counts.ready} ready · ${counts.visible} shown" +
                        (if (counts.checking > 0) " · ${counts.checking} checking" else "") +
                        (if (counts.locked > 0) " · ${counts.locked} locked" else ""),
                        Modifier.testTag("reviewReadyCount"), style = MaterialTheme.typography.labelMedium)
                if (showSelection) {
                    if (selectedRows.isEmpty() && selectableUris.isNotEmpty()) Text(
                        "Hold and drag to select a range.", style = MaterialTheme.typography.bodySmall)
                    if (selectedRows.map { it.target to it.destinationPath }.distinct().size > 1)
                        Text("Choose one destination or Trash for execution.", style = MaterialTheme.typography.bodySmall)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${selectedRows.size} selected", Modifier.testTag("reviewSelectionCount"),
                            style = MaterialTheme.typography.labelMedium)
                        Text("Selected size: " + Formatter.formatShortFileSize(context, selectedBytes) +
                            if (selectedUnknown) " + unknown size" else "",
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        val reviewFiltersAction: @Composable () -> Unit = {
            val filtersActive = filter.copy(target = "all", destination = null) != ReviewFilter()
            TextButton(onClick = { showFilters = true },
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (filtersActive) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    contentColor = if (filtersActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("reviewFilters").semantics {
                    contentDescription = "Filters"
                    stateDescription = if (filtersActive) "Filters on" else "No filters applied"
                }) {
                Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Filters")
            }
        }
        if (allQueues) {
            // Long destination names must not squeeze the summary into a
            // few characters per line. Reserve a full-width summary and
            // bound the group action beside Filters on a separate row.
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                reviewCountsContent(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        CompactScopeButton("${groupName(currentGroup)} (${currentGroup.count})",
                            onClick = { showDestinations = true }, enabled = !busy,
                            modifier = Modifier.testTag("reviewDestinationGroup"), icon = Icons.Default.Folder)
                        DropdownMenu(expanded = showDestinations, onDismissRequest = { showDestinations = false },
                            modifier = Modifier.heightIn(max = 440.dp).testTag("reviewDestinationMenu")
                                .semantics { testTagsAsResourceId = true }) {
                            destinationGroups.forEach { group ->
                                CompactMenuItem(text = {
                                    Column {
                                        Text("${groupName(group)} (${group.count})")
                                        group.destination?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                                    }
                                }, trailingIcon = { CompactMenuCheck(group.selectedBy(filter)) },
                                    modifier = Modifier.testTag("reviewDestination:${group.target}:${group.destination.orEmpty()}")
                                        .semantics { testTagsAsResourceId = true },
                                    onClick = {
                                        showDestinations = false
                                        if (!busy && !group.selectedBy(filter)) onFilter(group.applyTo(filter))
                                    })
                            }
                        }
                    }
                    reviewFiltersAction()
                }
            }
        } else Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            reviewCountsContent(Modifier.weight(1f))
            reviewFiltersAction()
        }
        BatchStatusStrip(batchReceipt, onDismissBatchReceipt, otherRunning = !runningReceiptMatchesQueue,
            canStopMove = canStopMove, moveStopRequested = moveStopRequested, onStopMove = onStopMove)
        if (unavailableRows.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${unavailableRows.size} unavailable " + if (unavailableRows.size == 1) "entry" else "entries",
                    Modifier.align(Alignment.CenterVertically).testTag("reviewUnavailableCount"),
                    style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onToggleUnavailable, enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reviewToggleUnavailable").semantics {
                        stateDescription = if (showUnavailable) "Expanded" else "Collapsed"
                    }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (showUnavailable) "Hide unavailable" else "Show unavailable")
                }
                TextButton(onClick = { confirmUnavailable = unavailableRows }, enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reviewRemoveUnavailable"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Remove unavailable") }
            }
            if (unavailableReasons.isNotEmpty()) {
                Text(unavailableReasons.joinToString(" · ") { it.label },
                    Modifier.padding(horizontal = 16.dp).testTag("reviewUnavailableReasons"),
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                    if (unavailableReasons.any { it.manageAccess })
                        TextButton(onClick = onManageReviewAccess, enabled = !busy,
                            modifier = Modifier.testTag("reviewManageAccess")) { Text("Manage access") }
                    TextButton(onClick = onRetryVerification, enabled = !busy,
                        modifier = Modifier.testTag("reviewRefreshUnavailable")) { Text("Refresh") }
                }
            }
        }
        if (checkingAvailability) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (availabilityCheckFailed) "Some media could not be verified. No decisions were removed."
                    else "Checking media access. Only verified entries can be selected.",
                    Modifier.weight(1f).testTag("reviewAvailabilityStatus"), style = MaterialTheme.typography.bodySmall)
                if (availabilityCheckFailed) TextButton(onClick = onRetryVerification, enabled = !busy) { Text("Retry") }
            }
        }
        if (showSelection && selectedBlocked) Text(
            "Some selected items are unavailable or lack required access. Deselect them, restore access, or undo and requeue changed items separately.",
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("reviewBlockedSelection"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (archivedCount > 0 || filter.state == "quarantined") Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (filter.state == "quarantined") "Archived records protect media until verifiable."
                else "$archivedCount archived unresolved", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { onFilter(ReviewFilter(state = if (filter.state == "quarantined") "all" else "quarantined")) }) {
                Text(if (filter.state == "quarantined") "Pending" else "Inspect")
            }
        }
        if (problemEntries.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (problemEntries.size == 1) "1 needs attention"
                    else "${problemEntries.size} need attention", Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { showingErrors = true }) { Text("Details") }
            }
        }
        if (queue.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (checkingAvailability) "Waiting for media verification"
                    else if (unavailableRows.isNotEmpty()) "No available pending media"
                    else if (wholeQueue.isNotEmpty()) "No pending media match these filters" else "No pending photos",
                    Modifier.testTag("reviewEmptyState"))
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(reviewGridColumnCount(with(LocalDensity.current) {
                    LocalWindowInfo.current.containerSize.width.toDp().value.toInt()
                })),
                state = gridState,
                modifier = Modifier.weight(1f).testTag("reviewGrid").reviewGridGestures(
                    gridState, queue.map { it.photoUri }, selectableUris, selected,
                    onTap = { uri ->
                        val unavailable = unavailableRows.firstOrNull { it.photoUri == uri }
                        if (unavailable != null) unavailableDetails = unavailable
                        else if (showSelection) onToggle(uri)
                        else onPreview(uri, gridState.firstVisibleItemIndex,
                            gridState.firstVisibleItemScrollOffset)
                    },
                    onIneligible = onToggle,
                    onSelection = onSetSelection,
                    onPressed = { pressedUri = it }
                ),
                contentPadding = PaddingValues(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                items(queue, key = { it.photoUri }) { item ->
                    val reason = assessments[item.photoUri]?.reason
                    val photo = if (reason == null) pendingPhoto(item, photosByUri) else null
                    val isSelected = item.photoUri in selected
                    Box(
                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .testTag("reviewTile:${item.photoUri}")
                            .semantics {
                                // Expose selection on the actionable tile itself. The
                                // badge is decorative and its child node may be pruned.
                                if (showSelection && item.photoUri in selectableUris) {
                                    this.selected = isSelected
                                }
                                onClick {
                                    if (item in unavailableRows) unavailableDetails = item
                                    else if (showSelection) onToggle(item.photoUri)
                                    else onPreview(item.photoUri, gridState.firstVisibleItemIndex,
                                        gridState.firstVisibleItemScrollOffset)
                                    true
                                }
                                onLongClick(label = "Select photo") {
                                    onToggle(item.photoUri)
                                    true
                                }
                            }
                    ) {
                        if (photo != null) {
                            GalleryImage(photo.uri, Modifier.fillMaxSize(), 260, ContentScale.Crop, photo)
                            if (photo.kind == MediaKind.VIDEO) Surface(
                                Modifier.align(Alignment.TopStart).padding(6.dp),
                                shape = RoundedCornerShape(6.dp), color = Color.Black.copy(alpha = .72f)
                            ) {
                                Text(photo.durationMs?.let { "Video " + durationLabel(it) } ?: "Video",
                                    Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall, color = Color.White)
                            }
                        } else {
                            Column(Modifier.align(Alignment.Center).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(item.originalName, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
                                Text("Unavailable", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall)
                                reason?.let { Text(it.label, maxLines = 2,
                                    style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                        if (pressedUri == item.photoUri)
                            Box(Modifier.matchParentSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = .15f))
                                .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)))
                        if (showSelection && item.photoUri in selectableUris) {
                            if (isSelected) Box(Modifier.matchParentSize().border(
                                2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)))
                            // An unavailable item may still be selected for safe queue
                            // removal, but never shows an ordinary unselected marker.
                            if (isSelected || photo != null) Box(
                                Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                                    .background(if (isSelected) MaterialTheme.colorScheme.primary
                                        else Color.Black.copy(alpha = .72f), CircleShape)
                                    .border(2.dp, if (isSelected) MaterialTheme.colorScheme.onPrimary
                                        else Color.White, CircleShape), contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) Icon(Icons.Default.Check,
                                    contentDescription = "Selected", tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(16.dp).testTag("reviewSelectedBadge:${item.photoUri}"))
                            }
                        }
                        if (allQueues) {
                            val trash = item.target == "trash"
                            Surface(Modifier.align(Alignment.BottomEnd).padding(3.dp),
                                shape = RoundedCornerShape(5.dp),
                                color = if (trash) MaterialTheme.colorScheme.errorContainer else Color.Black.copy(alpha = .78f),
                                contentColor = if (trash) MaterialTheme.colorScheme.onErrorContainer else Color.White) {
                                Text(if (trash) "Trash" else item.destinationPath?.let { folderDisplayName(it, aliases) } ?: "Folder unavailable",
                                    Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        val stateLabel = when (item.operationState) {
                            "pending" -> null
                            "in_flight" -> "Awaiting verification"
                            "quarantined" -> "Archived unresolved"
                            "failed" -> "Needs review"
                            else -> "Check status"
                        }
                        if (stateLabel != null) {
                            Text(stateLabel, Modifier.align(if (allQueues) Alignment.TopStart else Alignment.BottomStart)
                                .background(Color.Black.copy(alpha = 0.78f)).padding(3.dp),
                                color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (showSelection) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val anySelected = selected.any { it in selectableUris }
                    // A stable native tri-state checkbox reflects none, partial
                    // and all without changing its accessibility identity or
                    // relying on a dynamically replaced content description.
                    TriStateCheckbox(
                        state = when {
                            allSelected -> ToggleableState.On
                            anySelected -> ToggleableState.Indeterminate
                            else -> ToggleableState.Off
                        },
                        onClick = onSelectAll,
                        enabled = selectableUris.isNotEmpty(),
                        modifier = Modifier.testTag("reviewSelectAll").semantics {
                            testTagsAsResourceId = true
                            contentDescription = "Select all"
                            stateDescription = when {
                                allSelected -> "All selected"
                                anySelected -> "Partially selected"
                                else -> "None selected"
                            }
                        }
                    )
                    Box {
                        FilledTonalIconButton(onClick = { overflow = true }, enabled = !busy,
                            modifier = Modifier.testTag("reviewMoreActions")) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More selection actions")
                        }
                        DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                            CompactMenuItem(text = { Text("Change destination") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.Folder) },
                                onClick = { overflow = false; destinationRows = selectedRows; changeDestination = true },
                                enabled = !busy && selectedVerified)
                            if (!isTrash) CompactMenuItem(text = { Text("Queue for trash") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.Delete) },
                                onClick = { overflow = false; confirmTrashQueue = selectedRows },
                                enabled = !busy && selectedVerified)
                            CompactMenuItem(text = { Text("Keep selected") },
                                leadingIcon = { CompactMenuIcon(Icons.Default.Check) },
                                modifier = Modifier.testTag("reviewKeepDecision").semantics { testTagsAsResourceId = true },
                                onClick = { overflow = false; confirmKeep = selectedRows },
                                enabled = !busy && selectedVerified)
                            HorizontalDivider()
                            CompactMenuItem(text = { Text("Undo decision") },
                                leadingIcon = { CompactMenuIcon(Icons.AutoMirrored.Filled.Undo) },
                                modifier = Modifier.testTag("reviewUndoDecision").semantics { testTagsAsResourceId = true },
                                onClick = { overflow = false; if (selectedRows.size > 1) confirmRemove = selectedRows else onRemove(selectedRows) },
                                enabled = !busy && selected.isNotEmpty())
                        }
                    }
                    val oneQueue = selectedRows.map { it.target to it.destinationPath }.distinct().size == 1
                    val action = reviewExecutionPresentation(isTrash, allQueues,
                        selectedRows.map { it.target }, queue.map { it.target }, oneQueue)
                    val executesTrash = action.trash
                    val executeLabel = action.label
                    Button(enabled = !busy && !physicalRepairBlocked && selectedRows.isNotEmpty() &&
                        oneQueue && !selectedBlocked, onClick = { onExecute(selectedRows.map { it.photoUri }.toSet()) },
                        colors = if (executesTrash) ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ) else ButtonDefaults.buttonColors(),
                        modifier = Modifier.weight(1f)
                            // Keep the Material Button's normal merged semantics.
                            // Native accessibility may expose its Text as a child.
                            .testTag("reviewExecute:${if (executesTrash) "trash" else "move"}"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(if (executesTrash) Icons.Default.Delete else Icons.Default.Folder,
                            contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(executeLabel)
                    }
                }
            }
        }
    }
    unavailableDetails?.let { row ->
        val reason = assessments[row.photoUri]?.reason
        val stillUnavailable = row in unavailableRows && !row.operationLocked
        AlertDialog(onDismissRequest = { unavailableDetails = null },
            title = { Text(row.originalName) },
            text = { Text(if (!stillUnavailable) "Entry status changed. Review the current list."
                else reason?.guidance ?: "Refresh or restore access before deciding whether to remove this local entry.") },
            confirmButton = { TextButton(enabled = !busy && stillUnavailable, onClick = {
                unavailableDetails = null
                if (reason?.manageAccess == true) onManageReviewAccess() else onRetryVerification()
            }) { Text(if (reason?.manageAccess == true) "Manage access" else "Refresh") } },
            dismissButton = { Row {
                TextButton(onClick = { unavailableDetails = null }) { Text("Close") }
                TextButton(enabled = !busy && stillUnavailable, onClick = {
                    unavailableDetails = null; confirmUnavailable = listOf(row)
                }) { Text("Remove entry") }
            } })
    }
    confirmUnavailable?.let { rows ->
        val currentUnavailable = remember(unavailableRows) { unavailableRows.toHashSet() }
        val stillUnavailable = rows.isNotEmpty() && rows.all { it in currentUnavailable && !it.operationLocked }
        AlertDialog(onDismissRequest = { confirmUnavailable = null },
            title = { Text("Remove ${rows.size} unavailable entries?") },
            text = { Text("Remove these pending decisions and their active decision records from SwipePhotoCleaner only. Files may be missing, changed or inaccessible; this is not proof of deletion. No files are deleted. Review accessible media again to requeue it. Other pending decisions and selections are unchanged.") },
            confirmButton = { TextButton(enabled = !busy && stillUnavailable,
                modifier = Modifier.testTag("reviewRemoveUnavailableConfirm").semantics { testTagsAsResourceId = true },
                onClick = { confirmUnavailable = null; onRemoveUnavailable(rows) }) { Text("Remove entries") } },
            dismissButton = { TextButton(onClick = { confirmUnavailable = null }) { Text("Cancel") } })
    }
    confirmRemove?.let { rows ->
        AlertDialog(onDismissRequest = { confirmRemove = null }, title = { Text("Undo ${rows.size} decisions?") },
            text = { Text("Cancel these pending decisions. A verified previous Keep is restored; eligible media can be reviewed again. No files are changed.") },
            confirmButton = { TextButton(enabled = !busy && rows.all { it in queue && it.photoUri in selected },
                modifier = Modifier.testTag("reviewUndoConfirm").semantics { testTagsAsResourceId = true },
                onClick = { confirmRemove = null; onRemove(rows) }) { Text("Undo decisions") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } })
    }
    fun previousDecisions(rows: List<PendingDecision>): String =
        rows.groupingBy { if (it.target == "trash") "Trash" else it.destinationPath ?: "Unknown folder" }
            .eachCount().entries.take(6).joinToString("; ") { "${it.value} → ${it.key}" } +
            (if (rows.map { it.target to it.destinationPath }.distinct().size > 6) "; more destinations" else "")
    fun stillSelected(rows: List<PendingDecision>) =
        rows.isNotEmpty() && selectedVerified && rows.toSet() == selectedRows.toSet() && rows.all { !it.operationLocked }
    confirmKeep?.let { rows -> AlertDialog(onDismissRequest = { confirmKeep = null },
        title = { Text("Keep selected media?") },
        text = { Text("${rows.size} items. Previous: " + previousDecisions(rows) + ". Remove these items from pending and mark them kept. No files change.") },
        confirmButton = { TextButton(enabled = !busy && stillSelected(rows),
            modifier = Modifier.testTag("reviewKeepConfirm").semantics { testTagsAsResourceId = true },
            onClick = { confirmKeep = null; onKeep(rows) }) { Text("Keep") } },
        dismissButton = { TextButton(onClick = { confirmKeep = null }) { Text("Cancel") } }) }
    confirmTrashQueue?.let { rows -> AlertDialog(onDismissRequest = { confirmTrashQueue = null },
        title = { Text("Queue selected media for trash?") },
        text = { Text("${rows.size} items. Previous: " + previousDecisions(rows) + ". This changes local decisions only. Android consent is still required before any file is moved.") },
        confirmButton = { TextButton(enabled = !busy && stillSelected(rows),
            onClick = { confirmTrashQueue = null; onQueueTrash(rows) }) { Text("Queue trash") } },
        dismissButton = { TextButton(onClick = { confirmTrashQueue = null }) { Text("Cancel") } }) }
    if (showFilters) {
        var draft by remember(filter) { mutableStateOf(filter) }
        var expandedSection by remember(filter) { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { showFilters = false }, title = { Text("Pending filters") },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(draft.query, { draft = draft.copy(query = it) },
                        singleLine = true, label = { Text("Search pending") },
                        modifier = Modifier.fillMaxWidth().testTag("reviewSearch"))
                    TextButton(onClick = { draft = ReviewFilter(); expandedSection = null }) { Text("Reset filters") }
                    @Composable fun options(title: String, values: List<Pair<String, String>>, current: String, choose: (String) -> Unit) {
                        val expanded = expandedSection == title
                        TextButton(onClick = { expandedSection = if (expanded) null else title },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .testTag("reviewFilterSection:$title").semantics {
                                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                                }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(title, style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface)
                                Text(values.firstOrNull { it.first == current }?.second ?: current,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        if (expanded) Column(Modifier.selectableGroup()) {
                            values.forEach { (key, label) ->
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("reviewFilterOption:$title:$key")
                                    .selectable(selected = current == key, role = Role.RadioButton, onClick = {
                                        choose(key); expandedSection = null
                                    }).padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    RadioButton(selected = current == key, onClick = null)
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    if (allQueues) {
                        options("Queue", listOf("all" to "All", "folder" to "Folders", "trash" to "Trash"), draft.target) {
                            draft = draft.copy(target = it, destination = null)
                        }
                        if (draft.target != "trash") {
                            val destinations = wholeQueue.mapNotNull { it.destinationPath }.distinct().sorted()
                            val choices = listOf("" to "Any destination") + destinations.map {
                                it to (folderDisplayName(it, aliases) + " · " + it)
                            }
                            options("Destination", choices, draft.destination.orEmpty()) {
                                draft = draft.copy(destination = it.takeIf(String::isNotEmpty))
                            }
                        }
                    }
                    options("Media", listOf("all" to "All media", "photo" to "Photos", "video" to "Videos"), draft.media) { draft = draft.copy(media = it) }
                    options("Status", listOf("all" to "Active states", "pending" to "Pending", "failed" to "Needs attention", "in_flight" to "Awaiting verification", "quarantined" to "Archived unresolved"), draft.state) { draft = draft.copy(state = it) }
                    options("Size", listOf("all" to "Any size", "small" to "Under 1 MB", "medium" to "1–10 MB", "large" to "10 MB or more", "unknown" to "Unknown"), draft.size) { draft = draft.copy(size = it) }
                    options("Capture date", listOf("0" to "Any time", "7" to "Last 7 days", "30" to "Last 30 days", "365" to "Last year"), draft.days.toString()) { draft = draft.copy(days = it.toInt()) }
                }
            }, confirmButton = {
                TextButton(modifier = Modifier.testTag("reviewApplyFilters"), onClick = {
                    if (draft != filter) onFilter(draft)
                    showFilters = false
                }) { Text("Apply") }
            }, dismissButton = {
                TextButton(onClick = { showFilters = false }) { Text("Cancel") }
            })
    }

    if (showingErrors) {
        AlertDialog(
            onDismissRequest = { showingErrors = false },
            title = { Text("Pending operation details") },
            text = {
                // A failed batch may contain thousands of records. Keep
                // the modal bounded and compose only the visible explanations.
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("reviewErrorList")) {
                    items(problemEntries, key = { it.photoUri }) { item ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.originalName, style = MaterialTheme.typography.titleSmall)
                            Text(item.errorMessage ?: "Previous operation has not been verified.",
                                style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showingErrors = false }) { Text("Close") }
            },
            dismissButton = {
                if (problemEntries.any { it.operationLocked }) Column {
                    TextButton(enabled = !busy, onClick = { showingErrors = false; onRetryVerification() }) {
                        Text("Retry verification")
                    }
                    TextButton(enabled = !busy, onClick = {
                        showingErrors = false
                        confirmArchive = problemEntries.filter { it.operationLocked }
                    }) { Text("Archive unresolved") }
                }
            }
        )
    }
    confirmArchive?.let { rows ->
        AlertDialog(onDismissRequest = { confirmArchive = null },
            title = { Text("Archive ${rows.size} unresolved records?") },
            text = { Text("This changes only local history, not your media, and does not retry or count an operation as completed. " +
                "Unverifiable records stay protected in Archived unresolved. Only a positively verified replacement identity can release an obsolete lock. " +
                "Restore access and retry verification when possible.") },
            confirmButton = { TextButton(enabled = !busy && rows.all { it in wholeQueue && it.operationLocked },
                onClick = { confirmArchive = null; onArchiveUnresolved(rows) }) { Text("Archive records") } },
            dismissButton = { TextButton(onClick = { confirmArchive = null }) { Text("Cancel") } })
    }
    if (changeDestination) {
        AlertDialog(
            onDismissRequest = { changeDestination = false },
            title = { Text("Change destination") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).imePadding()) {
                    Text("${destinationRows.size} selected items. Previous: " + previousDecisions(destinationRows) +
                        ". No files change until Android consent.")
                    OutlinedTextField(destinationText, { destinationText = it },
                        label = { Text("New folder path") })
                    TextButton(onClick = { changeDestination = false; changeFolderPicker = true }) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Choose folder")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onChangeDestination(destinationRows, destinationText)
                        changeDestination = false
                    },
                    enabled = !busy && stillSelected(destinationRows) && FolderRules.normalize(destinationText) != null
                ) { Text("Change") }
            },
            dismissButton = { TextButton(onClick = { changeDestination = false }) { Text("Cancel") } }
        )
    }
    if (changeFolderPicker) FolderPicker(photos.map { it.path }.distinct(), photos, aliases = aliases,
        onChoose = { destinationText = it; changeFolderPicker = false; changeDestination = true },
        onClose = { changeFolderPicker = false; changeDestination = true })

}


/** Stable receipt-only presentation. The database row-level journal and
 * provider verification still determine actual results and retry eligibility. */
@Composable
private fun ReviewBatchProgress(receipt: BatchReceipt, modifier: Modifier = Modifier,
    canStopMove: Boolean = false, moveStopRequested: Boolean = false, onStopMove: (String) -> Unit = {}) {
    val progress = reviewBatchProgress(receipt.total, receipt.processed, receipt.verified)
    Column(modifier.padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center) {
        OutlinedCard(Modifier.fillMaxWidth().testTag("reviewBatchProgress")) {
            Column(Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (receipt.isTrash) "Verifying system trash" else "Moving photos",
                    style = MaterialTheme.typography.titleLarge)
                Text(progress.percent?.let { "$it%" } ?: "Checking…",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary)
                if (progress.percent != null) LinearProgressIndicator(
                    progress = { progress.fraction }, modifier = Modifier.fillMaxWidth().height(8.dp))
                else LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp))
                Text("${progress.checked} of ${progress.total} checked · ${progress.verified} verified",
                    Modifier.testTag("reviewBatchCounts"), style = MaterialTheme.typography.bodyMedium)
                Text("${progress.remaining} remaining to check",
                    Modifier.testTag("reviewBatchRemaining"), style = MaterialTheme.typography.bodyMedium)
                Text("${progress.checked - progress.verified} checked, not verified",
                    style = MaterialTheme.typography.bodySmall)
                Text("Only verified items leave pending. Review any remaining items when this operation ends.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("You can leave this screen while the operation continues.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (receipt.isTrash) Text("Android's approved trash request cannot be recalled here. Verification continues.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (canStopMove) {
                    CompactScanAction(if (moveStopRequested) "Stopping after current item…" else "Stop after current",
                        Icons.Default.Close, onClick = { onStopMove(receipt.batchId) },
                        modifier = Modifier.testTag("reviewMoveStop"), enabled = !moveStopRequested)
                    Text("The current item finishes safely. Items not started stay pending.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun BatchStatusStrip(receipt: BatchReceipt?, onDismiss: (String) -> Unit, otherRunning: Boolean = false,
    canStopMove: Boolean = false, moveStopRequested: Boolean = false, onStopMove: (String) -> Unit = {}) {
    if (receipt == null) return
    if (receipt.status == "completed" && receipt.verified == receipt.total) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Last operation completed", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
                Text("${receipt.verified}/${receipt.total} verified in last batch",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = { onDismiss(receipt.batchId) }) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss last operation status")
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val color = when {
                receipt.status == "interrupted" -> MaterialTheme.colorScheme.error
                receipt.status == "completed" && receipt.verified == receipt.total -> MaterialTheme.colorScheme.tertiary
                receipt.status == "completed" -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurface
            }
            val title = when {
                receipt.status == "interrupted" -> "Last operation interrupted"
                receipt.status == "stopped" -> "Last move stopped"
                receipt.status == "running" && moveStopRequested -> "Stopping after current item"
                receipt.status == "completed" && receipt.verified == receipt.total -> "Last operation completed"
                receipt.status == "completed" -> "Last operation needs review"
                receipt.isTrash -> "Verifying system trash"
                else -> "Moving photos"
            }
            Text(if (otherRunning && receipt.status == "running") "Other operation · $title" else title,
                modifier = Modifier.organizerEntrance(receipt.batchId to receipt.status),
                color = color, style = MaterialTheme.typography.titleSmall)
            Text(when (receipt.status) {
                "interrupted" -> "Last recorded: ${receipt.verified} of ${receipt.total} verified. Review remaining photos before retrying."
                "completed" -> "${receipt.verified} of ${receipt.total} selected verified · ${receipt.total - receipt.verified} in this batch need review"
                "stopped" -> stoppedMoveSummary(receipt.total, receipt.processed, receipt.verified)
                else -> "${receipt.processed}/${receipt.total} checked · ${receipt.verified} verified"
            }, style = MaterialTheme.typography.bodySmall)
            if (receipt.status == "running" && receipt.total > 0) LinearProgressIndicator(
                progress = { (receipt.processed.toFloat() / receipt.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp)
            )
            if (receipt.status == "running" && !receipt.isTrash && canStopMove)
                CompactScanAction(if (moveStopRequested) "Stopping…" else "Stop after current",
                    Icons.Default.Close, onClick = { onStopMove(receipt.batchId) },
                    modifier = Modifier.testTag("batchMoveStop"), enabled = !moveStopRequested)
        }
        if (receipt.status != "running") IconButton(onClick = { onDismiss(receipt.batchId) }) {
            Icon(Icons.Default.Close, contentDescription = "Dismiss last operation status")
        }
    }
}
