package com.marios.swipephotocleaner.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.DateRepairCategory
import com.marios.swipephotocleaner.core.dateRepairPreviewStamp
import com.marios.swipephotocleaner.core.IndexRefreshResult
import java.time.LocalDate
import com.marios.swipephotocleaner.data.DateRepairReader
import com.marios.swipephotocleaner.data.DateRepairRow
import com.marios.swipephotocleaner.data.DateRepairScan
import com.marios.swipephotocleaner.data.DateMetadataStatus
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.notifiedOperation
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope

internal const val DATE_REFRESH_BATCH_LIMIT = 50

/** Exact review snapshot. No URI grants, persisted approval, or replay. */
internal data class DateRefreshApproval(val scan: DateRepairScan, val input: ScanInput,
    val selected: Set<GalleryPhoto>, val manualDays: Map<GalleryPhoto, LocalDate>,
    val rows: List<DateRepairRow>)

internal data class DateRefreshOutcome(val requested: List<GalleryPhoto>,
    val results: Map<GalleryPhoto, IndexRefreshResult> = emptyMap()) {
    val total: Int get() = requested.size
    val checked: Int get() = results.size
    val verified: Int get() = results.values.count { it == IndexRefreshResult.VERIFIED }
    private fun count(result: IndexRefreshResult) = results.values.count { it == result }
    val summary: String get() = "$verified verified · ${count(IndexRefreshResult.UNCHANGED)} unchanged · " +
        "${count(IndexRefreshResult.NOT_ELIGIBLE) + count(IndexRefreshResult.STALE_OR_UNAVAILABLE)} unavailable · " +
        "${count(IndexRefreshResult.DIFFERENT_DATE)} different date · " +
        "${count(IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED)} time unverified · " +
        "${count(IndexRefreshResult.REQUEST_UNVERIFIED)} unverified · ${total - checked} not attempted"

    fun record(photo: GalleryPhoto, result: IndexRefreshResult): DateRefreshOutcome {
        require(photo in requested && photo !in results)
        return copy(results = results + (photo to result))
    }
}

internal fun DateRepairRow.canRefreshIndex(): Boolean =
    !indexProtected && hasIndexRefreshEvidence()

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

internal fun ScanInput.retainsDateSnapshot(current: ScanInput): Boolean =
    dateScope != null && dateZone != null &&
        dateScope == current.dateScope && dateZone == current.dateZone &&
        photoAccess == current.photoAccess && videoAccess == current.videoAccess &&
        originalAccess == current.originalAccess && current.photos.containsAll(dateCandidates())

/** Activity ViewModel owns the scan, simulation and in-memory progress.
 * Home navigation retains read-only work; explicit cancel/scope changes
 * invalidate it. No durable authorization or process-survival promise. */
internal class DateRepairSession(private val app: Context, private val jobs: CoroutineScope) {
    val scan = RetainedScan<DateRepairScan, Pair<Int, Int>>()
    var unscannedAdditions by mutableIntStateOf(0)
        private set
    var snapshotInvalidated by mutableStateOf(false)
        private set
    var category by mutableStateOf(DateRows.ALL)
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

    var refreshProgress by mutableStateOf<DateRefreshOutcome?>(null)
        private set
    var refreshOutcome by mutableStateOf<DateRefreshOutcome?>(null)
        private set

    fun resetScan() {
        scan.reset()
        selected = emptySet(); manualDays = emptyMap(); after = false
        unscannedAdditions = 0; snapshotInvalidated = false
        category = DateRows.ALL; resultListState = LazyListState()
    }

    private fun invalidateSnapshot() {
        resetScan()
        snapshotInvalidated = true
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
        resetScan()
        return true
    }

    fun updateRefresh(outcome: DateRefreshOutcome) { refreshProgress = outcome }
    fun finishRefresh(outcome: DateRefreshOutcome) {
        refreshProgress = null
        refreshOutcome = outcome
    }
    fun dismissRefreshOutcome() { refreshOutcome = null }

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
        val key = scan.input ?: return
        if (key.photoAccess != photo || key.videoAccess != video || key.originalAccess != original) invalidateSnapshot()
    }

    fun invalidateInput(key: ScanInput) {
        val started = scan.input ?: return
        if (!started.retainsDateSnapshot(key)) invalidateSnapshot()
        else unscannedAdditions = key.dateCandidates().size - started.dateCandidates().size
    }

    fun start(key: ScanInput, photos: List<GalleryPhoto>) {
        // A stale native click after a confirmation or scope change must
        // not crash the screen or start an obsolete scan.
        if (key.photos != photos.toSet() || key.dateScope != dateScope || refreshProgress != null) return
        refreshOutcome = null
        val zone = requireNotNull(key.dateZone)
        resetScan()
        val frozenPhotos = photos.toList()
        scan.start(jobs, key, 0 to 0) { update ->
            notifiedOperation(app, "Checking capture dates", { result: DateRepairScan ->
                "${result.rows.count { it.assessment?.suggestedInstant != null }} suggestions · ${result.rows.count { it.status != DateMetadataStatus.READ }} not checked"
            }) { notice ->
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

    fun toggle(row: DateRepairRow, current: Boolean, expected: DateRepairScan? = scan.result) {
        if (live(row, current, expected) &&
            (row.assessment?.suggestedInstant != null || row.photo in manualDays))
            selected = if (row.photo in selected) selected - row.photo else selected + row.photo
    }

    fun chooseManualDay(row: DateRepairRow, day: LocalDate, current: Boolean,
        expected: DateRepairScan? = scan.result) {
        if (!live(row, current, expected) || row.assessment?.category != DateRepairCategory.NEEDS_REVIEW) return
        val zone = scan.result?.zone ?: return
        if (day > LocalDate.now(zone) || day.year < 1970) return
        if (dateRepairPreviewStamp(row.effectiveMs, null, null, false, zone).day == day) {
            removeManualDay(row, current, expected)
            return
        }
        // Explicit review-only day. Never fill midnight, infer a time or offset,
        // alter valid original metadata, or include it in automatic select-all.
        manualDays = manualDays + (row.photo to day)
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
        return true
    }

    fun clearSelection(expected: DateRepairScan? = scan.result) {
        if (expected != null && scan.result === expected) selected = emptySet()
    }
    fun showAfter(value: Boolean, expected: DateRepairScan? = scan.result) {
        if (expected != null && scan.result === expected) after = value
    }
}
