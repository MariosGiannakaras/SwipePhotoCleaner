package com.marios.swipephotocleaner.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import androidx.exifinterface.media.ExifInterface
import com.marios.swipephotocleaner.core.CaptureEvidence
import com.marios.swipephotocleaner.core.DateRepairAssessment
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.assessCaptureDay
import com.marios.swipephotocleaner.core.effectiveGalleryDate
import com.marios.swipephotocleaner.core.indexedDayChangedAfterMove
import com.marios.swipephotocleaner.core.indexRefreshTarget
import com.marios.swipephotocleaner.core.DateRefreshCandidateBlock
import com.marios.swipephotocleaner.core.dateRefreshCandidateBlock
import com.marios.swipephotocleaner.core.filenameCaptureHint
import com.marios.swipephotocleaner.core.parseContainerDate
import com.marios.swipephotocleaner.core.parseExifCapture
import com.marios.swipephotocleaner.core.parseExifNonOriginal
import java.time.ZoneId
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class DateMetadataStatus { READ, UNAVAILABLE, STALE }
internal data class DateRepairRow(
    val photo: GalleryPhoto, val effectiveMs: Long?, val evidence: List<CaptureEvidence>,
    val assessment: DateRepairAssessment?, val status: DateMetadataStatus,
    val descriptorModifiedMs: Long? = null, val xmpIncomplete: Boolean = false,
    val moveHistory: MoveDateEvidence? = null,
    val duplicateHistory: DuplicateDateEvidence? = null,
    val indexProtected: Boolean = false,
    val providerMime: String? = null
) {
    fun refreshCandidateBlock(): DateRefreshCandidateBlock? = dateRefreshCandidateBlock(
        photo.kind == MediaKind.PHOTO, photo.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY,
        photo.name, photo.sizeKnown, photo.size, providerMime)

    fun hasIndexRefreshEvidence(): Boolean =
        status == DateMetadataStatus.READ && refreshCandidateBlock() == null &&
            indexRefreshTarget(assessment, xmpIncomplete) != null
}
internal data class DateRepairScan(
    val rows: List<DateRepairRow>, val excludedOutsideRange: Int, val excludedUndated: Int,
    val zone: ZoneId
)

/** Scope the expensive reads before touching any file. Caller supplies the
 * accessible album snapshot; this reader does not bypass catalog permissions.
 * No grants, mutations, metadata persistence, or location parsing. */
internal class DateRepairReader(private val context: Context) {
    private val catalog = MediaCatalog(context)
    suspend fun scan(photos: List<GalleryPhoto>, scope: DateRepairScope, zone: ZoneId,
                     includeHistory: Boolean = true,
                     progress: suspend (done: Int, total: Int) -> Unit): DateRepairScan =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            require(photos.map { it.uri }.distinct().size == photos.size) { "Duplicate scan input" }
            val candidates = ArrayList<Pair<GalleryPhoto, Long?>>()
            var outside = 0
            var undated = 0
            for (photo in photos) {
                job.ensureActive()
                val effective = effectiveGalleryDate(photo.captureMs, photo.modifiedMs)
                if (scope.includes(effective, zone)) candidates += photo to effective
                else if (effective == null) undated++ else outside++
            }
            progress(0, candidates.size)
            if (candidates.isEmpty()) return@withContext DateRepairScan(emptyList(), outside, undated, zone)
            // Bound both the metadata I/O and historical lookups to the actual
            // scan scope. Keep chunks below SQLite's conservative bind limit;
            // original-only preflight never reads unrelated date history.
            val history = HashMap<String, MoveDateEvidence>()
            val duplicateHistory = HashMap<String, DuplicateDateEvidence>()
            if (includeHistory) {
                val dao = AppDatabase.get(context).dao()
                for (chunk in candidates.chunked(400)) {
                    job.ensureActive()
                    val uris = chunk.map { it.first.uri.toString() }
                    dao.moveDateEvidenceForUris(uris).forEach { history[it.photoUri] = it }
                    dao.duplicateDateEvidenceForUris(uris).forEach { duplicateHistory[it.photoUri] = it }
                }
            }
            val today = LocalDate.now(zone)
            val rows = ArrayList<DateRepairRow>(candidates.size)
            for ((index, item) in candidates.withIndex()) {
                job.ensureActive()
                val (photo, effective) = item
                val row = try {
                    if (!catalog.matchesCurrent(photo)) stale(photo, effective)
                    else {
                        val metadata = readMetadata(photo)
                        val evidence = metadata.evidence + listOfNotNull(filenameCaptureHint(photo.name))
                        val baseline = history[photo.uri.toString()]?.takeIf {
                            it.sourceVersion == photo.databaseVersion && it.sourceAddedGeneration == photo.addedGeneration &&
                                indexedDayChangedAfterMove(it.beforeCaptureMs, it.beforeModifiedMs,
                                    photo.captureMs, photo.modifiedMs, zone)
                        }
                        // A prior external date is never auto-promoted to capture.
                        // Hash only changed-date candidates; inaccessible or different
                        // readable content cannot corroborate historical observations.
                        val verifiedHistory = if (baseline == null) null else try {
                            baseline.takeIf { hashReadableMediaView(context.contentResolver, photo.uri) == it.streamSha256 }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                        val duplicate = duplicateHistory[photo.uri.toString()]?.takeIf {
                            it.sourceVersion == photo.databaseVersion && it.sourceAddedGeneration == photo.addedGeneration &&
                                it.differsFrom(effective, zone)
                        }
                        val verifiedDuplicate = if (duplicate == null) null else
                            duplicate.takeIf { hashOriginalMedia(context.contentResolver, photo) == it.originalSha256 }
                        job.ensureActive()
                        val assessment = assessCaptureDay(effective, evidence, zone, today,
                            xmpIncomplete = metadata.xmpIncomplete)
                        // Only potential physical proposals need the extra provider MIME query.
                        // A missing MIME remains unknown; exact preflight still fails closed.
                        val mime = if (indexRefreshTarget(assessment, metadata.xmpIncomplete) != null &&
                            dateRefreshCandidateBlock(photo.kind == MediaKind.PHOTO,
                                photo.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY,
                                photo.name, photo.sizeKnown, photo.size, null) == null)
                            readProviderMime(photo) else null
                        if (!catalog.matchesCurrent(photo)) stale(photo, effective)
                        else DateRepairRow(photo, effective, evidence,
                            assessment, DateMetadataStatus.READ,
                            metadata.descriptorModifiedMs, metadata.xmpIncomplete, verifiedHistory, verifiedDuplicate,
                            providerMime = mime)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    DateRepairRow(photo, effective, emptyList(), null, DateMetadataStatus.UNAVAILABLE)
                }
                rows += row
                progress(index + 1, candidates.size)
            }
            // Keep protected rows visible and selectable for simulation, but
            // do not present them as actionable refreshes in the review.
            // Query only proposed rows, not all gallery/decision history.
            // 200 * three URI bind lists stays below 999 SQLite variables.
            if (includeHistory) {
                val proposed = rows.indices.filter { rows[it].hasIndexRefreshEvidence() }
                if (proposed.isNotEmpty()) {
                    val dao = AppDatabase.get(context).dao()
                    for (chunk in proposed.chunked(200)) {
                        job.ensureActive()
                        val photos = chunk.map { rows[it].photo }
                        val protectedUris = dao.dateRefreshProtectedUris(photos.map { it.uri.toString() }).toHashSet()
                        val anchors = dao.dateRefreshProtectedAnchors(photos.map { it.id }.distinct())
                            .groupBy { it.anchorId }
                        for (index in chunk) {
                            val row = rows[index]
                            if (row.photo.uri.toString() in protectedUris ||
                                anchors[row.photo.id].orEmpty().any { it.anchorVolume == null || it.anchorVolume == row.photo.volume })
                                rows[index] = row.copy(indexProtected = true)
                        }
                    }
                }
            }
            job.ensureActive()
            DateRepairScan(rows, outside, undated, zone)
        }

    private fun readProviderMime(photo: GalleryPhoto): String? = try {
        context.contentResolver.query(photo.uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) null else {
                val mime = cursor.getString(0)?.takeIf { it.isNotBlank() }
                mime.takeUnless { cursor.moveToNext() }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun stale(photo: GalleryPhoto, effective: Long?) =
        DateRepairRow(photo, effective, emptyList(), null, DateMetadataStatus.STALE)

    private data class MetadataRead(val evidence: List<CaptureEvidence>,
        val descriptorModifiedMs: Long?, val xmpIncomplete: Boolean = false)

    private fun readMetadata(photo: GalleryPhoto): MetadataRead {
        val resolver = context.contentResolver
        // Request original media FORMAT without requiring unredacted location.
        // EXIF date fields are not location metadata. Never read GPS tags.
        val asset = if (Build.VERSION.SDK_INT >= 31) {
            val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
            resolver.openTypedAssetFileDescriptor(photo.uri, "*/*", options)
        } else resolver.openAssetFileDescriptor(photo.uri, "r")
        return requireNotNull(asset) { "Media descriptor unavailable" }.use { descriptor ->
            // Descriptor stat may represent a provider view, not an independently
            // proven original file. Never use mtime as original capture evidence.
            val modified = runCatching {
                val stat = Os.fstat(descriptor.fileDescriptor)
                if (OsConstants.S_ISREG(stat.st_mode) && stat.st_mtime > 0L)
                    Math.multiplyExact(stat.st_mtime, 1000L) else null
            }.getOrNull()
            if (photo.kind == MediaKind.VIDEO) {
                val retriever = MediaMetadataRetriever()
                try {
                    if (descriptor.length >= 0L)
                        retriever.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
                    else {
                        require(descriptor.startOffset == 0L)
                        retriever.setDataSource(descriptor.fileDescriptor)
                    }
                    MetadataRead(listOfNotNull(parseContainerDate(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))), modified)
                } finally { retriever.release() }
            } else descriptor.createInputStream().use { input ->
                val exif = ExifInterface(input)
                val original = parseExifCapture(
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
                val digitized = parseExifNonOriginal(
                    exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
                    exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED), digitized = true)
                val modifiedHint = parseExifNonOriginal(
                    exif.getAttribute(ExifInterface.TAG_DATETIME),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
                    exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME), digitized = false)
                val xmp = exif.getAttributeBytes(ExifInterface.TAG_XMP)
                val hints = if (xmp == null) emptyList() else readXmpDateHints(xmp)
                MetadataRead(listOfNotNull(original, digitized, modifiedHint) + hints.orEmpty(), modified, hints == null)
            }
        }
    }
}
