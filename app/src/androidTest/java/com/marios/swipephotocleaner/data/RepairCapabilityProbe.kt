package com.marios.swipephotocleaner.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.marios.swipephotocleaner.core.RepairMutationPolicy
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*

/** Disposable app-owned JPEG characterization only. Never called by production.
 * A safe but unsuccessful probe is NOT proof of a supported capability. */
internal class RepairCapabilityProbe(private val context: Context) {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val folder = "Pictures/SPCD24_" + System.nanoTime() + "/"
    private val owned = linkedSetOf<Uri>()
    private var scannerOutstanding = false

    private data class Snapshot(
        val id: Long, val volume: String, val folder: String, val name: String,
        val path: String, val size: Long, val indexedSize: Long?, val addedGeneration: Long,
        val added: Long?, val capture: Long?, val modified: Long?,
        val generation: Long?, val version: String,
        val device: Long, val inode: Long, val mtime: Long, val sha: String
    )

    suspend fun run(mode: String = "both") {
        require(mode in setOf("both", "date", "burst"))
        try {
            if (mode != "burst") probeDate()
            if (mode != "date") probeBurst()
        } finally {
            // A timed-out scan is not cancelled by coroutine cancellation.
            // Leave all owned fixtures to disposable emulator teardown in that case.
            if (!scannerOutstanding) owned.forEach { resolver.delete(it, null, null) }
        }
    }

    private suspend fun probeDate() {
            val date = create("date_probe.jpg", originalDate = true, captureDate = "2021:07:01 22:30:00")
            val initial = settled(date)
            // Construct a genuine original date in an owned synthetic fixture.
            // Providers may eagerly refresh this write; never force DATE_TAKEN.
            requireNotNull(resolver.openFileDescriptor(date, "rw")).use {
                ExifInterface(it.fileDescriptor).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:07:01 22:30:00")
                    setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                    setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "125")
                    saveAttributes()
                }
            }
            // A stale SIZE is an observable index discrepancy, not an unsafe physical
            // identity. Permit it only for this known synthetic fixture before scan.
            val baseline = settled(date, allowStaleSize = true)
            assertEquals(initial.id, baseline.id)
            assertEquals(initial.addedGeneration, baseline.addedGeneration)
            assertEquals(initial.version, baseline.version)
            assertEquals(initial.path, baseline.path)
            assertEquals(initial.device, baseline.device)
            assertEquals(initial.inode, baseline.inode)
            assertNotEquals(initial.sha, baseline.sha)
            requireNotNull(resolver.openFileDescriptor(date, "r")).use {
                val exif = ExifInterface(it.fileDescriptor)
                assertEquals("2020:07:01 22:30:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                assertEquals("+00:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
                assertEquals("125", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
            }
            Log.i(TAG, "DATE_FIXTURE initial=${initial.capture} postExif=${baseline.capture} expected=$EXPECTED " +
                "initial_size=${initial.size} indexed_size=${baseline.indexedSize} physical_size=${baseline.size}")
            characterizeDate(date, baseline)
    }

    private suspend fun probeBurst() {
            val first = create("20200701_223000_001.jpg", android.graphics.Color.RED, true)
            val retained = create("20200701_223000_002.jpg", android.graphics.Color.GREEN, true)
            val collision = create("20200701_223000_001_saved.jpg", android.graphics.Color.BLUE, true)
            val before = settled(first)
            val neighbor = settled(retained)
            val occupied = settled(collision)
            check(setOf(before.sha, neighbor.sha, occupied.sha).size == 3)
            val inventory = names()
            val diskBefore = physicalNames(before.path)
            assertEquals(inventory.values.toSet(), diskBefore)
            val target = requireNotNull(RepairMutationPolicy.ungroupName(before.name, diskBefore))
            assertEquals("20200701_223000_001_saved_2.jpg", target)
            // Exact selected URI only. All other fixture files must survive.
            assertEquals(before, snapshot(first))
            assertEquals(neighbor, snapshot(retained))
            assertEquals(occupied, snapshot(collision))
            assertEquals(1, resolver.update(first, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, target)
            }, null, null))
            val renamed = settled(first)
            sameFile(before, renamed, target)
            assertEquals(neighbor, snapshot(retained))
            assertEquals(occupied, snapshot(collision))
            assertEquals(inventory + (first to target), names())
            assertEquals(diskBefore - before.name + target, physicalNames(renamed.path))
            val datesPreserved = before.capture != null && before.capture == renamed.capture &&
                before.modified == renamed.modified && before.mtime == renamed.mtime
            Log.i(TAG, "BURST_PROVIDER_PROBE renamed=true bytes_unchanged=true dates_preserved=$datesPreserved " +
                "capture_before=${before.capture} capture_after=${renamed.capture} " +
                "modified_before=${before.modified} modified_after=${renamed.modified} " +
                "mtime_before=${before.mtime} mtime_after=${renamed.mtime} " +
                "sha_before=${before.sha} sha_after=${renamed.sha} inventory=${inventory.size} external_gallery=NOT_RUN")
    }

    private fun create(name: String, color: Int = android.graphics.Color.BLUE, originalDate: Boolean = false,
        captureDate: String = "2020:07:01 22:30:00"): Uri {
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        owned += uri
        val image = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri, "w")).use {
                check(image.compress(Bitmap.CompressFormat.JPEG, 90, it))
            }
        } finally { image.recycle() }
        if (originalDate) {
            requireNotNull(resolver.openFileDescriptor(uri, "rw")).use {
                ExifInterface(it.fileDescriptor).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, captureDate)
                    setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                    setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "125")
                    saveAttributes()
                }
            }
        }
        check(resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null) == 1)
        return uri
    }

    private fun physicalNames(path: String): Set<String> {
        val parent = requireNotNull(File(path).parentFile)
        return requireNotNull(parent.list()).toSet()
    }

    private fun names(): Map<Uri, String> {
        val result = linkedMapOf<Uri, String>()
        requireNotNull(resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME), "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(folder), null)).use {
            while (it.moveToNext()) {
                val uri = android.content.ContentUris.withAppendedId(collection, it.getLong(0))
                check(result.put(uri, it.getString(1)) == null)
            }
        }
        check(result.keys == owned)
        return result
    }

    private fun snapshot(uri: Uri): Snapshot {
        check(uri in owned)
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.GENERATION_ADDED, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.IS_TRASHED)
        return requireNotNull(resolver.query(uri, columns, null, null, null)).use { c ->
            check(c.moveToFirst())
            fun n(i: Int): Long? = if (c.isNull(i)) null else c.getLong(i)
            val path = c.getString(4)
            val file = File(path)
            check(c.getString(2) == folder && file.canonicalPath == path &&
                file.name == c.getString(3) && path.endsWith("/" + folder + file.name))
            check(n(11) == 0L && n(12) == 0L)
            val stat = Os.stat(path)
            val indexedSize = n(5)
            val mtime = file.lastModified()
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_ino > 0 && stat.st_size > 0 && mtime > 0) {
                "Invalid physical identity: inode=${stat.st_ino} size=${stat.st_size} mtime=$mtime"
            }
            val md = MessageDigest.getInstance("SHA-256")
            var countBytes = 0L
            val descriptor = requireNotNull(resolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r"))
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val fdStat = Os.fstat(descriptor.fileDescriptor)
                check(fdStat.st_dev == stat.st_dev && fdStat.st_ino == stat.st_ino &&
                    fdStat.st_size == stat.st_size) {
                    "Original descriptor differs: path dev/inode/size=${stat.st_dev}/${stat.st_ino}/${stat.st_size} " +
                        "descriptor=${fdStat.st_dev}/${fdStat.st_ino}/${fdStat.st_size}"
                }
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    countBytes += count
                    check(countBytes <= stat.st_size)
                    md.update(buffer, 0, count)
                }
            }
            val endStat = Os.stat(path)
            check(countBytes == stat.st_size && endStat.st_dev == stat.st_dev &&
                endStat.st_ino == stat.st_ino && endStat.st_size == stat.st_size &&
                endStat.st_mtime == stat.st_mtime && endStat.st_ctime == stat.st_ctime &&
                file.lastModified() == mtime) { "Physical file changed during read" }
            val sha = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val volume = c.getString(1)
            val result = Snapshot(c.getLong(0), volume, folder, file.name, path, stat.st_size, indexedSize,
                c.getLong(6), n(7), n(8), n(9), n(10), MediaStore.getVersion(context, volume),
                stat.st_dev, stat.st_ino, mtime, sha)
            check(!c.moveToNext()) { "Multiple provider rows for exact URI" }
            result
        }
    }

    private suspend fun settled(uri: Uri, allowStaleSize: Boolean = false): Snapshot = withTimeout(15_000L) {
        var previous: Snapshot? = null
        var stable = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val current = snapshot(uri)
            val coherent = current.indexedSize == current.size
            if (current != previous) {
                Log.i(TAG, "ROW name=${current.name} indexed_size=${current.indexedSize} physical_size=${current.size} " +
                    "capture=${current.capture} modified=${current.modified} mtime=${current.mtime} coherent=$coherent")
                previous = current
                stable = android.os.SystemClock.elapsedRealtime()
            } else if ((coherent || allowStaleSize) && android.os.SystemClock.elapsedRealtime() - stable >= 1500) {
                return@withTimeout current
            }
            delay(150)
        }
        error("unreachable")
    }

    private fun sameFile(before: Snapshot, after: Snapshot, name: String = before.name) {
        assertEquals(before.id, after.id)
        assertEquals(before.volume, after.volume)
        assertEquals(before.folder, after.folder)
        assertEquals(name, after.name)
        assertEquals(File(File(before.path).parentFile, name).path, after.path)
        assertEquals(before.size, after.size)
        assertEquals(before.addedGeneration, after.addedGeneration)
        assertEquals(before.added, after.added)
        assertEquals(before.version, after.version)
        assertEquals(before.device, after.device)
        assertEquals(before.inode, after.inode)
        assertEquals(before.sha, after.sha)
    }

    private suspend fun scan(uri: Uri, path: String) {
        check(uri in owned && !scannerOutstanding)
        scannerOutstanding = true
        val returned = withTimeout(20_000L) {
            suspendCancellableCoroutine<Pair<String?, Uri?>> { continuation ->
                MediaScannerConnection.scanFile(context, arrayOf(path), null) { scanned, result ->
                    if (continuation.isActive) continuation.resume(scanned to result)
                }
            }
        }
        scannerOutstanding = false
        assertEquals(path, returned.first)
        assertEquals(uri, returned.second)
    }

    private suspend fun characterizeDate(uri: Uri, baseline: Snapshot) {
        assertEquals(baseline, snapshot(uri))
        val providerInventory = names()
        val diskInventory = physicalNames(baseline.path)
        assertEquals(providerInventory.values.toSet(), diskInventory)
        scan(uri, baseline.path)
        val unchanged = settled(uri, allowStaleSize = true)
        sameFile(baseline, unchanged)
        assertEquals(baseline.mtime, unchanged.mtime)
        val temporary = requireNotNull(RepairMutationPolicy.temporaryScanMtime(
            baseline.mtime, unchanged.modified?.times(1000L), System.currentTimeMillis()))
        val file = File(baseline.path)
        var restored: Snapshot? = null
        assertEquals(unchanged, snapshot(uri))
        if (!file.setLastModified(temporary)) {
            assertEquals(unchanged, snapshot(uri))
            assertEquals(providerInventory, names())
            assertEquals(diskInventory, physicalNames(baseline.path))
            Log.i(TAG, "DATE_PROVIDER_PROBE outcome=MTIME_WRITE_UNAVAILABLE stale=${baseline.capture != EXPECTED}")
            return
        }
        var changed: Snapshot? = null
        var touchedCapture: Long? = null
        try {
            val touched = snapshot(uri)
            sameFile(baseline, touched)
            assertEquals(temporary, touched.mtime)
            touchedCapture = touched.capture
            scan(uri, baseline.path)
            changed = settled(uri, allowStaleSize = true)
            sameFile(baseline, changed)
        } finally {
            // Only restore an unchanged owned file; never race an outstanding scanner.
            if (!scannerOutstanding) {
                val current = snapshot(uri)
                sameFile(baseline, current)
                assertEquals(temporary, current.mtime)
                assertTrue(file.setLastModified(baseline.mtime))
                scan(uri, baseline.path)
                restored = settled(uri, allowStaleSize = true)
                sameFile(baseline, requireNotNull(restored))
                assertEquals(baseline.mtime, requireNotNull(restored).mtime)
            }
        }
        val final = requireNotNull(restored)
        assertEquals(providerInventory, names())
        assertEquals(diskInventory, physicalNames(final.path))
        val exact = baseline.capture != EXPECTED && final.capture == EXPECTED && final.indexedSize == final.size
        val preserved = final.modified == baseline.modified
        Log.i(TAG, "DATE_PROVIDER_PROBE stale=${baseline.capture != EXPECTED} " +
             "before=${baseline.capture} unchanged_scan=${unchanged.capture} after_mtime_before_scan=$touchedCapture touched_scan=${changed?.capture} " +
            "restored_scan=${final.capture} expected=$EXPECTED exact_correction=$exact " +
            "indexed_modified_preserved=$preserved indexed_size_coherent=${final.indexedSize == final.size} " +
            "before_indexed_size=${baseline.indexedSize} final_indexed_size=${final.indexedSize} physical_size=${final.size} " +
            "bytes_unchanged=true mtime_restored=true " +
            "sha_before=${baseline.sha} sha_after=${final.sha} external_gallery=NOT_RUN")
    }

    private companion object {
        const val TAG = "SPC_D24_PROBE"
        val EXPECTED = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
    }
}
