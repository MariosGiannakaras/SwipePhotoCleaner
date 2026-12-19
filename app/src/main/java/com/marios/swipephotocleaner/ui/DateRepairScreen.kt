package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.indexedMediaDateFields
import com.marios.swipephotocleaner.core.formatIndexedMediaDate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.marios.swipephotocleaner.core.CalendarRange
import com.marios.swipephotocleaner.core.CaptureEvidenceSource
import com.marios.swipephotocleaner.core.DateRepairCategory
import com.marios.swipephotocleaner.core.DateRepairReason
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.effectiveGalleryDate
import com.marios.swipephotocleaner.data.DateMetadataStatus
import com.marios.swipephotocleaner.data.DateRepairRow
import com.marios.swipephotocleaner.data.RepairBatchKind
import com.marios.swipephotocleaner.data.RepairBatchProgress
import com.marios.swipephotocleaner.data.captureValues
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaAccess
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class DateScopeChoice(val label: String) {
    ALL("All dates"), FROM("From date"), TO("To date"), RANGE("Date range")
}
@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun DateRepairScreen(
    photos: List<GalleryPhoto>, galleryReady: Boolean, galleryFailed: Boolean, galleryRevision: Int,
    photoAccess: MediaAccess, videoAccess: MediaAccess, originalAccess: Boolean,
    aliases: Map<String, String>, session: DateRepairSession,
    isCurrent: (GalleryPhoto) -> Boolean, onRetry: () -> Unit, onClose: () -> Unit,
    onNotifications: () -> Unit, operationBusy: Boolean, indexCompletionPending: Boolean,
    onOriginalAccess: () -> Unit, onManageAccess: () -> Unit,
    onRefreshIndex: (DateRefreshApproval) -> Unit, repairEnabled: Boolean = false,
    physicalRepairBlocked: Boolean = false,
    repairProgress: RepairBatchProgress? = null,
    onStopRepair: (String) -> Unit = {},
    preparation: DateRepairPreparation? = null,
    onCancelPreparation: (Long) -> Unit = {}
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val refreshing = session.refreshProgress
    // Another physical operation blocks only a new repair approval, not
    // independent metadata scanning or read-only proposal editing.
    val busy = refreshing != null || preparation != null
    val writeBlocked = operationBusy || physicalRepairBlocked || busy
    var zone by remember(galleryRevision) { mutableStateOf(ZoneId.systemDefault()) }
    LaunchedEffect(galleryRevision, foreground) {
        if (foreground) {
            while (true) {
                zone = ZoneId.systemDefault()
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    val scope = session.dateScope
    // Date Repair is independent of Swipe source rules.
    val eligible = photos
    // Keep accessible album identities even if the current date range has no rows there.
    val datedEligible = remember(eligible, scope, zone) {
        if (scope.from == null && scope.to == null) eligible else eligible.filter {
            scope.includes(effectiveGalleryDate(it.captureMs, it.modifiedMs), zone)
        }
    }
    val albums = remember(eligible, datedEligible) { sourceAlbums(eligible, datedEligible) }
    val albumScope = remember(session.folders, session.noAlbums, session.allExcept) {
        SortScope(folders = session.folders, noAlbumsSelected = session.noAlbums, allExcept = session.allExcept)
    }
    val albumPhotos = remember(eligible, albumScope) {
        eligible.filter { albumScope.containsFolder(it.volume, it.path) }
    }
    val key = remember(albumPhotos, photoAccess, videoAccess, originalAccess, scope, zone) {
        ScanInput(albumPhotos.toHashSet(), originalAccess, photoAccess, videoAccess, scope, zone)
    }
    val waitingRescan = session.rescanRequest != null && session.scan.input == null
    val scanRevision = session.scanRevision
    LaunchedEffect(galleryReady, galleryRevision, key, foreground, busy, waitingRescan, scanRevision) {
        if (galleryReady) {
            session.invalidateInput(key)
            if (foreground && !busy) session.resumeRescan(key, albumPhotos, galleryRevision, scanRevision)
        }
    }
    var chooseDate by remember { mutableStateOf<DateScopeChoice?>(null) }
    var dateMenu by remember { mutableStateOf(false) }
    var albumMenu by remember { mutableStateOf(false) }
    val (count, undatedExcluded) = remember(albumPhotos, scope, zone) {
        var included = 0
        var undated = 0
        for (photo in albumPhotos) {
            val date = effectiveGalleryDate(photo.captureMs, photo.modifiedMs)
            if (scope.includes(date, zone)) included++ else if (date == null) undated++
        }
        included to undated
    }
    // During a temporary refresh, hide old rows until the authoritative
    // gallery confirms the started identities. An insertion alone retains
    // the original work and its fixed progress denominator.
    val sameInput = remember(session.scan.input, key) {
        session.scan.input?.retainsDateSnapshot(key) == true
    }
    val result = session.scan.result.takeIf { galleryReady && sameInput && !busy }
    val failed = galleryReady && sameInput && session.scan.failed
    val progress = session.scan.progress.takeIf { sameInput }
    val running = galleryReady && sameInput && progress != null && result == null && !failed
    val currentSet = remember(photos) { photos.toHashSet() }
    val selected = session.selected
    val accessRequirement = dateRepairAccessRequirement(photoAccess, originalAccess)
    val canSelect = repairEnabled && accessRequirement == null
    val hasRefreshCandidate = selected.isNotEmpty()
    val resultsListState = session.resultListState
    var previewTarget by remember(result) { mutableStateOf<DateRepairRow?>(null) }
    var reviewOpen by remember(result, selected, writeBlocked, canSelect) { mutableStateOf(false) }
    val rows = remember(result, repairEnabled) {
        if (!repairEnabled) emptyList() else result?.rows.orEmpty()
            .filter { it.isCorrectionCandidate() }
            .sortedWith(compareByDescending<DateRepairRow> { it.effectiveMs ?: 0L }
                .thenByDescending { it.photo.id }.thenByDescending { it.photo.volume })
    }
    val dateLabel = when {
        scope.from != null && scope.to != null -> "${scope.from} – ${scope.to}"
        scope.from != null -> "From ${scope.from}"
        scope.to != null -> "To ${scope.to}"
        else -> "All dates"
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .semantics { testTagsAsResourceId = true }.testTag("dateRepairScreen")) {
        Header("Date Repair", onBack = onClose)
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box {
                    CompactScopeButton(dateLabel, onClick = { dateMenu = true },
                        enabled = !busy, modifier = Modifier.testTag("dateRepairDates"), icon = Icons.Default.DateRange)
                    val currentChoice = when {
                        scope.from != null && scope.to != null -> DateScopeChoice.RANGE
                        scope.from != null -> DateScopeChoice.FROM
                        scope.to != null -> DateScopeChoice.TO
                        else -> DateScopeChoice.ALL
                    }
                    DropdownMenu(dateMenu, onDismissRequest = { dateMenu = false }) {
                        DateScopeChoice.entries.forEach { option ->
                            if (option == DateScopeChoice.FROM) HorizontalDivider()
                            CompactMenuItem(text = { Text(option.label) },
                                leadingIcon = { CompactMenuIcon(when (option) {
                                    DateScopeChoice.ALL -> Icons.Default.Collections
                                    DateScopeChoice.FROM -> Icons.AutoMirrored.Filled.ArrowForward
                                    DateScopeChoice.TO -> Icons.AutoMirrored.Filled.ArrowBack
                                    DateScopeChoice.RANGE -> Icons.Default.DateRange
                                }) },
                                trailingIcon = { CompactMenuCheck(option == currentChoice) }, onClick = {
                                dateMenu = false
                                if (option == DateScopeChoice.ALL) session.changeDates(DateRepairScope())
                                else chooseDate = option
                            })
                        }
                    }
                }
                CompactScopeButton(if (session.noAlbums) "No albums" else if (session.allExcept) "All except ${session.folders.size}" else if (session.folders.isEmpty()) "All albums"
                    else if (session.folders.size == 1) "1 album" else "${session.folders.size} albums",
                    onClick = { albumMenu = true }, enabled = !busy, modifier = Modifier.testTag("dateRepairAlbums"),
                    icon = Icons.Default.Folder)
            }
            if (photoAccess != MediaAccess.FULL || videoAccess != MediaAccess.FULL)
                Text("Only accessible photos and videos are checked.", style = MaterialTheme.typography.labelSmall)
            // Do not require a successful scan or a visible correction to
            // expose the grants needed to discover and verify corrections.
            if (repairEnabled && !busy && !running && !waitingRescan && session.refreshOutcome == null &&
                accessRequirement != null) {
                Text("Full photo and original access are required before selecting corrections.",
                    style = MaterialTheme.typography.bodySmall)
                when (accessRequirement) {
                    DateRepairAccessRequirement.FULL_PHOTOS ->
                        TextButton(onClick = onManageAccess, modifier = Modifier.testTag("dateRepairManagePhotoAccess")) {
                            Text("Manage photo access")
                        }
                    DateRepairAccessRequirement.ORIGINAL ->
                        TextButton(onClick = onOriginalAccess, modifier = Modifier.testTag("dateRepairOriginalAccess")) {
                            Text("Allow original access")
                        }
                }
            }
            if (preparation != null) {
                Text(if (preparation.cancelRequested) "Cancelling preparation…" else
                    "Preparing ${preparation.total} reviewed photos…",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairPreparing"))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Checking original file evidence and current selection. No repair requested yet.",
                    style = MaterialTheme.typography.bodySmall)
                CompactScanAction("Cancel preparation", Icons.Default.Close,
                    enabled = !preparation.cancelRequested,
                    onClick = { onCancelPreparation(preparation.attemptId) },
                    modifier = Modifier.testTag("dateRepairCancelPreparation"))
            } else if (refreshing != null) {
                Text("Refreshing capture date index · ${refreshing.checked} / ${refreshing.total}",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairRefreshProgress"))
                LinearProgressIndicator(progress = { refreshing.checked.toFloat() / refreshing.total },
                    modifier = Modifier.fillMaxWidth())
                Text(refreshing.summary, style = MaterialTheme.typography.bodySmall)
                Text("Progress is provisional until final verification. Returning Home stops further items; an active item may still need verification.",
                    style = MaterialTheme.typography.bodySmall)
                repairProgress?.takeIf { it.kind == RepairBatchKind.DATE }?.let { progress ->
                    CompactScanAction(if (progress.stopRequested) "Stopping after current" else "Stop after current",
                        Icons.Default.Close, enabled = progress.canStop,
                        onClick = { onStopRepair(progress.attemptId) },
                        modifier = Modifier.testTag("dateRepairStop"))
                }
            } else if (session.refreshOutcome != null && (!busy || indexCompletionPending)) {
                val outcome = requireNotNull(session.refreshOutcome)
                Text("Index refresh result", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("dateRepairRefreshOutcome"))
                Text(outcome.summary, style = MaterialTheme.typography.bodyMedium)
                outcome.terminalStop?.takeUnless {
                    it == com.marios.swipephotocleaner.data.RepairDateBatchStop.COMPLETE
                }?.let {
                    Text(it.message, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("dateRepairTerminalReason"))
                }
                if (indexCompletionPending)
                    Text("Android has not returned the scan response. Photo changes are paused until it responds; this is not a verified repair.",
                        style = MaterialTheme.typography.bodySmall)
                Text("Verified means the indexed capture timestamp matched the original. Other gallery apps may order items differently.",
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(outcome.requested, key = { it.uri.toString() }) { photo ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(photo.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(photo.path, style = MaterialTheme.typography.labelSmall)
                            Text(when (outcome.results[photo]) {
                                IndexRefreshResult.VERIFIED -> "Indexed capture verified"
                                IndexRefreshResult.UNCHANGED -> "Android left the index unchanged"
                                IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED -> "Day matches; original time not verified"
                                IndexRefreshResult.DIFFERENT_DATE -> "Indexed date still differs"
                                IndexRefreshResult.REQUEST_UNVERIFIED -> "Request outcome unknown; check current gallery"
                                IndexRefreshResult.NOT_ELIGIBLE, IndexRefreshResult.STALE_OR_UNAVAILABLE ->
                                    "Unavailable · access, changed file or saved sorting decision"
                                null -> "Not attempted"
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (session.remainingDraftCount > 0) Text(
                    "${session.remainingDraftCount} previous drafts can be checked again. No approval is retained.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    if (session.requestPostRefreshRescan(outcome, galleryRevision)) {
                        onNotifications()
                        onRetry()
                    }
                }, enabled = !busy,
                    modifier = Modifier.testTag("dateRepairReturnToScan")) {
                    Text(if (session.remainingDraftCount > 0) "Rescan remaining" else "Rescan dates")
                }
            } else if (waitingRescan) {
                Text(if (galleryFailed) "Unable to refresh gallery for rescan." else "Refreshing gallery for rescan…",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairRescanWaiting"))
                if (galleryFailed) TextButton(onClick = onRetry) { Text("Retry gallery") }
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                CompactScanAction("Cancel rescan", Icons.Default.Close,
                    onClick = { session.cancelScan(scanRevision) },
                    modifier = Modifier.testTag("dateRepairCancelRescan"))
            } else if (!galleryReady) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (galleryFailed) TextButton(onClick = onRetry) { Text("Retry gallery") }
                    else CircularProgressIndicator()
                }
            } else if (running) {
                if (session.unscannedAdditions > 0) Text(
                    "${session.unscannedAdditions} new items in date scope · not scanned",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairNewItems"))
                val (done, total) = requireNotNull(progress)
                Text("Checking capture dates · $done / $total", style = MaterialTheme.typography.bodyMedium)
                if (total > 0) LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                CompactScanAction("Cancel scan", Icons.Default.Close,
                    onClick = { session.cancelScan(scanRevision) },
                    modifier = Modifier.testTag("dateRepairCancelScan"))
            } else if (result == null) {
                if (session.snapshotInvalidated) Text(
                    "Gallery items or access changed. Scan again.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("dateRepairInvalidated"))
                session.rescanRestored?.takeIf { it.dropped > 0 }?.let {
                    Text("${it.dropped} previous drafts cleared because scope or access changed.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.testTag("dateRepairRescanSummary"))
                }
                Text(if (session.scanCancelled) "Scan cancelled. No files changed."
                    else if (failed) "Unable to complete scan. Retry when the gallery is available."
                    else if (count == 1) "1 available item" else "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(count)} available items", style = MaterialTheme.typography.bodyMedium)
                if (undatedExcluded > 0) Text("$undatedExcluded undated items excluded",
                    style = MaterialTheme.typography.labelSmall)
                Text("Compare calendar days in the selected current gallery range (indexed capture, or modified date if missing). " +
                    if (repairEnabled) "Scanning never changes files." else "Indexed date repair is unavailable with current Android capability.",
                    style = MaterialTheme.typography.bodySmall)
                val retryRescan = failed && session.rescanRequest != null
                Button(enabled = foreground && (count > 0 || retryRescan), onClick = {
                    onNotifications()
                    if (retryRescan) {
                        if (session.retryFailedRescan(scanRevision, galleryRevision)) onRetry()
                    } else session.start(key, albumPhotos, scanRevision)
                }, modifier = Modifier.testTag("dateRepairStart")) {
                    if (session.scanCancelled) {
                        CompactMenuIcon(Icons.Default.Refresh)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (session.scanCancelled) "Start again" else if (failed) "Retry scan" else "Scan dates")
                }
                if (count == 0) TextButton(onClick = onRetry) { Text("Refresh gallery") }
            } else {
                val unchecked = remember(result) { result.rows.count { it.status != DateMetadataStatus.READ } }
                val unavailable = remember(result, repairEnabled) {
                    result.rows.count { it.status == DateMetadataStatus.READ &&
                        it.assessment?.category == DateRepairCategory.SUGGESTED &&
                        (!repairEnabled || !it.isCorrectionCandidate()) }
                }
                val incompleteRows = remember(result) { result.rows.filter { it.status == DateMetadataStatus.READ &&
                    it.assessment?.category != DateRepairCategory.SUGGESTED &&
                    (it.xmpIncomplete || it.assessment == null ||
                        it.assessment.category in setOf(DateRepairCategory.UNVERIFIED, DateRepairCategory.NEEDS_REVIEW)) } }
                val incomplete = incompleteRows.size
                var showIncompleteReasons by remember(result) { mutableStateOf(false) }
                val incompleteReasons = remember(incompleteRows) {
                    incompleteRows.groupingBy { it.incompleteDateReason() }.eachCount()
                        .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                }
                if (session.unscannedAdditions > 0) Text(
                    "${session.unscannedAdditions} new items in date scope · not scanned",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairNewItems"))
                fun countLabel(n: Int) = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)
                Text("${countLabel(result.rows.size - unchecked)} checked · ${countLabel(rows.size)} ${if (rows.size == 1) "correction" else "corrections"}",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairSummary"))
                if (unchecked > 0) Text("${countLabel(unchecked)} not checked · scan incomplete",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                if (unavailable > 0) Text("${countLabel(unavailable)} discrepancies cannot be safely repaired",
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("dateRepairUnavailable"))
                if (incomplete > 0) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        Text("${countLabel(incomplete)} originals not fully verified",
                            style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("dateRepairIncomplete"))
                        CompactScanAction(if (showIncompleteReasons) "Hide reasons" else "Why?",
                            if (showIncompleteReasons) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            onClick = { showIncompleteReasons = !showIncompleteReasons },
                            modifier = Modifier.testTag("dateRepairIncompleteReasons"))
                    }
                    LaunchedEffect(showIncompleteReasons, resultsListState) {
                        if (showIncompleteReasons) resultsListState.scrollToItem(0)
                    }
                }
                if (!repairEnabled) Text("Indexed date repair is unavailable with current Android capability.",
                    style = MaterialTheme.typography.bodySmall)
                session.rescanRestored?.takeIf { it.kept + it.dropped > 0 }?.let {
                    Text("${it.kept} previous drafts retained · ${it.dropped} cleared",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.testTag("dateRepairRescanSummary"))
                    if (it.dropped > 0) Text("Changed or unavailable files or date evidence were not retained.",
                        style = MaterialTheme.typography.labelSmall)
                }
                if (result.excludedOutsideRange + result.excludedUndated > 0)
                    Text("At scan: ${result.excludedOutsideRange} outside dates · ${result.excludedUndated} undated excluded",
                        style = MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    CompactScanAction("Select all", Icons.Default.Check, onClick = {
                        if (canSelect) session.selectCorrections(rows.filter {
                            it.photo in currentSet && isCurrent(it.photo)
                        }, result)
                    }, enabled = canSelect && rows.isNotEmpty() && selected.size < rows.size,
                        modifier = Modifier.testTag("dateRepairSelectAll"))
                    CompactScanAction("Deselect all", Icons.Default.Close, onClick = { session.clearSelection(result) },
                        enabled = selected.isNotEmpty() || session.deferredSelection.isNotEmpty(),
                        modifier = Modifier.testTag("dateRepairClear"))
                    CompactScanAction("Rescan", Icons.Default.Refresh, onClick = {
                        if (session.requestRescan(result, galleryRevision)) onRetry()
                    }, modifier = Modifier.testTag("dateRepairRescan"))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${selected.size} selected · " + (when {
                        hasRefreshCandidate && session.unscannedAdditions > 0 -> "Rescan required"
                        hasRefreshCandidate -> "Review before refresh"
                        else -> "No corrections selected"
                    }),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall)
                    FilledTonalButton(onClick = { reviewOpen = true },
                        enabled = canSelect && hasRefreshCandidate, modifier = Modifier.testTag("dateRepairReview"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Review corrections")
                    }
                }
                if (session.deferredSelection.isNotEmpty()) Text(
                    "${session.deferredSelection.size} more selections retained for a fresh rescan, not this request.",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairDeferred"))
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("dateRepairResults"),
                    state = resultsListState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (incomplete > 0 && showIncompleteReasons) item(key = "incomplete-reasons") {
                        Column(Modifier.fillMaxWidth().testTag("dateRepairReasonBreakdown"),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            incompleteReasons.forEach { (reason, count) ->
                                Text("${countLabel(count)} · $reason", style = MaterialTheme.typography.labelSmall)
                            }
                            Text("These findings do not establish an incorrect date or authorize a repair.",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (rows.isEmpty()) item {
                        Text(if (unchecked > 0 || incomplete > 0 || unavailable > 0 || !repairEnabled)
                            "No supported corrections found in the checked evidence."
                        else "No date corrections needed.", style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("dateRepairEmpty"))
                    }
                    items(rows, key = { it.photo.uri.toString() }) { row ->
                        val current = row.photo in currentSet && isCurrent(row.photo) && row.status != DateMetadataStatus.STALE
                        DateRepairResultRow(row, row.photo in selected, current, zone,
                            selectable = canSelect && current, onToggle = {
                                if (canSelect) session.toggleCorrection(row, current && isCurrent(row.photo), result)
                            }, onPreview = {
                                if (session.scan.result === result && current && isCurrent(row.photo)) previewTarget = row
                            })
                    }
                }
            }
        }
    }
    previewTarget?.let { row ->
        // The list remains mounted; inspection never changes its selection,
        // scan input, scroll anchor or any local/physical media decision.
        if (result != null && row in result.rows && row.photo in currentSet &&
            row.status != DateMetadataStatus.STALE && isCurrent(row.photo)) {
            GalleryPhotoPreview(listOf(row.photo), row.photo, isCurrent,
                onClose = { previewTarget = null })
        } else LaunchedEffect(row) { previewTarget = null }
    }
    if (reviewOpen && result != null) {
        val reviewed = result.rows.filter { it.photo in selected && isCurrent(it.photo) }
        val candidates = if (repairEnabled)
            reviewed.filter { it.isCorrectionCandidate() } else emptyList()
        val exact = reviewed.size == selected.size && reviewed == candidates
        val needsRescan = !exact || session.unscannedAdditions > 0 ||
            session.scan.input?.dateCandidates() != key.dateCandidates()
        val approval = if (canSelect && !writeBlocked && !needsRescan)
            session.approval()?.takeIf { exact && it.rows == candidates && foreground } else null
        val candidatePhotos = candidates.mapTo(HashSet()) { it.photo }
        AlertDialog(onDismissRequest = { reviewOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("dateRepairReviewDialog"),
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Review date corrections")
                    Text("${candidates.size} index refresh ${if (candidates.size == 1) "candidate" else "candidates"}",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairReviewImpact"))
                    if (repairEnabled && physicalRepairBlocked) Text(
                        "File changes paused. Verify the previous photo repair from Home.",
                        modifier = Modifier.testTag("dateRepairRecoveryBlocked"), style = MaterialTheme.typography.bodySmall)
                    if (repairEnabled && operationBusy && !physicalRepairBlocked) Text(
                        "Another media operation is active. Corrections are paused until it finishes.",
                        style = MaterialTheme.typography.bodySmall)
                    if (approval != null) Text("Android will ask permission for the listed refresh candidates only. Saved sorting decisions are protected.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            text = {
                LazyColumn(Modifier.heightIn(max = 300.dp).testTag("dateRepairReviewList"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Text(if (candidates.isEmpty() || writeBlocked) "No repair can start with this selection or while changes are paused."
                            else "Refresh asks Android to re-read existing original EXIF. Only supported primary-volume JPEGs with exact evidence can proceed. Original bytes and filesystem timestamps are not edited.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    item {
                    when {
                        needsRescan -> {
                            Text(if (!exact) "Selection changed. Rescan to review current dates."
                                else "New items in scope. Rescan before requesting repair.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                if (session.requestRescan(result, galleryRevision)) {
                                    reviewOpen = false
                                    onRetry()
                                }
                            }, modifier = Modifier.testTag("dateRepairReviewRescan")) { Text("Rescan") }
                        }
                        candidates.size > DATE_REFRESH_BATCH_LIMIT -> {
                            Text("At most $DATE_REFRESH_BATCH_LIMIT refresh candidates per request. Review the first $DATE_REFRESH_BATCH_LIMIT shown; other refresh selections are retained for a fresh rescan.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                if (session.keepFirstRefreshBatch(result, reviewed)) reviewOpen = false
                            }, modifier = Modifier.testTag("dateRepairLimitBatch")) {
                                Text("Select first $DATE_REFRESH_BATCH_LIMIT")
                            }
                        }
                        candidates.isNotEmpty() && photoAccess != MediaAccess.FULL -> {
                            Text("Full photo access is required for verification.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                reviewOpen = false; onManageAccess()
                            }) { Text("Manage photo access") }
                        }
                        candidates.isNotEmpty() && !originalAccess -> {
                            Text("Original access is needed for byte verification. No location is collected. Rescan after granting.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { reviewOpen = false; onOriginalAccess() },
                                modifier = Modifier.testTag("dateRepairOriginalAccess")) { Text("Allow original access") }
                        }
                    }
                    }
                    items(reviewed, key = { it.photo.uri.toString() }) { row ->
                        val day = row.assessment?.suggestedInstant?.atZone(zone)?.toLocalDate()
                        Column {
                            Text("${row.photo.name} · ${day ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                            Text("${row.photo.volume} · ${row.photo.path}" +
                                when {
                                    row.photo in candidatePhotos && writeBlocked -> " · Refresh paused"
                                    row.photo in candidatePhotos -> " · Request index refresh (evidence check required)"
                                    else -> " · Unavailable; rescan"
                                },
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            dismissButton = { if (approval != null) TextButton(onClick = { reviewOpen = false }) { Text("Cancel") } },
            confirmButton = {
                if (approval != null) TextButton(onClick = {
                    reviewOpen = false
                    onRefreshIndex(approval)
                }, modifier = Modifier.testTag("dateRepairConfirmRefresh")) { Text("Refresh (${approval.rows.size})") }
                else TextButton(onClick = { reviewOpen = false },
                    modifier = Modifier.testTag("dateRepairCloseReview")) { Text("Close") }
            })
    }
    chooseDate?.takeUnless { busy }?.let { choice ->
        val initial = when (choice) {
            DateScopeChoice.FROM -> scope.from?.let { CalendarRange(it, it) }
            DateScopeChoice.TO -> scope.to?.let { CalendarRange(it, it) }
            DateScopeChoice.RANGE -> if (scope.from != null && scope.to != null) CalendarRange(scope.from, scope.to) else null
            DateScopeChoice.ALL -> null
        }
        CalendarRangeDialog(initial, zone, onDismiss = { chooseDate = null },
            onApply = { chosen ->
                session.changeDates(when (choice) {
                    DateScopeChoice.FROM -> DateRepairScope(from = chosen.start)
                    DateScopeChoice.TO -> DateRepairScope(to = chosen.end)
                    DateScopeChoice.RANGE -> DateRepairScope(chosen.start, chosen.end)
                    DateScopeChoice.ALL -> DateRepairScope()
                })
                chooseDate = null
            }, singleDay = choice != DateScopeChoice.RANGE)
    }
    if (albumMenu && !busy) SourceAlbumSheet(albums, session.folders, datedEligible.size, galleryReady,
        onApply = { keys, none, _, except -> session.changeAlbums(keys, none, except); albumMenu = false },
        onDismiss = { albumMenu = false }, galleryFailed = galleryFailed, onRetryGallery = onRetry,
        aliases = aliases, allLabel = "All media", noAlbumsSelected = session.noAlbums, countSuffix = "available items", allExcept = session.allExcept)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DateRepairResultRow(row: DateRepairRow, selected: Boolean, current: Boolean,
                                zone: ZoneId, selectable: Boolean, onToggle: () -> Unit,
                                onPreview: () -> Unit) {
    val photo = row.photo
    var expanded by rememberSaveable(photo.uri.toString()) { mutableStateOf(false) }
    val proposal = requireNotNull(row.assessment?.suggestedInstant)
    fun date(value: Long?): String = value?.takeIf { it > 0L }?.let {
        Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString()
    } ?: "Unknown"
    val before = date(row.effectiveMs)
    val proposed = proposal.atZone(zone).toLocalDate().toString()
    val colors = MaterialTheme.colorScheme
    val confirmedColor = if (LocalOrganizerDark.current) Color(0xFF95D5A6) else Color(0xFF216B38)
    Column(Modifier.fillMaxWidth().testTag("dateRepairRow:${photo.uri}")) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Checkbox(checked = selected, onCheckedChange = { onToggle() },
                    enabled = selectable, modifier = Modifier.size(48.dp).testTag("dateRepairSelect:${photo.uri}")
                        .semantics { contentDescription = "Select date correction for ${photo.name}" })
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceVariant)
                    .then(if (current) Modifier.clickable(role = Role.Button, onClick = onPreview)
                        .testTag("dateRepairPreview:${photo.uri}")
                        .semantics { contentDescription = "Preview ${photo.name}" }
                    else Modifier)) {
                    if (current) GalleryImage(photo.uri, Modifier.fillMaxSize(), 160, ContentScale.Crop, photo)
                }
                Column(Modifier.weight(1f)) {
                    Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(before, modifier = Modifier.testTag("dateRepairDisplayedDay:${photo.uri}")
                            .semantics { contentDescription = "Current date $before" },
                            style = MaterialTheme.typography.bodySmall, color = colors.error)
                        Text("→", style = MaterialTheme.typography.bodySmall)
                        Text(proposed, modifier = Modifier.testTag("dateRepairProposedDay:${photo.uri}")
                            .semantics { contentDescription = "Proposed original date $proposed" },
                            style = MaterialTheme.typography.bodySmall, color = confirmedColor)
                    }
                    Text(photo.path, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                // The actionable node, not its decorative icon, owns the
                // accessible label and expanded state across recompositions.
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(48.dp)
                    .testTag("dateRepairSources:${photo.uri}").semantics {
                        contentDescription = if (expanded) "Hide date sources" else "Date sources"
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    }) {
                    Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null)
                }
            }
            if (expanded) {
                Text("Gallery time zone: ${zone.id}", style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairSourceDetails:${photo.uri}"))
                indexedMediaDateFields(photo.captureMs, photo.modifiedMs, photo.addedMs,
                    row.descriptorModifiedMs).forEach { (label, value) ->
                    Text("$label: ${formatIndexedMediaDate(value, zone)}", style = MaterialTheme.typography.bodySmall)
                }
                Text("${photo.volume} · ${photo.path}", style = MaterialTheme.typography.labelSmall)
                if (current) row.evidence.distinct().forEach { hint ->
                    val label = when (hint.source) {
                        CaptureEvidenceSource.EXIF_ORIGINAL -> "EXIF original"
                        CaptureEvidenceSource.EXIF_DIGITIZED_HINT -> "EXIF digitized (unverified)"
                        CaptureEvidenceSource.EXIF_MODIFIED_HINT -> "EXIF modification (unverified)"
                        CaptureEvidenceSource.VIDEO_ORIGINAL -> "Original video"
                        CaptureEvidenceSource.CORROBORATED_ORIGINAL -> "Corroborated original"
                        CaptureEvidenceSource.FILENAME -> "Filename hint"
                        CaptureEvidenceSource.VIDEO_CONTAINER_DATE -> "Video container date (unverified)"
                        CaptureEvidenceSource.XMP_ORIGINAL_HINT -> "XMP original claim (unverified)"
                        CaptureEvidenceSource.XMP_UNVERIFIED -> "XMP date (unverified)"
                        CaptureEvidenceSource.IMPORT_OR_MODIFIED -> "Import or modification"
                    }
                    val precision = when {
                        hint.time == null -> " · day only"
                        hint.offset == null -> " · offset unknown"
                        else -> " ${hint.offset}"
                    }
                    Text("$label: ${hint.time ?: hint.day}$precision",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (current) row.moveHistory?.let { history ->
                    Text("Earlier indexed capture: ${date(history.beforeCaptureMs)}", style = MaterialTheme.typography.bodySmall)
                    Text("Earlier indexed modified: ${date(history.beforeModifiedMs)}", style = MaterialTheme.typography.bodySmall)
                    Text("Indexed capture after last verified move: ${date(history.afterCaptureMs)}", style = MaterialTheme.typography.bodySmall)
                    Text("Same readable content; the earlier index is not proof of original capture.", style = MaterialTheme.typography.bodySmall)
                }
                if (current) row.duplicateHistory?.let { history ->
                    Text("Indexed capture dates observed in exact copies: " +
                        history.captureValues().map(::date).distinct().joinToString(", ") +
                        if (history.truncated) " (more omitted)" else "", style = MaterialTheme.typography.bodySmall)
                    Text("Identical original bytes, different index records. No original date inferred.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (current && row.xmpIncomplete) Text("Some XMP metadata could not be checked.", style = MaterialTheme.typography.bodySmall)
                Text("Proposed indexed capture: original evidence. Exact identity and original bytes are checked before Android consent.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** One principal recorded reason per incomplete row; never infer a failed
 * write, a wrong date or a missing original file from absent date evidence. */
private fun DateRepairRow.incompleteDateReason(): String = when (assessment?.reason) {
    DateRepairReason.NO_RELIABLE_ORIGINAL -> "No reliable original date evidence"
    DateRepairReason.INCOMPLETE_ORIGINAL_METADATA -> "Incomplete original metadata"
    DateRepairReason.CONFLICTING_ORIGINAL -> "Conflicting date evidence"
    DateRepairReason.UNKNOWN_GALLERY_DATE -> "Indexed date unavailable"
    DateRepairReason.UNKNOWN_OFFSET_OR_TIME -> "Original time or offset not established"
    DateRepairReason.FUTURE_ORIGINAL_DATE -> "Original date is in the future"
    DateRepairReason.UNVERIFIED_HINT_DIFFERS -> "Unverified date hint differs"
    DateRepairReason.MATCHING_DAY, DateRepairReason.LEGITIMATE_ZONE_DAY,
    DateRepairReason.ORIGINAL_DAY_DIFFERS -> if (xmpIncomplete) "Incomplete original metadata" else "Date evidence not fully verified"
    null -> if (xmpIncomplete) "Incomplete original metadata" else "No date assessment"
}
