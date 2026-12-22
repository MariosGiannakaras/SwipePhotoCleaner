package com.marios.swipephotocleaner.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.dateRefreshJpegName
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.awaitReindexQuietWitness
import com.marios.swipephotocleaner.core.mediaStoreSecondsToMillis
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Read-only evidence for bounded repair. Independently hash the canonical
 * direct path and require-original provider descriptor. A transient provider
 * mount device ID is not a persistent file identity (observed in D24 #5).
 * Never assume equal length alone proves identity, or acquire a write grant. */
internal class RepairEvidenceReader(private val context: Context) {
    private val resolver = context.contentResolver

    private data class Row(
        val id: Long, val volume: String, val folder: String, val name: String,
        val path: String, val mime: String, val version: String, val addedGeneration: Long,
        val generation: Long, val addedMs: Long, val rawCaptureMs: Long?,
        val modifiedMs: Long, val size: Long
    )

    suspend fun read(uri: Uri): RepairFileEvidence? = read(uri) {}

    // Fixed refusal stage labels for synthetic probes, from the original
    // read-only attempt. All production callers use the no-op observer.
    internal suspend fun read(uri: Uri, onRefusal: (String) -> Unit): RepairFileEvidence? = withContext(Dispatchers.IO) {
        fun refused(reason: String): RepairFileEvidence? {
            onRefusal(reason)
            return null
        }
        try {
            currentCoroutineContext().ensureActive()
            if (mediaKindForUri(uri) != MediaKind.PHOTO ||
                uri.pathSegments.firstOrNull() != MediaStore.VOLUME_EXTERNAL_PRIMARY ||
                mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL) return@withContext refused("access")
            val row = readRow(uri) ?: return@withContext refused("initial-row")
            val file = File(row.path)
            if (!file.isAbsolute || file.canonicalPath != row.path || file.name != row.name ||
                !row.path.endsWith("/" + row.folder + row.name)) return@withContext refused("path")
            val initial = Os.stat(row.path)
            val mtime = file.lastModified()
            if (!regular(initial, row.size) || mtime <= 0L || mtime / 1000L != initial.st_mtime)
                return@withContext refused("initial-stat")
            val direct = FileInputStream(file).use { input ->
                hashStable(input, input.fd, initial, requireSameView = true)
            } ?: return@withContext refused("direct-hash")
            val descriptor = resolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r")
                ?: return@withContext refused("original-descriptor")
            val original = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                hashStable(input, descriptor.fileDescriptor, initial, requireSameView = false)
            } ?: return@withContext refused("original-hash")
            if (direct != original) return@withContext refused("hash-mismatch")
            if (!stableStat(initial, Os.stat(row.path)) || file.lastModified() != mtime ||
                file.canonicalPath != row.path) return@withContext refused("path-changed")
            if (readRow(uri) != row) return@withContext refused("row-changed")
            if (mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL)
                return@withContext refused("access-changed")
            if (!stableStat(initial, Os.stat(row.path)) || file.lastModified() != mtime)
                return@withContext refused("final-stat-changed")
            RepairFileEvidence(uri.toString(), row.id, row.volume, row.folder, row.name, row.path,
                row.mime, row.version, row.addedGeneration, row.generation, row.addedMs,
                row.rawCaptureMs?.takeIf { it > 0L }, row.modifiedMs, row.size,
                initial.st_dev, initial.st_ino, mtime, original).takeIf { it.valid() } ?: refused("invalid-evidence")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            refused("exception-" + failure.javaClass.simpleName)
        }
    }

    /** Capture the exact returned provider generation immediately after the
     * single update, before hashing. Provider-side filesystem bookkeeping
     * may still change ctime: #298 failed final-stat-changed inside the first
     * complete read. Observe a bounded quiet interval before starting the
     * two complete independent snapshots. Never adopt another generation,
     * a different physical file, changed mtime/mode or a failed observation.
     * This is not a successful readback; caller must still prove every byte,
     * metadata field, inventory and durable returned generation. */
    internal suspend fun awaitReindexReadiness(uri: Uri, expected: RepairFileEvidence,
        targetCaptureMs: Long, onRefusal: (String) -> Unit = {}): Long? = withContext(Dispatchers.IO) {
        fun refused(reason: String): Long? {
            onRefusal(reason)
            return null
        }
        try {
            currentCoroutineContext().ensureActive()
            if (uri.toString() != expected.uri || !expected.valid() ||
                mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL)
                return@withContext refused("access-or-identity")
            val returned = readRow(uri) ?: return@withContext refused("return-row")
            val exact = Row(expected.rowId, expected.volume, expected.folder, expected.name,
                expected.absolutePath, expected.mime, expected.version, expected.addedGeneration,
                returned.generation, expected.addedMs, targetCaptureMs, expected.modifiedMs, expected.size)
            if (returned != exact || returned.generation < expected.generation)
                return@withContext refused("return-row-changed")
            val path = File(expected.absolutePath)
            var immutableStat: Triple<Int, Long, Long>? = null
            var reason = "quiet-budget"
            val quiet = withTimeoutOrNull(5_500L) {
                awaitReindexQuietWitness(nowMs = SystemClock::elapsedRealtime, pause = { delay(250L) }) {
                    currentCoroutineContext().ensureActive()
                    if (mediaReadAccess(context, MediaKind.PHOTO) != MediaAccess.FULL || readRow(uri) != returned) {
                        reason = "return-row-or-access-changed"
                        return@awaitReindexQuietWitness null
                    }
                    val stat = Os.stat(expected.absolutePath)
                    if (!regular(stat, expected.size) || stat.st_dev != expected.device ||
                        stat.st_ino != expected.inode || path.canonicalPath != expected.absolutePath ||
                        path.lastModified() != expected.mtimeMs || expected.mtimeMs / 1000L != stat.st_mtime) {
                        reason = "physical-identity-changed"
                        return@awaitReindexQuietWitness null
                    }
                    val immutable = Triple(stat.st_mode, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec)
                    if (immutableStat == null) immutableStat = immutable
                    if (immutableStat != immutable) {
                        reason = "physical-mode-or-mtime-changed"
                        return@awaitReindexQuietWitness null
                    }
                    stat.st_ctim.tv_sec to stat.st_ctim.tv_nsec
                }
            } == true
            if (!quiet) return@withContext refused(reason)
            returned.generation
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            refused("exception-" + failure.javaClass.simpleName)
        }
    }

    private fun readRow(uri: Uri): Row? {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val version = mediaDatabaseVersion(context, volume) ?: return null
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.GENERATION_ADDED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.IS_TRASHED)
        return resolver.query(uri, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun n(index: Int): Long? = if (c.isNull(index)) null else c.getLong(index)
            val id = n(0)?.takeIf { it > 0L && it.toString() == uri.lastPathSegment } ?: return@use null
            val folder = c.getString(2) ?: return@use null
            val name = c.getString(3) ?: return@use null
            val path = c.getString(4) ?: return@use null
            val mime = c.getString(5) ?: return@use null
            val size = n(6)?.takeIf { it > 0L } ?: return@use null
            val addedGeneration = n(7)?.takeIf { it > 0L } ?: return@use null
            val generation = n(8)?.takeIf { it >= addedGeneration } ?: return@use null
            val addedMs = mediaStoreSecondsToMillis(n(9)) ?: return@use null
            val capture = n(10)
            val modifiedMs = mediaStoreSecondsToMillis(n(11)) ?: return@use null
            if (c.getString(1) != volume || mime != "image/jpeg" ||
                !dateRefreshJpegName(name) ||
                name.any { it == '/' || it == '\\' || it.isISOControl() } ||
                folder.isBlank() || folder.startsWith('/') || !folder.endsWith('/') ||
                folder.dropLast(1).split('/').any { it.isBlank() || it == "." || it == ".." ||
                    '\\' in it || it.any(Char::isISOControl) } ||
                (capture != null && capture < 0L) || n(12) != 0L || n(13) != 0L ||
                c.moveToNext() || mediaDatabaseVersion(context, volume) != version) return@use null
            Row(id, volume, folder, name, path, mime, version, addedGeneration, generation,
                addedMs, capture, modifiedMs, size)
        }
    }

    private fun regular(stat: StructStat, expected: Long): Boolean =
        OsConstants.S_ISREG(stat.st_mode) && stat.st_ino > 0L && stat.st_size == expected

    private fun stableStat(a: StructStat, b: StructStat): Boolean =
        a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_size == b.st_size &&
            a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime && a.st_mode == b.st_mode

    private suspend fun hashStable(input: InputStream, fd: FileDescriptor, path: StructStat,
        requireSameView: Boolean): String? {
        val before = Os.fstat(fd)
        if (!regular(before, path.st_size) || before.st_ino != path.st_ino ||
            (requireSameView && !stableStat(path, before))) return null
        val md = MessageDigest.getInstance("SHA-256")
        val job = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            job.ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0 || n.toLong() > before.st_size - count) return null
            count += n
            md.update(buffer, 0, n)
        }
        if (count != before.st_size || !stableStat(before, Os.fstat(fd))) return null
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Consent/review must bind the exact current row, not just URI or filename. */
internal fun RepairFileEvidence.matchesReviewed(photo: GalleryPhoto): Boolean =
    valid() && photo.kind == MediaKind.PHOTO && photo.sizeKnown && photo.durationMs == null &&
        uri == photo.uri.toString() && rowId == photo.id && volume == photo.volume &&
        folder == photo.path && name == photo.name && version == photo.databaseVersion &&
        addedGeneration == photo.addedGeneration && generation == photo.generation &&
        addedMs == photo.addedMs && captureMs == photo.captureMs && modifiedMs == photo.modifiedMs &&
        size == photo.size
