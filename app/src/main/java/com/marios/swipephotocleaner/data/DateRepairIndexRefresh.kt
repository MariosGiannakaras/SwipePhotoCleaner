package com.marios.swipephotocleaner.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.marios.swipephotocleaner.core.DATE_INDEX_REFRESH_ENABLED
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.indexRefreshTarget
import com.marios.swipephotocleaner.core.mediaStoreSecondsToMillis
import com.marios.swipephotocleaner.core.verifiedIndexRefreshResult
import java.io.File
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** One explicit, bounded index-only attempt. No content/EXIF/mtime writes,
 * provider column updates, copy/delete, grant acquisition or automatic retry.
 * Caller must serialize with media mutations, reject pending/locked sources,
 * require a freshly reviewed selection and refresh the gallery afterward.
 * Native and release evidence remains required before distribution. */
internal class DateRepairIndexRefresh(private val context: Context) {
    private val catalog = MediaCatalog(context)
    private val resolver = context.contentResolver

    private data class FileIdentity(val device: Long, val inode: Long, val size: Long,
        val modified: Long, val changed: Long)
    private data class IndexedFile(val photo: GalleryPhoto, val absolutePath: String,
        val fileIdentity: FileIdentity)

    suspend fun refresh(row: DateRepairRow, zone: ZoneId, indexOwner: String,
        stillApproved: () -> Boolean): IndexRefreshResult =
        withContext(Dispatchers.IO) {
            // Defense in depth: no provider reads or scan dispatch from this
            // engine while the release capability remains unverified.
            if (!DATE_INDEX_REFRESH_ENABLED) return@withContext IndexRefreshResult.NOT_ELIGIBLE
            val expected = indexRefreshTarget(row.assessment, row.xmpIncomplete)
            val photo = row.photo
            if (expected == null || row.status != DateMetadataStatus.READ || photo.kind != MediaKind.PHOTO ||
                !photo.sizeKnown || photo.size <= 0L)
                return@withContext IndexRefreshResult.NOT_ELIGIBLE
            var requested = false
            try {
                if (!stillApproved() || !catalog.matchesCurrent(photo)) return@withContext IndexRefreshResult.STALE_OR_UNAVAILABLE
                val before = indexedFile(photo)?.takeIf { it.photo == photo }
                    ?: return@withContext IndexRefreshResult.STALE_OR_UNAVAILABLE
                val original = hashOriginalMedia(resolver, photo)
                    ?: return@withContext IndexRefreshResult.STALE_OR_UNAVAILABLE
                // Re-read original metadata instead of trusting a displayed proposal.
                val fresh = DateRepairReader(context).scan(listOf(photo), DateRepairScope(), zone,
                    includeHistory = false) { _, _ -> }
                    .rows.singleOrNull()
                if (fresh == null || fresh.status != DateMetadataStatus.READ ||
                    indexRefreshTarget(fresh.assessment, fresh.xmpIncomplete) != expected ||
                    indexedFile(photo) != before || !catalog.matchesCurrent(photo) ||
                    hashOriginalMedia(resolver, photo) != original ||
                    indexedFile(photo) != before || !catalog.matchesCurrent(photo))
                    return@withContext IndexRefreshResult.STALE_OR_UNAVAILABLE
                currentCoroutineContext().ensureActive()
                if (!stillApproved() || !descriptorMatches(before) || indexedFile(photo) != before ||
                    !catalog.matchesCurrent(photo) || !stillApproved())
                    return@withContext IndexRefreshResult.STALE_OR_UNAVAILABLE
                // Scanner callbacks are advisory. A timeout does not cancel the OS
                // request. The process-wide fence must survive cancellation of
                // this waiter; a late response releases it but proves no repair.
                val callback = withTimeoutOrNull(20_000L) {
                    suspendCancellableCoroutine<Pair<String?, Uri?>?> { continuation ->
                        if (!continuation.isActive || !stillApproved()) {
                            if (continuation.isActive) continuation.resume(null)
                            return@suspendCancellableCoroutine
                        }
                        val token = MediaBatchRuntime.beginIndexRequest(indexOwner)
                        if (token == null) {
                            continuation.resume(null)
                            return@suspendCancellableCoroutine
                        }
                        // Mark before the API call. A synchronous exception after
                        // possible dispatch cannot prove the OS did not start.
                        requested = true
                        val delivered = AtomicBoolean(false)
                        MediaScannerConnection.scanFile(context, arrayOf(before.absolutePath), null) { path, uri ->
                            if (delivered.compareAndSet(false, true)) {
                                MediaBatchRuntime.completeIndexRequest(indexOwner, token)
                                if (continuation.isActive) continuation.resume(path to uri)
                            }
                        }
                    }
                } ?: return@withContext if (requested) IndexRefreshResult.REQUEST_UNVERIFIED
                    else IndexRefreshResult.STALE_OR_UNAVAILABLE
                if (callback.first != before.absolutePath || callback.second != photo.uri)
                    return@withContext IndexRefreshResult.REQUEST_UNVERIFIED
                val after = indexedFile(photo)
                    ?: return@withContext IndexRefreshResult.REQUEST_UNVERIFIED
                if (after.absolutePath != before.absolutePath || after.fileIdentity != before.fileIdentity ||
                    after.photo.addedMs != photo.addedMs || !descriptorMatches(after) ||
                    !catalog.matchesCurrent(after.photo) ||
                    hashOriginalMedia(resolver, after.photo) != original ||
                    indexedFile(photo) != after || !catalog.matchesCurrent(after.photo) ||
                    !descriptorMatches(after))
                    return@withContext IndexRefreshResult.REQUEST_UNVERIFIED
                verifiedIndexRefreshResult(photo.captureMs, after.photo.captureMs, expected, zone)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requested) IndexRefreshResult.REQUEST_UNVERIFIED else IndexRefreshResult.STALE_OR_UNAVAILABLE
            }
        }

    private fun identity(stat: StructStat): FileIdentity? =
        if (OsConstants.S_ISREG(stat.st_mode) && stat.st_ino > 0L)
            FileIdentity(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime, stat.st_ctime)
        else null

    /** A path suffix and matching length alone do not prove that the path
     * denotes the URI's file. Reject different FUSE/provider views, offsets,
     * redacted streams and virtual descriptors rather than guessing. */
    private fun descriptorMatches(file: IndexedFile): Boolean {
        val original = MediaStore.setRequireOriginal(file.photo.uri)
        val asset = if (Build.VERSION.SDK_INT >= 31) {
            val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
            resolver.openTypedAssetFileDescriptor(original, "*/*", options)
        } else resolver.openAssetFileDescriptor(original, "r")
        return asset?.use {
            it.startOffset == 0L && (it.declaredLength == -1L || it.declaredLength == file.photo.size) &&
                identity(Os.fstat(it.fileDescriptor)) == file.fileIdentity
        } == true
    }

    /** Read the exact current provider row and its provider-supplied path.
     * Permit only a regular, canonical, locally accessible file with matching
     * path/name/size and stable row incarnation; do not reconstruct a path or
     * search by filename. Unsupported or redacted paths fail closed. */
    private fun indexedFile(photo: GalleryPhoto): IndexedFile? {
        if (mediaKindForUri(photo.uri) != photo.kind ||
            mediaReadAccess(context, photo.kind) != MediaAccess.FULL ||
            photo.databaseVersion == null || photo.addedGeneration == null ||
            mediaDatabaseVersion(context, photo.volume) != photo.databaseVersion) return null
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.GENERATION_ADDED,
            MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.DATA)
        return resolver.query(photo.uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            fun number(index: Int): Long? = if (cursor.isNull(index)) null else cursor.getLong(index)
            if (number(0) != photo.id || cursor.getString(1) != photo.volume ||
                cursor.getString(2) != photo.path || cursor.getString(3) != photo.name ||
                number(4) != photo.size || number(5) != photo.addedGeneration ||
                number(6) != 0L || number(7) != 0L) return@use null
            val updated = photo.copy(captureMs = number(8)?.takeIf { it > 0L },
                modifiedMs = mediaStoreSecondsToMillis(number(9)),
                addedMs = mediaStoreSecondsToMillis(number(10)),
                generation = number(11)?.takeIf { it > 0L })
            val raw = cursor.getString(12) ?: return@use null
            val file = File(raw)
            if (!file.isAbsolute || file.canonicalPath != raw || file.name != photo.name ||
                !raw.endsWith("/" + photo.path.trim('/') + "/" + photo.name) ||
                cursor.moveToNext() || mediaDatabaseVersion(context, photo.volume) != photo.databaseVersion)
                return@use null
            val stat = identity(Os.stat(raw)) ?: return@use null
            if (stat.size != photo.size) return@use null
            IndexedFile(updated, raw, stat)
        }
    }
}
