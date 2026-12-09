package com.marios.swipephotocleaner.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.marios.swipephotocleaner.core.DateRepairScope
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

    fun resetScan() { scan.reset(); selected = emptySet(); after = false }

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

    fun invalidateAccess(photo: MediaAccess, video: MediaAccess) {
        val key = scan.input ?: return
        if (key.photoAccess != photo || key.videoAccess != video) resetScan()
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

    fun toggle(row: DateRepairRow, current: Boolean) {
        if (current && row.status == DateMetadataStatus.READ &&
            row.assessment?.suggestedInstant != null && scan.result?.rows?.contains(row) == true)
            selected = if (row.photo in selected) selected - row.photo else selected + row.photo
    }

    fun selectAll(rows: List<DateRepairRow>) {
        val live = scan.result?.rows?.toHashSet().orEmpty()
        selected = rows.filter { it in live && it.status == DateMetadataStatus.READ &&
            it.assessment?.suggestedInstant != null }.map { it.photo }.toSet()
    }

    fun clearSelection() { selected = emptySet() }
    fun showAfter(value: Boolean) { after = value }
}
