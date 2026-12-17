package com.marios.swipephotocleaner.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.dateRepairPreviewStamp
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.data.RepairDateBatchCounts
import com.marios.swipephotocleaner.data.RepairDateBatchResult
import com.marios.swipephotocleaner.data.RepairDateBatchStop
import java.time.LocalDate
import com.marios.swipephotocleaner.data.DateRepairReader
import com.marios.swipephotocleaner.data.DateRepairRow
import com.marios.swipephotocleaner.data.DateRepairScan
import com.marios.swipephotocleaner.data.DateMetadataStatus
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.MAX_DATE_REPAIR_BATCH
import com.marios.swipephotocleaner.data.notifiedOperation
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope

internal const val DATE_REFRESH_BATCH_LIMIT = MAX_DATE_REPAIR_BATCH

/** Exact review snapshot. No URI grants, persisted approval, or replay. */
internal data class DateRefreshApproval(val scan: DateRepairScan, val input: ScanInput,
    val selected: Set<GalleryPhoto>, val manualDays: Map<GalleryPhoto, LocalDate>,
    val rows: List<DateRepairRow>)

/** Only the exact active preparation can be cancelled. No write has started;
 * cancellation is cooperative at evidence boundaries, not a generic job kill. */
internal data class DateRepairPreparation(val attemptId: Long, val total: Int,
    val cancelRequested: Boolean = false) {
    fun requestCancel(id: Long): DateRepairPreparation =
        if (id == attemptId) copy(cancelRequested = true) else this
}

internal data class DateRefreshOutcome(val requested: List<GalleryPhoto>,
    val results: Map<GalleryPhoto, IndexRefreshResult> = emptyMap(),
    val terminalStop: RepairDateBatchStop? = null) {
    val total: Int get() = requested.size
    val checked: Int get() = results.size
    val verified: Int get() = results.values.count { it == IndexRefreshResult.VERIFIED }
    val stoppedByUser: Boolean get() = terminalStop == RepairDateBatchStop.USER_STOPPED
    val summary: String get() = RepairDateBatchCounts.from(requested.map { photo ->
        when (results[photo]) {
            IndexRefreshResult.VERIFIED -> RepairExecutionResult.VERIFIED
            IndexRefreshResult.UNCHANGED -> RepairExecutionResult.UNCHANGED
            IndexRefreshResult.NOT_ELIGIBLE, IndexRefreshResult.STALE_OR_UNAVAILABLE -> RepairExecutionResult.REFUSED
            IndexRefreshResult.DIFFERENT_DATE, IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED,
            IndexRefreshResult.REQUEST_UNVERIFIED -> RepairExecutionResult.UNRESOLVED
            null -> null
        }
    }).summary

    /** The final coordinator result supersedes provisional progress, including
     * an earlier receipt downgraded after later writes. No inferred success. */
    fun withBatchResult(batch: RepairDateBatchResult): DateRefreshOutcome {
        val expected = requested.map { it.uri.toString() }
        if (batch.receipts.map { it.photoUri } != expected)
            return copy(results = requested.associateWith { IndexRefreshResult.REQUEST_UNVERIFIED },
                terminalStop = RepairDateBatchStop.RECEIPT_MISMATCH)
        return copy(results = requested.zip(batch.receipts).mapNotNull { (photo, receipt) ->
            val result = when (receipt.result) {
                com.marios.swipephotocleaner.core.RepairExecutionResult.VERIFIED -> IndexRefreshResult.VERIFIED
                com.marios.swipephotocleaner.core.RepairExecutionResult.REFUSED -> IndexRefreshResult.STALE_OR_UNAVAILABLE
                com.marios.swipephotocleaner.core.RepairExecutionResult.UNCHANGED -> IndexRefreshResult.UNCHANGED
                com.marios.swipephotocleaner.core.RepairExecutionResult.UNRESOLVED -> IndexRefreshResult.REQUEST_UNVERIFIED
                null -> null
            }
            result?.let { photo to it }
        }.toMap(), terminalStop = batch.stop)
    }

    // Without a terminal receipt after entering execution, do not claim that
    // any item was never attempted or that provisional progress is final.
    fun interrupted(executionEntered: Boolean): DateRefreshOutcome = if (terminalStop != null) this else
        copy(results = if (executionEntered) requested.associateWith { IndexRefreshResult.REQUEST_UNVERIFIED }
            else emptyMap(), terminalStop = RepairDateBatchStop.INTERRUPTED)

    fun record(photo: GalleryPhoto, result: IndexRefreshResult): DateRefreshOutcome {
        require(photo in requested && photo !in results)
        return copy(results = results + (photo to result))
    }
}

internal fun DateRepairRow.canRefreshIndex(): Boolean =
    !indexProtected && hasIndexRefreshEvidence()

/** A correction requires observed supported MIME as well as original evidence. */
internal fun DateRepairRow.isCorrectionCandidate(): Boolean =
    canRefreshIndex() && providerMime == "image/jpeg"

/** Date preview is a frozen read-only snapshot of the actual date scope.
 * Changes outside that scope must not discard previously checked results. */
internal fun ScanInput.dateCandidates(): Set<GalleryPhoto> {
    val scope = dateScope ?: return emptySet()
    val zone = dateZone ?: return emptySet()
    if (scope.from == null && scope.to == null) return photos
    return photos.filterTo(HashSet()) {
        scope.includes(com.marios.swipephotocleaner.core.effectiveGalleryDate(it.captureMs, it.modifiedMs), zone)
    }
}

/** Compare a fresh catalog to the reviewed scope, without authorizing any
 * newly observed row. Incoherent collection identity is never a match. */
internal fun ScanInput.matchesCurrentDateScope(albumScope: SortScope, current: Collection<GalleryPhoto>): Boolean {
    if (dateScope == null || dateZone == null) return false
    val seen = HashSet<Pair<String, Long>>(current.size)
    val inAlbums = HashSet<GalleryPhoto>()
    for (photo in current) {
        if (!seen.add(photo.volume to photo.id)) return false
        if (albumScope.containsFolder(photo.volume, photo.path)) inAlbums.add(photo)
    }
    return copy(photos = inAlbums).dateCandidates() == dateCandidates()
}

internal fun ScanInput.retainsDateSnapshot(current: ScanInput): Boolean =
    dateScope != null && dateZone != null &&
        dateScope == current.dateScope && dateZone == current.dateZone &&
        photoAccess == current.photoAccess && videoAccess == current.videoAccess &&
        originalAccess == current.originalAccess && current.photos.containsAll(dateCandidates())

/** A single explicit rescan waits for a new authoritative catalog revision.
 * Preserve only read-only proposals whose exact row and evidence reappear. */
internal data class DateRescanDraft(
    val input: ScanInput, val afterRevision: Int,
    val rows: Map<GalleryPhoto, DateRepairRow>, val selected: Set<GalleryPhoto>,
    val manualDays: Map<GalleryPhoto, LocalDate>, val category: DateRows, val after: Boolean
) {
    fun matches(key: ScanInput): Boolean =
        input.dateScope == key.dateScope && input.dateZone == key.dateZone &&
            input.photoAccess == key.photoAccess && input.videoAccess == key.videoAccess &&
            input.originalAccess == key.originalAccess

    fun ready(key: ScanInput, revision: Int): Boolean = revision > afterRevision && matches(key)

    val count: Int get() = (selected + manualDays.keys).size

    // Only never-attempted proposals can return after a repair. Even a
    // refused/unchanged receipt is an attempt, not a pending authorization.
    fun withoutAttempted(attempted: Set<GalleryPhoto>): DateRescanDraft = copy(
        rows = rows - attempted, selected = selected - attempted, manualDays = manualDays - attempted)

    fun restore(result: DateRepairScan): DateRescanRestored {
        val valid = if (result.zone != input.dateZone) emptyMap() else
            result.rows.filter { it.status == DateMetadataStatus.READ && rows[it.photo] == it }
                .associateBy { it.photo }
        val today = LocalDate.now(result.zone)
        val manual = manualDays.filter { (photo, day) ->
            valid[photo]?.assessment?.allowsManualPreview == true &&
                day.year >= 1970 && day <= today
        }
        val chosen = selected.filterTo(HashSet()) {
            it in valid && (it in manual || valid[it]?.assessment?.suggestedInstant != null)
        }
        val kept = (chosen + manual.keys).size
        return DateRescanRestored(chosen, manual, kept, (selected + manualDays.keys).size - kept)
    }
}

internal data class DateRescanRestored(
    val selected: Set<GalleryPhoto>, val manualDays: Map<GalleryPhoto, LocalDate>,
    val kept: Int, val dropped: Int
)

/** Activity ViewModel owns the scan, simulation and in-memory progress.
 * Home navigation retains read-only work; explicit cancel/scope changes
 * invalidate it. No durable authorization or process-survival promise. */
internal class DateRepairSession(private val app: Context, private val jobs: CoroutineScope) {
    val scan = RetainedScan<DateRepairScan, Pair<Int, Int>>()
    var unscannedAdditions by mutableIntStateOf(0)
        private set
    var snapshotInvalidated by mutableStateOf(false)
        private set
    var category by mutableStateOf(DateRows.ATTENTION)
    var resultListState by mutableStateOf(LazyListState())
        private set
    var dateScope by mutableStateOf(DateRepairScope())
        private set
    var folders by mutableStateOf(emptySet<String>())
        private set
    var noAlbums by mutableStateOf(false)
        private set
    var allExcept by mutableStateOf(false)
        private set
    var selected by mutableStateOf(emptySet<GalleryPhoto>())
        private set
    var after by mutableStateOf(false)
        private set
    var manualDays by mutableStateOf(emptyMap<GalleryPhoto, LocalDate>())
        private set

    var rescanRequest by mutableStateOf<DateRescanDraft?>(null)
        private set
    var rescanRestored by mutableStateOf<DateRescanRestored?>(null)
        private set

    var refreshProgress by mutableStateOf<DateRefreshOutcome?>(null)
        private set
    var refreshOutcome by mutableStateOf<DateRefreshOutcome?>(null)
        private set
    private var activeRefresh: DateRefreshApproval? = null
    // Detached read-only state, never consulted by approval() or the port.
    private var postRefreshDraft: DateRescanDraft? = null
    val remainingDraftCount: Int get() = postRefreshDraft?.count ?: 0
    var deferredSelection by mutableStateOf(emptySet<GalleryPhoto>())
        private set

    // Invalidate queued UI actions even when a new album scope contains the same files.
    var scanRevision by mutableLongStateOf(0L)
        private set

    var scanCancelled by mutableStateOf(false)
        private set

    fun cancelScan(expectedRevision: Long) {
        if (scanRevision == expectedRevision && scan.result == null && refreshProgress == null &&
            (rescanRequest != null || (scan.input != null && !scan.failed))) {
            resetScan()
            scanCancelled = true
        }
    }

    fun resetScan() {
        activeRefresh = null
        scanRevision++
        scan.reset()
        rescanRequest = null; rescanRestored = null
        postRefreshDraft = null; refreshOutcome = null
        scanCancelled = false
        selected = emptySet(); deferredSelection = emptySet(); manualDays = emptyMap(); after = false
        unscannedAdditions = 0; snapshotInvalidated = false
        category = DateRows.ATTENTION; resultListState = LazyListState()
    }

    private fun invalidateSnapshot() {
        val discarded = rescanRequest?.count ?: 0
        resetScan()
        snapshotInvalidated = true
        if (discarded > 0) rescanRestored = DateRescanRestored(emptySet(), emptyMap(), 0, discarded)
    }

    fun approval(): DateRefreshApproval? {
        val result = scan.result ?: return null
        val input = scan.input ?: return null
        if (input.photoAccess != MediaAccess.FULL || !input.originalAccess || refreshProgress != null || unscannedAdditions != 0) return null
        val chosen = result.rows.filter { it.photo in selected }
        if (chosen.size != selected.size) return null
        val eligible = chosen.filter { it.photo !in manualDays && it.canRefreshIndex() }
        if (eligible.size !in 1..DATE_REFRESH_BATCH_LIMIT) return null
        return DateRefreshApproval(result, input, selected.toSet(), manualDays.toMap(), eligible)
    }

    fun beginRefresh(approval: DateRefreshApproval): Boolean {
        if (scan.result !== approval.scan || approval != this.approval()) return false
        refreshOutcome = null
        refreshProgress = DateRefreshOutcome(approval.rows.map { it.photo })
        // The confirmation cannot be reused, even if Android does nothing.
        // Capture only a detached read-only draft before clearing the scan.
        val draft = createRescanDraft(approval.scan, approval.input, 0)
        resetScan()
        postRefreshDraft = draft
        activeRefresh = approval
        return true
    }

    // The scan was consumed deliberately. A normal permission/catalog
    // refresh on return from Android is not a new approval.
    fun isActiveRefresh(approval: DateRefreshApproval): Boolean =
        activeRefresh === approval && refreshProgress != null

    fun updateRefresh(outcome: DateRefreshOutcome) { refreshProgress = outcome }
    fun finishRefresh(outcome: DateRefreshOutcome) {
        activeRefresh = null
        postRefreshDraft = postRefreshDraft?.withoutAttempted(outcome.results.keys)
        refreshProgress = null
        refreshOutcome = outcome
    }

    /** Explicitly requests a NEW catalog and scan. The result is not an
     * executable approval, even when every old draft survives revalidation. */
    fun requestPostRefreshRescan(expected: DateRefreshOutcome, revision: Int): Boolean {
        if (refreshOutcome !== expected || refreshProgress != null) return false
        val draft = postRefreshDraft?.copy(afterRevision = revision)
        resetScan()
        rescanRequest = draft
        return true
    }

    fun clear() {
        resetScan()
        dateScope = DateRepairScope()
        folders = emptySet()
        noAlbums = false
        allExcept = false
    }

    fun changeDates(value: DateRepairScope) {
        if (dateScope != value) { resetScan(); dateScope = value }
    }

    fun changeAlbums(value: Set<String>, none: Boolean, except: Boolean = false) {
        if (folders != value || noAlbums != none || allExcept != except) {
            resetScan(); folders = value.toSet(); noAlbums = none; allExcept = except
        }
    }

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        val key = scan.input ?: rescanRequest?.input ?: return
        if (key.photoAccess != photo || key.videoAccess != video || key.originalAccess != original) invalidateSnapshot()
    }

    fun invalidateUnavailable(missing: (GalleryPhoto) -> Boolean) {
        if (scan.input?.dateCandidates()?.any(missing) == true) invalidateSnapshot()
    }

    fun invalidateInput(key: ScanInput) {
        val started = scan.input ?: return
        if (!started.retainsDateSnapshot(key)) invalidateSnapshot()
        else unscannedAdditions = key.dateCandidates().size - started.dateCandidates().size
    }

    private fun createRescanDraft(expected: DateRepairScan, input: ScanInput, revision: Int): DateRescanDraft {
        val picks = selected + deferredSelection
        val chosen = picks + manualDays.keys
        return DateRescanDraft(input, revision,
            expected.rows.filter { it.photo in chosen }.associateBy { it.photo },
            picks.toSet(), manualDays.toMap(), category, after)
    }

    fun requestRescan(expected: DateRepairScan, revision: Int): Boolean {
        val input = scan.input ?: return false
        if (scan.result !== expected || refreshProgress != null) return false
        val draft = createRescanDraft(expected, input, revision)
        resetScan()
        rescanRequest = draft
        return true
    }

    fun resumeRescan(key: ScanInput, photos: List<GalleryPhoto>, revision: Int, expectedRevision: Long) {
        if (scanRevision != expectedRevision || scan.input != null) return
        val draft = rescanRequest ?: return
        if (!draft.matches(key)) { invalidateSnapshot(); return }
        if (draft.ready(key, revision)) start(key, photos, expectedRevision, draft)
    }

    /** A failed rescan keeps the old draft, but Retry requests another fresh
     * catalog rather than silently reusing failed input or restoring stale rows. */
    fun retryFailedRescan(expectedRevision: Long, revision: Int): Boolean {
        val draft = rescanRequest ?: return false
        if (scanRevision != expectedRevision || !scan.failed || refreshProgress != null) return false
        resetScan()
        rescanRequest = draft.copy(afterRevision = revision)
        return true
    }

    fun start(key: ScanInput, photos: List<GalleryPhoto>, expectedRevision: Long, draft: DateRescanDraft? = null) {
        // A stale native click after a confirmation or scope change must
        // not crash the screen or start an obsolete scan.
        if (scanRevision != expectedRevision || key.photos != photos.toSet() ||
            key.dateScope != dateScope || refreshProgress != null || rescanRequest !== draft ||
            (draft != null && !draft.matches(key)) ||
            (scan.input != null && !scan.failed)) return
        val zone = key.dateZone ?: return
        refreshOutcome = null
        resetScan()
        // Retain the draft until successful publication or explicit invalidation.
        rescanRequest = draft
        val frozenPhotos = photos.toList()
        scan.start(jobs, key, 0 to 0, onPublished = { result ->
            if (draft != null) {
                val restored = draft.restore(result)
                selected = restored.selected
                manualDays = restored.manualDays
                after = draft.after
                category = draft.category.takeIf { choice ->
                    choice == DateRows.ALL || choice == DateRows.ATTENTION || result.rows.any { choice.includes(it) }
                } ?: DateRows.ATTENTION
                rescanRestored = restored
                rescanRequest = null
            }
        }) { update ->
            val exactRevision = scanRevision
            notifiedOperation(app, "Checking capture dates", { result: DateRepairScan ->
                "${result.rows.count { it.assessment?.suggestedInstant != null }} suggestions · ${result.rows.count { it.status != DateMetadataStatus.READ }} not checked"
            }, onCancel = { cancelScan(exactRevision) }) { notice ->
                DateRepairReader(app).scan(frozenPhotos, requireNotNull(key.dateScope), zone) { done, total ->
                    update(done to total)
                    notice.progress("Reading capture dates", done, total)
                }
            }
        }
    }

    // Identical rows can be published by a later scan. An old UI event
    // must not change the new scan's preview selection or manual drafts.
    private fun live(row: DateRepairRow, current: Boolean, expected: DateRepairScan?): Boolean =
        current && expected != null && scan.result === expected &&
            row.status == DateMetadataStatus.READ && row in expected.rows

    fun toggleCorrection(row: DateRepairRow, current: Boolean, expected: DateRepairScan?) {
        val input = scan.input ?: return
        if (!live(row, current, expected) || !row.isCorrectionCandidate() ||
            input.photoAccess != MediaAccess.FULL || !input.originalAccess) return
        deferredSelection = deferredSelection - row.photo
        selected = if (row.photo in selected) selected - row.photo else selected + row.photo
    }

    fun selectCorrections(rows: List<DateRepairRow>, expected: DateRepairScan?) {
        val input = scan.input ?: return
        if (expected == null || scan.result !== expected ||
            input.photoAccess != MediaAccess.FULL || !input.originalAccess) return
        val live = expected.rows.toHashSet()
        deferredSelection = emptySet()
        selected = rows.filter { it in live && it.isCorrectionCandidate() }.mapTo(HashSet()) { it.photo }
    }

    // Legacy detached-draft APIs retained temporarily while migrating tests.
    fun toggle(row: DateRepairRow, current: Boolean, expected: DateRepairScan? = scan.result) {
        if (live(row, current, expected) &&
            (row.assessment?.suggestedInstant != null || row.photo in manualDays)) {
            deferredSelection = deferredSelection - row.photo
            selected = if (row.photo in selected) selected - row.photo else selected + row.photo
        }
    }

    fun chooseManualDay(row: DateRepairRow, day: LocalDate, current: Boolean,
        expected: DateRepairScan? = scan.result) {
        if (!live(row, current, expected) || row.assessment?.allowsManualPreview != true) return
        val zone = scan.result?.zone ?: return
        if (day > LocalDate.now(zone) || day.year < 1970) return
        if (dateRepairPreviewStamp(row.effectiveMs, null, null, false, zone).day == day) {
            removeManualDay(row, current, expected)
            return
        }
        // Explicit review-only day. Never fill midnight, infer a time or offset,
        // alter valid original metadata, or include it in automatic select-all.
        manualDays = manualDays + (row.photo to day)
        deferredSelection = deferredSelection - row.photo
        selected = selected + row.photo
    }

    fun removeManualDay(row: DateRepairRow, current: Boolean,
        expected: DateRepairScan? = scan.result) {
        if (!live(row, current, expected) || row.photo !in manualDays) return
        manualDays = manualDays - row.photo
        selected = selected - row.photo
    }

    fun selectAll(rows: List<DateRepairRow>, expected: DateRepairScan? = scan.result) {
        if (expected == null || scan.result !== expected) return
        val live = expected.rows.toHashSet()
        val current = rows.filter { it in live && it.status == DateMetadataStatus.READ }
        val allowed = current.mapTo(HashSet()) { it.photo }
        deferredSelection = emptySet()
        selected = selected.filterTo(HashSet()) { it in manualDays && it in allowed } +
            current.filter { it.assessment?.suggestedInstant != null }.map { it.photo }
    }

    /** Reduce an oversized reviewed selection explicitly, never submit it.
     * Preserve selected preview-only/manual rows and the exact review order.
     * A stale review must not alter a newer scan or selection. */
    fun keepFirstRefreshBatch(reviewScan: DateRepairScan, reviewed: List<DateRepairRow>): Boolean {
        if (scan.result !== reviewScan || refreshProgress != null) return false
        val chosen = reviewScan.rows.filter { it.photo in selected }
        if (chosen.size != selected.size || reviewed != chosen) return false
        val eligible = chosen.filter { it.photo !in manualDays && it.canRefreshIndex() }
        if (eligible.size <= DATE_REFRESH_BATCH_LIMIT) return false
        val overflow = eligible.drop(DATE_REFRESH_BATCH_LIMIT).mapTo(HashSet()) { it.photo }
        selected = selected - overflow
        deferredSelection = deferredSelection + overflow
        return true
    }

    fun clearSelection(expected: DateRepairScan? = scan.result) {
        if (expected != null && scan.result === expected) {
            selected = emptySet()
            deferredSelection = emptySet()
        }
    }
    fun showAfter(value: Boolean, expected: DateRepairScan? = scan.result) {
        if (expected != null && scan.result === expected) after = value
    }
}
