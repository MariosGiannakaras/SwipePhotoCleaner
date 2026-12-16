package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.HelpOutline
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
import com.marios.swipephotocleaner.core.DateRefreshCandidateBlock
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.effectiveGalleryDate
import com.marios.swipephotocleaner.core.dateRepairPreviewStamp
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
internal enum class DateRows(val label: String) {
    ATTENTION("Possible issues"), ALL("All"), SUGGESTED("Suggested"),
    REVIEW("Needs review"), UNVERIFIED("Unverified dates"), IGNORED("Ignored"),
    UNCHANGED("Unchanged"), UNREAD("Not checked");

    fun includes(row: DateRepairRow): Boolean = when (this) {
        ALL -> true
        ATTENTION -> row.group() == SUGGESTED || row.group() == REVIEW
        else -> row.group() == this
    }
}
internal fun DateRepairRow.group(): DateRows = when (assessment?.category) {
    DateRepairCategory.SUGGESTED -> DateRows.SUGGESTED
    DateRepairCategory.NEEDS_REVIEW -> DateRows.REVIEW
    DateRepairCategory.UNVERIFIED -> if (moveHistory != null || duplicateHistory != null)
        DateRows.REVIEW else DateRows.UNVERIFIED
    DateRepairCategory.IGNORED -> DateRows.IGNORED
    DateRepairCategory.UNCHANGED -> DateRows.UNCHANGED
    null -> DateRows.UNREAD
}

private fun DateRepairRow.refreshPreviewReason(): String? = when (refreshCandidateBlock()) {
    DateRefreshCandidateBlock.UNSUPPORTED_FORMAT -> "unsupported format"
    DateRefreshCandidateBlock.UNSUPPORTED_VOLUME -> "unsupported volume"
    DateRefreshCandidateBlock.UNKNOWN_SIZE -> "file size unavailable"
    null -> if (indexProtected) "saved sorting state" else null
}

private fun DateRepairRow.reason(): String = when (assessment?.reason) {
    DateRepairReason.MATCHING_DAY -> "Same calendar day"
    DateRepairReason.LEGITIMATE_ZONE_DAY -> "Time zone difference"
    DateRepairReason.ORIGINAL_DAY_DIFFERS -> "Original capture day differs"
    DateRepairReason.CONFLICTING_ORIGINAL -> "Conflicting original dates"
    DateRepairReason.UNKNOWN_GALLERY_DATE -> "Unknown gallery date"
    DateRepairReason.UNKNOWN_OFFSET_OR_TIME -> "Original time or offset uncertain"
    DateRepairReason.NO_RELIABLE_ORIGINAL -> "Original date unverified"
    DateRepairReason.UNVERIFIED_HINT_DIFFERS -> "Unverified date hint differs"
    DateRepairReason.INCOMPLETE_ORIGINAL_METADATA -> "Original metadata could not be fully checked"
    DateRepairReason.FUTURE_ORIGINAL_DATE -> "Original date is in the future"
    null -> if (status == DateMetadataStatus.STALE) "File changed; rescan" else "Metadata unavailable"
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
    var category by session::category
    var categoryMenu by remember(session.scan.result) { mutableStateOf(false) }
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
    val manualDays = session.manualDays
    val hasRefreshCandidate = repairEnabled && result?.rows?.any {
        it.photo in selected && it.photo !in manualDays && it.canRefreshIndex() &&
            it.photo in currentSet && isCurrent(it.photo)
    } == true
    val resultsListState = session.resultListState
    var previewTarget by remember(result) { mutableStateOf<DateRepairRow?>(null) }
    var manualTarget by remember(result) { mutableStateOf<DateRepairRow?>(null) }
    // An observed fence transition retires the old confirmation.
    var reviewOpen by remember(result, selected, manualDays, writeBlocked) { mutableStateOf(false) }
    val rows = remember(result, category, selected, manualDays, session.after, zone) {
        val visible = result?.rows.orEmpty().filter { category.includes(it) }
        if (!session.after) visible.sortedWith(compareByDescending<DateRepairRow> { it.effectiveMs ?: 0L }
            .thenByDescending { it.photo.id }.thenByDescending { it.photo.volume })
        else visible.map { row -> row to dateRepairPreviewStamp(row.effectiveMs,
            row.assessment?.suggestedInstant, manualDays[row.photo], row.photo in selected, zone) }
            .sortedWith(compareByDescending<Pair<DateRepairRow, com.marios.swipephotocleaner.core.DateRepairPreviewStamp>> { it.second.day }
                .thenByDescending { it.second.instantMs }
                .thenByDescending { it.first.photo.id }.thenByDescending { it.first.photo.volume })
            .map { it.first }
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
                    if (repairEnabled) "Scanning and previews never change files." else "Preview only; no dates are changed.",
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
                val counts = remember(result) { result.rows.groupingBy { it.group() }.eachCount() }
                if (session.unscannedAdditions > 0) Text(
                    "${session.unscannedAdditions} new items in date scope · not scanned",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairNewItems"))
                fun countLabel(n: Int) = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)
                Text("${countLabel(result.rows.size - (counts[DateRows.UNREAD] ?: 0))} checked · ${countLabel(counts[DateRows.SUGGESTED] ?: 0)} suggested · ${countLabel(counts[DateRows.REVIEW] ?: 0)} need review · ${countLabel(counts[DateRows.UNVERIFIED] ?: 0)} unverified" +
                    if ((counts[DateRows.UNREAD] ?: 0) > 0) " · ${countLabel(counts[DateRows.UNREAD] ?: 0)} not checked" else "",
                    style = MaterialTheme.typography.bodyMedium)
                session.rescanRestored?.takeIf { it.kept + it.dropped > 0 }?.let {
                    Text("${it.kept} previous drafts retained · ${it.dropped} cleared",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.testTag("dateRepairRescanSummary"))
                    if (it.dropped > 0) Text("Changed or unavailable files or date evidence were not retained.",
                        style = MaterialTheme.typography.labelSmall)
                }
                val historicalChanges = remember(result) { result.rows.count { it.moveHistory != null } }
                if (historicalChanges > 0) Text("$historicalChanges differ from an earlier indexed date",
                    style = MaterialTheme.typography.labelSmall)
                val duplicateChanges = remember(result) { result.rows.count { it.duplicateHistory != null } }
                if (duplicateChanges > 0) Text("$duplicateChanges have alternative exact-copy dates",
                    style = MaterialTheme.typography.labelSmall)
                if (result.excludedOutsideRange + result.excludedUndated > 0)
                    Text("At scan: ${result.excludedOutsideRange} outside dates · ${result.excludedUndated} undated excluded",
                        style = MaterialTheme.typography.labelSmall)
                // Scope category and chronological view are independent.
                // A single menu replaces an unbounded strip of category chips.
                fun categoryLabel(option: DateRows) = when (option) {
                    DateRows.ALL -> "All results"
                    DateRows.ATTENTION -> option.label
                    else -> "${option.label} ${countLabel(counts[option] ?: 0)}"
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Box {
                        CompactScopeButton(categoryLabel(category), onClick = { categoryMenu = true },
                            modifier = Modifier.testTag("dateRepairCategory"), icon = Icons.Default.FilterList)
                        DropdownMenu(categoryMenu, onDismissRequest = { categoryMenu = false },
                            modifier = Modifier.semantics { testTagsAsResourceId = true }) {
                            DateRows.entries.filter { it == DateRows.ALL || it == DateRows.ATTENTION || (counts[it] ?: 0) > 0 }.forEachIndexed { index, option ->
                                if (index == 1) HorizontalDivider()
                                CompactMenuItem(text = { Text(categoryLabel(option)) },
                                    modifier = Modifier.testTag("dateRepairCategory:${option.name}"),
                                    leadingIcon = { CompactMenuIcon(when (option) {
                                        DateRows.ATTENTION -> Icons.Default.FilterList
                                        DateRows.ALL -> Icons.Default.Collections
                                        DateRows.SUGGESTED -> Icons.Default.Edit
                                        DateRows.REVIEW -> Icons.Default.Warning
                                        DateRows.UNVERIFIED -> Icons.Default.HelpOutline
                                        DateRows.IGNORED -> Icons.Default.RemoveCircleOutline
                                        DateRows.UNCHANGED -> Icons.Default.Check
                                        DateRows.UNREAD -> Icons.Default.HelpOutline
                                    }) },
                                    trailingIcon = { CompactMenuCheck(category == option) },
                                    onClick = { category = option; categoryMenu = false })
                            }
                        }
                    }
                    FilterChip(selected = !session.after, onClick = { session.showAfter(false, result) },
                        label = { Text("Before") }, modifier = Modifier.testTag("dateRepairBefore"))
                    FilterChip(selected = session.after, onClick = { session.showAfter(true, result) },
                        label = { Text("After") }, modifier = Modifier.testTag("dateRepairAfter"))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    CompactScanAction("Select all suggested", Icons.Default.Check, onClick = {
                        session.selectAll(result.rows.filter { it.photo in currentSet && isCurrent(it.photo) }, result)
                    }, enabled = (counts[DateRows.SUGGESTED] ?: 0) > 0)
                    CompactScanAction("Clear", Icons.Default.Close, onClick = { session.clearSelection(result) },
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
                        else -> "Preview only"
                    }),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall)
                    FilledTonalButton(onClick = { reviewOpen = true },
                        enabled = selected.isNotEmpty(), modifier = Modifier.testTag("dateRepairReview"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Review selected")
                    }
                }
                if (session.deferredSelection.isNotEmpty()) Text(
                    "${session.deferredSelection.size} more selections retained for a fresh rescan, not this request.",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("dateRepairDeferred"))
                if (session.after) Text("After simulates selected dates, not a verified change." +
                    if (selected.any { it in manualDays }) " Day-only drafts follow known times." else "",
                    style = MaterialTheme.typography.labelSmall)
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("dateRepairResults"),
                    state = resultsListState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (rows.isEmpty() && category == DateRows.ATTENTION) item {
                        Text("No date discrepancies flagged. Unverified dates and all media remain available in the results filter.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    items(rows, key = { it.photo.uri.toString() }) { row ->
                        val current = row.photo in currentSet && isCurrent(row.photo) && row.status != DateMetadataStatus.STALE
                        DateRepairResultRow(row, row.photo in selected, current, zone, manualDays[row.photo],
                            after = session.after, repairEnabled = repairEnabled, onToggle = {
                                session.toggle(row, current && isCurrent(row.photo), result)
                            },
                            onPreview = {
                                if (session.scan.result === result && current && isCurrent(row.photo)) previewTarget = row
                            },
                            onChooseManual = {
                                if (session.scan.result === result && current && isCurrent(row.photo)) manualTarget = row
                            }, onRemoveManual = {
                                session.removeManualDay(row, current && isCurrent(row.photo), result)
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
            reviewed.filter { it.photo !in manualDays && it.canRefreshIndex() } else emptyList()
        val exact = reviewed.size == selected.size
        val needsRescan = !exact || session.unscannedAdditions > 0 ||
            session.scan.input?.dateCandidates() != key.dateCandidates()
        val approval = if (repairEnabled && !writeBlocked && !needsRescan)
            session.approval()?.takeIf { exact && it.rows == candidates && foreground } else null
        val candidatePhotos = candidates.mapTo(HashSet()) { it.photo }
        AlertDialog(onDismissRequest = { reviewOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("dateRepairReviewDialog"),
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Review date proposals")
                    val countLabel = "${reviewed.size} ${if (reviewed.size == 1) "proposal" else "proposals"}"
                    Text(if (candidates.isNotEmpty()) "$countLabel · " +
                        "${candidates.size} index refresh ${if (candidates.size == 1) "candidate" else "candidates"} · " +
                        "${reviewed.size - candidates.size} preview only" else "$countLabel · preview only",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("dateRepairReviewImpact"))
                    if (repairEnabled && physicalRepairBlocked) Text(
                        "File changes paused. Verify the previous photo repair from Home.",
                        modifier = Modifier.testTag("dateRepairRecoveryBlocked"), style = MaterialTheme.typography.bodySmall)
                    if (repairEnabled && operationBusy && !physicalRepairBlocked) Text(
                        "Another media operation is active. Date proposals remain preview only until it finishes.",
                        style = MaterialTheme.typography.bodySmall)
                    if (approval != null) Text("Android will ask permission for the listed refresh candidates only. Saved sorting decisions are protected.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            text = {
                LazyColumn(Modifier.heightIn(max = 300.dp).testTag("dateRepairReviewList"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        Text(if (candidates.isEmpty() || writeBlocked) "Preview only. No file or indexed date will be changed."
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
                            Text("Full photo access is required for verification; these proposals are preview only.",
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
                        val day = dateRepairPreviewStamp(row.effectiveMs, row.assessment?.suggestedInstant,
                            manualDays[row.photo], true, zone).day
                        Column {
                            Text("${row.photo.name} · ${day ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                            Text("${row.photo.volume} · ${row.photo.path}" +
                                when {
                                    row.photo in candidatePhotos && writeBlocked -> " · Refresh paused"
                                    row.photo in candidatePhotos -> " · Request index refresh (evidence check required)"
                                    row.photo in manualDays -> " · Preview only (manual day)"
                                    repairEnabled && row.refreshPreviewReason() != null -> " · Preview only (${row.refreshPreviewReason()})"
                                    else -> " · Preview only"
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
    manualTarget?.takeIf { result != null && it in result.rows && isCurrent(it.photo) }?.let { row ->
        val initial = (manualDays[row.photo] ?: row.assessment?.original?.day)
            ?.takeIf { it.year >= 1970 && it <= LocalDate.now(zone) }?.let { CalendarRange(it, it) }
        CalendarRangeDialog(initial, zone, onDismiss = { manualTarget = null },
            onApply = { chosen ->
                session.chooseManualDay(row, chosen.start, isCurrent(row.photo), result)
                manualTarget = null
            }, singleDay = true)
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
                                zone: ZoneId, manualDay: LocalDate?, after: Boolean, repairEnabled: Boolean, onToggle: () -> Unit,
                                onPreview: () -> Unit, onChooseManual: () -> Unit, onRemoveManual: () -> Unit) {
    val photo = row.photo
    var expanded by rememberSaveable(photo.uri.toString()) { mutableStateOf(false) }
    val proposal = row.assessment?.suggestedInstant
    val original = row.assessment?.original
    fun date(value: Long?): String = value?.takeIf { it > 0L }?.let {
        Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString()
    } ?: "Unknown"
    val before = date(row.effectiveMs)
    val proposed = (manualDay ?: proposal?.atZone(zone)?.toLocalDate())?.toString()
    val canChooseManual = current && row.status == DateMetadataStatus.READ &&
        row.assessment?.allowsManualPreview == true
    Column(Modifier.fillMaxWidth().testTag("dateRepairRow:${photo.uri}")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .then(if (current) Modifier.clickable(role = Role.Button, onClick = onPreview)
                        .testTag("dateRepairPreview:${photo.uri}")
                        .semantics { contentDescription = "Preview ${photo.name}" }
                    else Modifier)) {
                    if (current) GalleryImage(photo.uri, Modifier.fillMaxSize(), 160, ContentScale.Crop, photo)
                }
                Column(Modifier.weight(1f)) {
                    // Display the date that actually controls the current
                    // timeline. Unselected proposals do not change After.
                    Text(if (after && selected && proposed != null) "$proposed (simulated)" else before,
                        modifier = Modifier.testTag("dateRepairDisplayedDay:${photo.uri}"),
                        style = MaterialTheme.typography.titleMedium)
                    if (proposed != null && (!after || !selected))
                        Text("Proposed: $proposed" + if (selected) " · selected" else "",
                            style = MaterialTheme.typography.labelSmall)
                    if (after && selected && proposed != null)
                        Text("Current: $before", style = MaterialTheme.typography.labelSmall)
                    Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    if (manualDay != null) Text("Manual day only · preview, no inferred time or offset", style = MaterialTheme.typography.labelSmall)
                    Text(row.reason() + (original?.let { " · ${it.source.name.replace('_', ' ').lowercase(java.util.Locale.ROOT)}" } ?: ""),
                        style = MaterialTheme.typography.labelSmall)
                    if (repairEnabled && current && proposal != null && manualDay == null)
                        row.refreshPreviewReason()?.let { reason ->
                            Text("Preview only · $reason", style = MaterialTheme.typography.labelSmall)
                        }
                    if (current && row.moveHistory != null)
                        Text("Earlier indexed date differs", style = MaterialTheme.typography.labelSmall)
                    if (current && row.duplicateHistory != null)
                        Text("Alternative exact-copy date", style = MaterialTheme.typography.labelSmall)
                    Text(if (expanded) "${photo.volume} · ${photo.path}" else photo.path,
                        maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (proposal != null || manualDay != null) Checkbox(checked = selected, onCheckedChange = { onToggle() },
                    enabled = current, modifier = Modifier.testTag("dateRepairSelect:${photo.uri}")
                        .semantics { contentDescription = "Select date suggestion for ${photo.name}" })
            }
            // Both actions use the full row width instead of stacking under
            // the narrow text column. Wrap only when the font/width needs it.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                if (canChooseManual) TextButton(onClick = onChooseManual,
                    modifier = Modifier.testTag("dateRepairManual:${photo.uri}"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (manualDay == null) "Choose preview date" else "Change preview date")
                }
                TextButton(onClick = { expanded = !expanded },
                    modifier = Modifier.testTag("dateRepairSources:${photo.uri}"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (expanded) "Hide date sources" else "Date sources")
                }
            }
            if (expanded) {
                fun stamp(value: Long?): String = value?.takeIf { it > 0L }?.let {
                    val instant = Instant.ofEpochMilli(it).atZone(zone)
                    instant.toLocalDate().toString() + " " +
                        instant.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS XXX", java.util.Locale.ROOT))
                } ?: "Unknown"
                Text("Gallery time zone: ${zone.id}", style = MaterialTheme.typography.labelSmall)
                Text("Indexed capture: ${stamp(photo.captureMs)}", style = MaterialTheme.typography.bodySmall)
                Text("Indexed modified: ${stamp(photo.modifiedMs)}", style = MaterialTheme.typography.bodySmall)
                Text("Imported: ${stamp(photo.addedMs)}", style = MaterialTheme.typography.bodySmall)
                row.descriptorModifiedMs?.let { Text("Provider file modified: ${stamp(it)}", style = MaterialTheme.typography.bodySmall) }
                if (current) row.evidence.forEach { hint ->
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
                if (proposal != null) Text(when {
                    !repairEnabled -> "Proposed field: indexed capture date. Preview only."
                    row.indexProtected -> "Saved sorting state protected at scan time. No index change proposed; rescan after state changes."
                    row.canRefreshIndex() -> "Proposed field: indexed capture date. Potential refresh; exact format and original evidence checked before Android consent."
                    row.refreshPreviewReason() != null -> "Proposed field: indexed capture date. Preview only (${row.refreshPreviewReason()})."
                    else -> "Proposed field: indexed capture date. Preview only."
                },
                    style = MaterialTheme.typography.bodySmall)
                if (canChooseManual && manualDay != null) TextButton(onClick = onRemoveManual,
                    modifier = Modifier.testTag("dateRepairRemoveManual:${photo.uri}"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Remove manual date")
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
