package com.marios.swipephotocleaner.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.DateRepairCategory
import com.marios.swipephotocleaner.core.dateRepairPreviewStamp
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

/** Activity ViewModel owns the scan and simulation, never a file write or
 * durable authorization. Explicit exit/scope changes cancel the old session. */
internal class DateRepairSession(private val app: Context, private val jobs: CoroutineScope) {
    val scan = RetainedScan<DateRepairScan, Pair<Int, Int>>()
    var dateScope by mutableStateOf(DateRepairScope())
        private set
    var folders by mutableStateOf(emptySet<String>())
        private set
    var noAlbums by mutableStateOf(false)
        private set
    var selected by mutableStateOf(emptySet<GalleryPhoto>())
        private set
    var after by mutableStateOf(false)
        private set
    var manualDays by mutableStateOf(emptyMap<GalleryPhoto, LocalDate>())
        private set

    fun resetScan() { scan.reset(); selected = emptySet(); manualDays = emptyMap(); after = false }

    fun clear() {
        resetScan()
        dateScope = DateRepairScope()
        folders = emptySet()
        noAlbums = false
    }

    fun changeDates(value: DateRepairScope) {
        if (dateScope != value) { resetScan(); dateScope = value }
    }

    fun changeAlbums(value: Set<String>, none: Boolean) {
        if (folders != value || noAlbums != none) {
            resetScan(); folders = value.toSet(); noAlbums = none
        }
    }

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess, original: Boolean) {
        val key = scan.input ?: return
        if (key.photoAccess != photo || key.videoAccess != video || key.originalAccess != original) resetScan()
    }

    fun invalidateInput(key: ScanInput) {
        if (scan.input != null && scan.input != key) resetScan()
    }

    fun start(key: ScanInput, photos: List<GalleryPhoto>) {
        require(key.photos == photos.toSet() && key.dateScope == dateScope)
        val zone = requireNotNull(key.dateZone)
        resetScan()
        scan.start(jobs, key, 0 to 0) { update ->
            notifiedOperation(app, "Checking capture dates", { result: DateRepairScan ->
                "${result.rows.count { it.assessment?.suggestedInstant != null }} suggestions · ${result.rows.count { it.status != DateMetadataStatus.READ }} not checked"
            }) { notice ->
                DateRepairReader(app).scan(photos, requireNotNull(key.dateScope), zone) { done, total ->
                    update(done to total)
                    notice.progress("Reading capture dates", done, total)
                }
            }
        }
    }

    private fun live(row: DateRepairRow, current: Boolean): Boolean =
        current && row.status == DateMetadataStatus.READ && scan.result?.rows?.contains(row) == true

    fun toggle(row: DateRepairRow, current: Boolean) {
        if (live(row, current) &&
            (row.assessment?.suggestedInstant != null || row.photo in manualDays))
            selected = if (row.photo in selected) selected - row.photo else selected + row.photo
    }

    fun chooseManualDay(row: DateRepairRow, day: LocalDate, current: Boolean) {
        if (!live(row, current) || row.assessment?.category != DateRepairCategory.NEEDS_REVIEW) return
        val zone = scan.result?.zone ?: return
        if (day > LocalDate.now(zone) || day.year < 1970) return
        if (dateRepairPreviewStamp(row.effectiveMs, null, null, false, zone).day == day) {
            removeManualDay(row)
            return
        }
        // Explicit review-only day. Never fill midnight, infer a time or offset,
        // alter valid original metadata, or include it in automatic select-all.
        manualDays = manualDays + (row.photo to day)
        selected = selected + row.photo
    }

    fun removeManualDay(row: DateRepairRow) {
        manualDays = manualDays - row.photo
        selected = selected - row.photo
    }

    fun selectAll(rows: List<DateRepairRow>) {
        val live = scan.result?.rows?.toHashSet().orEmpty()
        val current = rows.filter { it in live && it.status == DateMetadataStatus.READ }
        val allowed = current.mapTo(HashSet()) { it.photo }
        selected = selected.filterTo(HashSet()) { it in manualDays && it in allowed } +
            current.filter { it.assessment?.suggestedInstant != null }.map { it.photo }
    }

    fun clearSelection() { selected = emptySet() }
    fun showAfter(value: Boolean) { after = value }
}
