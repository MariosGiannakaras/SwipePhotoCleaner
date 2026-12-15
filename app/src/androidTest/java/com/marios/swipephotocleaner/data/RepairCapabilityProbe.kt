package com.marios.swipephotocleaner.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairObservation
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.observeRepair
import com.marios.swipephotocleaner.core.RepairMutationPolicy
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.core.RepairExecutionPort
import com.marios.swipephotocleaner.core.executeRepairPlan
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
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
    private val lastProviderDevice = mutableMapOf<Uri, Long>()

    private data class Snapshot(
        val id: Long, val volume: String, val folder: String, val name: String,
        val path: String, val size: Long, val indexedSize: Long?, val addedGeneration: Long,
        val added: Long?, val capture: Long?, val modified: Long?,
        val generation: Long?, val version: String,
        val device: Long, val inode: Long, val mtime: Long, val sha: String,
        val directDevice: Long, val directInode: Long,
        val providerInode: Long
    )

    suspend fun run(mode: String = "both") {
        require(mode in setOf("both", "date", "burst"))
        try {
            if (mode != "burst") probeDate()
            if (mode != "date") probeBurst(expectedPriorCount = if (mode == "both") 1 else 0)
        } finally {
            // A timed-out scan is not cancelled by coroutine cancellation.
            // Leave all owned fixtures to disposable emulator teardown in that case.
            if (!scannerOutstanding && !MediaBatchRuntime.indexCompletionPending.value)
                owned.forEach { resolver.delete(it, null, null) }
        }
    }

    // Independent production read-only evidence must match the test-owned
    // probe's original/direct descriptor and exact provider observations.
    private suspend fun verifyReader(uri: Uri, expected: Snapshot): RepairFileEvidence {
        val reader = RepairEvidenceReader(context)
        val evidence = requireNotNull(reader.read(uri)) { "Production repair evidence unavailable for owned fixture" }
        assertEquals(RepairFileEvidence(uri.toString(), expected.id, expected.volume, expected.folder,
            expected.name, expected.path, "image/jpeg", expected.version, expected.addedGeneration,
            requireNotNull(expected.generation), requireNotNull(expected.added) * 1000L,
            expected.capture?.takeIf { it > 0L }, requireNotNull(expected.modified) * 1000L,
            expected.size, expected.device, expected.inode, expected.mtime, expected.sha), evidence)
        assertEquals(expected.size, expected.indexedSize)
        val reviewed = MediaCatalog(context).loadPhotos().single { it.uri == uri }
        assertTrue(evidence.matchesReviewed(reviewed))
        assertFalse(evidence.matchesReviewed(reviewed.copy(name = "different.jpg")))
        assertNull(reader.read(uri.buildUpon().appendQueryParameter("alias", "1").build()))
        Log.i(TAG, "REPAIR_READER_PROBE exact_row_bytes_identity=true alias_rejected=true")
        return evidence
    }

    /** Test-only database, never the application's live journal. Prove a
     * pre-write intent remains unresolved across a real Room close/reopen;
     * this does not authorize or execute the later owned fixture mutation. */
    private suspend fun verifyJournalPersistence(plan: RepairRecoveryPlan) {
        val dbName = "d24-repair-journal-" + System.nanoTime() + ".db"
        val entry = RepairJournalEntry.prepared("synthetic-probe", plan, 1)
        val next = if (plan.targetName == null) "TOUCH_INTENT" else "RENAME_INTENT"
        val expected = entry.copy(stage = next, updatedAtMs = 2)
        try {
            val first = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
            try {
                assertEquals(19, first.openHelper.writableDatabase.version)
                val dao = first.dao()
                assertTrue(dao.prepareRepairJournal(entry))
                assertTrue(dao.advanceRepairJournal(entry.operationId, "PREPARED", next, 2))
                assertEquals(expected, dao.repairJournalFor(entry.operationId))
            } finally { first.close() }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
            try {
                assertEquals(19, reopened.openHelper.writableDatabase.version)
                val dao = reopened.dao()
                assertEquals(listOf(expected), dao.unresolvedRepairJournals())
                assertEquals(plan, requireNotNull(dao.repairJournalFor(entry.operationId)).plan())
                assertTrue(dao.hasUnresolvedRepairJournal())
                assertFalse(dao.prepareRepairJournal(entry.copy(operationId = "new")))
                assertFalse(dao.advanceRepairJournal(entry.operationId, "PREPARED", next, 3))
            } finally { reopened.close() }
            Log.i(TAG, "REPAIR_JOURNAL_PROBE durable_intent_reopened=true replay_rejected=true stage=$next")
        } finally { context.deleteDatabase(dbName) }
    }

    private suspend fun probeDate() {
            val date = create("date_probe.jpg", originalDate = true, captureDate = "2021:07:01 22:30:00")
            val initial = settled(date)
            // #3 showed ordinary EXIF saveAttributes is eagerly indexed. Try
            // an alternative *fixture construction*, never a production repair:
            // a same-length EXIF edit with the old mtime restored before close.
            // No provider column writes, private databases, or personal files.
            assertEquals(Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli(), initial.capture)
            patchOwnedFixtureDate(date, initial)
            val baseline = settled(date)
            assertEquals(initial.id, baseline.id)
            assertEquals(initial.addedGeneration, baseline.addedGeneration)
            assertEquals(initial.version, baseline.version)
            assertEquals(initial.path, baseline.path)
            assertEquals(initial.device, baseline.device)
            assertEquals(initial.inode, baseline.inode)
            assertEquals(initial.directDevice, baseline.directDevice)
            assertEquals(initial.directInode, baseline.directInode)
            assertEquals(initial.providerInode, baseline.providerInode)
            assertEquals(initial.size, baseline.size)
            assertEquals(initial.mtime, baseline.mtime)
            assertNotEquals(initial.sha, baseline.sha)
            requireNotNull(resolver.openFileDescriptor(date, "r")).use {
                val exif = ExifInterface(it.fileDescriptor)
                assertEquals("2020:07:01 22:30:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                assertEquals("+00:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
                assertEquals("125", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
            }
            Log.i(TAG, "DATE_FIXTURE method=same_length_mtime_preserved initial=${initial.capture} postExif=${baseline.capture} expected=$EXPECTED " +
                "initial_size=${initial.size} indexed_size=${baseline.indexedSize} physical_size=${baseline.size}")
            characterizeDate(date, baseline)
    }

    private fun patchOwnedFixtureDate(uri: Uri, initial: Snapshot) {
        check(uri in owned && initial.size in 1L..65536L)
        assertEquals(initial, snapshot(uri))
        val file = File(initial.path)
        val old = "2021:07:01 22:30:00".toByteArray(Charsets.US_ASCII)
        val replacement = "2020:07:01 22:30:00".toByteArray(Charsets.US_ASCII)
        val range = requireNotNull(ExifInterface(file.absolutePath)
            .getAttributeRange(ExifInterface.TAG_DATETIME_ORIGINAL))
        check(range.size == 2 && range[0] >= 0L &&
            range[1] in old.size.toLong()..(old.size + 1).toLong() &&
            range[0] <= initial.size - range[1])
        val offset = range[0].toInt()
        val before = file.readBytes()
        check(before.size.toLong() == initial.size)
        check(MessageDigest.getInstance("SHA-256").digest(before)
            .joinToString("") { "%02x".format(it.toInt() and 255) } == initial.sha)
        check(before.copyOfRange(offset, offset + old.size).contentEquals(old))
        if (range[1] == (old.size + 1).toLong()) check(before[offset + old.size] == 0.toByte())
        val expected = before.copyOf().also { replacement.copyInto(it, offset) }
        check(!before.contentEquals(expected) && expected.size == before.size)
        RandomAccessFile(file, "rw").use { handle ->
            val stat = Os.fstat(handle.fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_dev == initial.directDevice &&
                stat.st_ino == initial.directInode && stat.st_size == initial.size)
            val readback = ByteArray(before.size)
            handle.readFully(readback)
            check(readback.contentEquals(before))
            handle.seek(range[0])
            handle.write(replacement)
            handle.fd.sync()
            check(handle.length() == initial.size)
            // Preserve the scanner's existing size/time inputs before close;
            // the provider may nevertheless reindex. Observe, never assume.
            check(file.setLastModified(initial.mtime) && file.lastModified() == initial.mtime) {
                "Fixture mtime could not be preserved"
            }
        }
        check(file.readBytes().contentEquals(expected)) { "Fixture bytes outside intended date changed" }
        check(file.lastModified() == initial.mtime)
        Log.i(TAG, "DATE_FIXTURE_PATCH same_length=true original_mtime_restored=true exact_expected_bytes=true")
    }

    private suspend fun probeBurst(expectedPriorCount: Int) {
            // Combined mode retains the Date fixture until run() cleanup.
            // Capture it independently before creating any burst fixtures.
            val priorInventory = names()
            assertEquals(expectedPriorCount, priorInventory.size)
            assertEquals(if (expectedPriorCount == 1) setOf("date_probe.jpg") else emptySet<String>(),
                priorInventory.values.toSet())
            val priorSnapshots = priorInventory.keys.associateWith { snapshot(it) }
            val first = create("20200701_223000_001.jpg", android.graphics.Color.RED, true)
            val retained = create("20200701_223000_002.jpg", android.graphics.Color.GREEN, true)
            val collision = create("20200701_223000_001_saved.jpg", android.graphics.Color.BLUE, true)
            val before = settled(first)
            val neighbor = settled(retained)
            val occupied = settled(collision)
            check(setOf(before.sha, neighbor.sha, occupied.sha).size == 3)
            val inventory = names()
            val expectedInventory = priorInventory + mapOf(
                first to "20200701_223000_001.jpg",
                retained to "20200701_223000_002.jpg",
                collision to "20200701_223000_001_saved.jpg")
            assertEquals(expectedInventory, inventory)
            val diskBefore = physicalNames(before.path)
            assertEquals(inventory.values.toSet(), diskBefore)
            val target = requireNotNull(RepairMutationPolicy.ungroupName(before.name, diskBefore))
            assertEquals("20200701_223000_001_saved_2.jpg", target)
            val plan = RepairRecoveryPlan(verifyReader(first, before), targetName = target)
            verifyReader(retained, neighbor)
            verifyReader(collision, occupied)
            verifyJournalPersistence(plan)
            // Exact selected URI only. All other fixture files must survive.
            assertEquals(before, snapshot(first))
            assertEquals(neighbor, snapshot(retained))
            assertEquals(occupied, snapshot(collision))
            executeOwnedPort(plan, expectedRenameInventory = expectedInventory,
                expectedRenamePeers = setOf(retained, collision))
            val renamed = settled(first)
            sameFile(before, renamed, target)
            assertEquals(neighbor, snapshot(retained))
            assertEquals(occupied, snapshot(collision))
            priorSnapshots.forEach { (uri, original) -> assertEquals(original, snapshot(uri)) }
            assertEquals(inventory + (first to target), names())
            assertEquals(diskBefore - before.name + target, physicalNames(renamed.path))
            assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, verifyReader(first, renamed), false))
            verifyReader(retained, neighbor)
            verifyReader(collision, occupied)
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
            // The public path and original MediaStore descriptor can expose
            // different device IDs (observed on Android 17). Do not equate
            // mount identities. Independently read both views, keep each
            // descriptor stable, and require matching inode, length and SHA.
            val direct = FileInputStream(file).use { input ->
                readStable(input, input.fd, stat, "direct")
            }
            val descriptor = requireNotNull(resolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r"))
            val original = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                readStable(input, descriptor.fileDescriptor, stat, "original")
            }
            val endStat = Os.stat(path)
            check(stableStat(stat, endStat) && file.lastModified() == mtime) {
                "Physical file changed during independent reads"
            }
            check(direct.sha == original.sha) {
                "Original descriptor and direct path SHA-256 differ"
            }
            val sha = original.sha
            // Separate opens may alternate FUSE/backing-device identities even
            // for an unchanged URI. Per-open fstat checks remain strict.
            if (lastProviderDevice.put(uri, original.device) != original.device) {
                Log.i(TAG, "DESCRIPTOR_VIEW uri=$uri path_dev=${stat.st_dev} direct_dev=${direct.device} " +
                    "provider_dev=${original.device} inode=${original.inode} independent_sha_match=true")
            }
            val volume = c.getString(1)
            val result = Snapshot(c.getLong(0), volume, folder, file.name, path, stat.st_size, indexedSize,
                c.getLong(6), n(7), n(8), n(9), n(10), MediaStore.getVersion(context, volume),
                stat.st_dev, stat.st_ino, mtime, sha,
                direct.device, direct.inode, original.inode)
            check(!c.moveToNext()) { "Multiple provider rows for exact URI" }
            result
        }
    }

    private data class ReadEvidence(val device: Long, val inode: Long, val sha: String)

    private fun stableStat(before: StructStat, after: StructStat): Boolean =
        before.st_dev == after.st_dev && before.st_ino == after.st_ino &&
            before.st_size == after.st_size && before.st_mtime == after.st_mtime &&
            before.st_ctime == after.st_ctime && before.st_mode == after.st_mode

    private fun readStable(input: InputStream, fd: FileDescriptor, pathStat: StructStat,
        source: String): ReadEvidence {
        val before = Os.fstat(fd)
        check(OsConstants.S_ISREG(before.st_mode) && before.st_ino == pathStat.st_ino &&
            before.st_size == pathStat.st_size) {
            "$source descriptor mismatch: path dev/inode/size=${pathStat.st_dev}/${pathStat.st_ino}/${pathStat.st_size} " +
                "descriptor=${before.st_dev}/${before.st_ino}/${before.st_size}"
        }
        val md = MessageDigest.getInstance("SHA-256")
        var countBytes = 0L
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            countBytes += count
            check(countBytes <= before.st_size)
            md.update(buffer, 0, count)
        }
        check(countBytes == before.st_size && stableStat(before, Os.fstat(fd))) {
            "$source descriptor changed during read or returned wrong byte count"
        }
        return ReadEvidence(before.st_dev, before.st_ino,
            md.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
    }

    private suspend fun settled(uri: Uri, allowStaleSize: Boolean = false): Snapshot = withTimeout(15_000L) {
        var previous: Snapshot? = null
        var stable = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val current = snapshot(uri)
            val coherent = current.indexedSize == current.size
            if (current != previous) {
                Log.i(TAG, "ROW name=${current.name} indexed_size=${current.indexedSize} physical_size=${current.size} " +
                    "capture=${current.capture} modified=${current.modified} mtime=${current.mtime} coherent=$coherent " +
                    "path_dev_inode=${current.device}/${current.inode} direct_dev_inode=${current.directDevice}/${current.directInode} " +
                    "provider_inode=${current.providerInode} independent_sha_match=true")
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
        assertEquals(before.directDevice, after.directDevice)
        assertEquals(before.directInode, after.directInode)
        assertEquals(before.providerInode, after.providerInode)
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
        val plan = RepairRecoveryPlan(verifyReader(uri, unchanged), EXPECTED, temporary)
        verifyJournalPersistence(plan)
        var touchedCapture: Long? = null
        var changed: Snapshot? = null
        assertEquals(unchanged, snapshot(uri))
        // Test-owned synthetic file only. This intentionally characterizes
        // the prior path-based method, not foreign-UID production capability.
        executeOwnedPort(plan) { expected, millis ->
            val current = snapshot(uri)
            sameFile(baseline, current)
            assertEquals(expected.mtimeMs, current.mtime)
            assertEquals(expected.sha256, current.sha)
            val file = File(current.path)
            if (millis == temporary) {
                val written = file.setLastModified(millis)
                if (written) {
                    val touched = snapshot(uri)
                    sameFile(baseline, touched)
                    assertEquals(temporary, touched.mtime)
                    assertEquals(RepairObservation.TEMPORARY_MTIME_OBSERVED,
                        observeRepair(plan, verifyReader(uri, touched), false))
                    touchedCapture = touched.capture
                }
                written
            } else {
                assertEquals(baseline.mtime, millis)
                assertEquals(temporary, current.mtime)
                assertEquals(RepairObservation.TEMPORARY_MTIME_OBSERVED,
                    observeRepair(plan, verifyReader(uri, current), false))
                changed = current
                file.setLastModified(millis)
            }
        }
        val final = settled(uri)
        sameFile(baseline, final)
        assertEquals(baseline.mtime, final.mtime)
        assertEquals(providerInventory, names())
        assertEquals(diskInventory, physicalNames(final.path))
        assertEquals(RepairObservation.INTENDED_STATE_OBSERVED, observeRepair(plan, verifyReader(uri, final), false))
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

    /** Execute the actual shared policy and Android adapter against the
     * independent owned fixtures. No production capability switch or grant. */
    private suspend fun executeOwnedPort(plan: RepairRecoveryPlan,
        expectedRenameInventory: Map<Uri, String>? = null,
        expectedRenamePeers: Set<Uri> = emptySet(),
        writer: (suspend (RepairFileEvidence, Long) -> Boolean)? = null) {
        val uri = Uri.parse(plan.before.uri)
        check(uri in owned)
        val dbName = if (plan.targetName != null) "d24-rename-returned-" + System.nanoTime() + ".db" else null
        fun openDb() = if (dbName == null) Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            else Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        var db = openDb()
        var returnedEntry: RepairJournalEntry? = null
        val owner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
        try {
            MediaBatchRuntime.queueLock.withLock {
                val dao = db.dao()
                val reviewed = requireNotNull(RepairInventoryReader(context).snapshot(uri,
                    plan.before, protectBurstPeers = plan.targetName != null))
                assertEquals(plan.before, reviewed.file)
                val metadata = if (plan.targetName != null)
                    requireNotNull(RepairReindexMetadata.read(context, uri)) else null
                val peerMetadata = if (plan.targetName != null)
                    requireNotNull(RepairReindexMetadata.readFiles(context, reviewed.inventory.protectedPeers))
                else emptyMap()
                if (plan.targetName != null) {
                    val original = requireNotNull(metadata)
                    assertTrue(original.matchesFile(plan.before))
                    assertTrue(RepairReindexMetadata.stillExact(context, peerMetadata))
                    val peer = peerMetadata.entries.first()
                    val changedPeer = peer.value.copy(values = peer.value.values +
                        (MediaStore.MediaColumns.IS_FAVORITE to
                            if (peer.value.values[MediaStore.MediaColumns.IS_FAVORITE] == "0") "1" else "0"))
                    assertFalse(RepairReindexMetadata.stillExact(context, peerMetadata + (peer.key to changedPeer)))
                    val missingPeer = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true },
                        renameReviewed = reviewed, renameMetadata = metadata,
                        renamePeers = peerMetadata - peer.key)
                    assertFalse(missingPeer.authorized())
                    assertFalse(missingPeer.prepare())
                    val driftedPeer = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true },
                        renameReviewed = reviewed, renameMetadata = metadata,
                        renamePeers = peerMetadata + (peer.key to changedPeer))
                    assertFalse(driftedPeer.prepare())
                    val outsideRefused = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true },
                        renameReviewed = reviewed, renameMetadata = metadata,
                        renamePeers = peerMetadata, otherRenameFilesExact = { false })
                    assertFalse(outsideRefused.prepare())
                    assertEquals(RepairExecutionResult.REFUSED, executeRepairPlan(plan, reviewed, outsideRefused))
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    val name = MediaStore.MediaColumns.DISPLAY_NAME
                    val title = MediaStore.MediaColumns.TITLE
                    val target = requireNotNull(plan.targetName)
                    val oldStem = plan.before.name.substringBeforeLast('.')
                    val newStem = target.substringBeforeLast('.')
                    val derived = original.copy(values = original.values + (title to oldStem))
                    val renamed = derived.copy(values = derived.values + (name to target) + (title to newStem))
                    assertTrue(derived.matchesRename(renamed, plan.before.name, target))
                    assertTrue(original.matchesRename(original.copy(values = original.values + (name to target)), plan.before.name, target))
                    for (column in original.values.keys - setOf(name, title)) {
                        val changed = renamed.copy(values = renamed.values + (column to "unexpected"))
                        assertFalse(derived.matchesRename(changed, plan.before.name, target))
                    }
                    assertFalse(derived.matchesRename(renamed.copy(values = renamed.values + (title to "unrelated")), plan.before.name, target))
                    assertFalse(derived.matchesRename(renamed.copy(uri = "content://media/external_primary/images/media/0"), plan.before.name, target))
                    // Check exact independent fixture identities, not a count
                    // that differs between burst-only and combined probe modes.
                    val expectedInventory = requireNotNull(expectedRenameInventory)
                    assertEquals(expectedInventory.mapKeys { it.key.toString() }, reviewed.inventory.indexedNames)
                    assertEquals(expectedInventory.values.toSet(), reviewed.inventory.diskNames)
                    assertEquals(expectedRenamePeers.map { it.toString() }.toSet(), reviewed.inventory.protectedPeers.keys)
                    assertEquals(reviewed.inventory.protectedPeers.keys, peerMetadata.keys)
                    val missingReview = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true })
                    assertFalse(missingReview.authorized())
                    assertFalse(missingReview.prepare())
                    // A structurally valid but different inventory must not be
                    // accepted in place of the exact reviewed directory.
                    val otherInventory = reviewed.inventory.copy(
                        diskNames = reviewed.inventory.diskNames + "spc_unreviewed_entry.txt")
                    assertNotNull(otherInventory.expectedAfter(plan))
                    val mismatchedReview = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true },
                        renameReviewed = reviewed.copy(inventory = otherInventory), renameMetadata = metadata, renamePeers = peerMetadata)
                    assertFalse(mismatchedReview.prepare())
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    assertEquals(reviewed, mismatchedReview.snapshot())
                }
                if (plan.temporaryMtimeMs != null) {
                    val missingTimestampReview = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true }, writeMtime = writer)
                    assertFalse(missingTimestampReview.authorized())
                    assertFalse(missingTimestampReview.prepare())
                    val changedInventory = reviewed.inventory.copy(diskNames = reviewed.inventory.diskNames + "unreviewed.txt")
                    val staleTimestampReview = RepairAndroidPort(context, dao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true }, writeMtime = writer,
                        timestampReviewed = reviewed.copy(inventory = changedInventory))
                    assertFalse(staleTimestampReview.prepare())
                    assertFalse(dao.hasUnresolvedRepairJournal())
                    // A writer that reports success without changing the file
                    // cannot advance the journal or dispatch a scanner.
                    val falseReturnDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
                    try {
                        val falseDao = falseReturnDb.dao()
                        val falseReturn = RepairAndroidPort(context, falseDao, owner, plan,
                            consentLive = { uri in owned }, reviewStillCurrent = { true },
                            writeMtime = { _, _ -> true }, timestampReviewed = reviewed)
                        assertTrue(falseReturn.prepare())
                        assertTrue(falseReturn.advance("PREPARED", "TOUCH_INTENT"))
                        assertTrue(falseReturn.setMtime(plan.before, requireNotNull(plan.temporaryMtimeMs)))
                        assertFalse(falseReturn.advance("TOUCH_INTENT", "FIRST_SCAN_INTENT"))
                        assertEquals("TOUCH_INTENT", falseDao.unresolvedRepairJournals().single().stage)
                        assertEquals(reviewed, falseReturn.snapshot())
                    } finally { falseReturnDb.close() }
                }
                val expiredReview = RepairAndroidPort(context, dao, owner, plan,
                    consentLive = { uri in owned }, reviewStillCurrent = { false }, writeMtime = writer,
                    renameReviewed = reviewed.takeIf { plan.targetName != null }, renameMetadata = metadata, renamePeers = peerMetadata,
                    timestampReviewed = reviewed.takeIf { plan.temporaryMtimeMs != null })
                assertFalse(expiredReview.initialReviewCurrent())
                assertFalse(expiredReview.prepare())
                assertEquals(RepairExecutionResult.REFUSED, executeRepairPlan(plan, reviewed, expiredReview))
                assertFalse(dao.hasUnresolvedRepairJournal())
                assertEquals(reviewed, expiredReview.snapshot())
                // A durable intent alone must not be sufficient for a
                // terminal/returned transition without an actual provider call.
                val isolated = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
                try {
                    val isolatedDao = isolated.dao()
                    val noWrite = RepairAndroidPort(context, isolatedDao, owner, plan,
                        consentLive = { uri in owned }, reviewStillCurrent = { true }, writeMtime = writer,
                        renameReviewed = reviewed.takeIf { plan.targetName != null }, renameMetadata = metadata, renamePeers = peerMetadata,
                    timestampReviewed = reviewed.takeIf { plan.temporaryMtimeMs != null })
                    val intent = if (plan.targetName != null) "RENAME_INTENT" else "TOUCH_INTENT"
                    val next = if (plan.targetName != null) "RENAME_RETURNED" else "FIRST_SCAN_INTENT"
                    assertTrue(noWrite.prepare())
                    assertTrue(noWrite.advance("PREPARED", intent))
                    assertFalse(noWrite.advance(intent, next))
                    val journal = isolatedDao.unresolvedRepairJournals().single()
                    assertEquals(intent, journal.stage)
                    assertEquals(reviewed, noWrite.snapshot())
                    // Simulate an independently altered but still valid
                    // intent. Never adopt it or invoke a real writer.
                    isolated.openHelper.writableDatabase.execSQL(
                        "UPDATE repair_journal SET updatedAtMs = ? WHERE operationId = ?",
                        arrayOf<Any?>(journal.updatedAtMs + 1L, journal.operationId))
                    if (plan.targetName != null)
                        assertFalse(noWrite.rename(plan.before, requireNotNull(plan.targetName)))
                    else assertFalse(noWrite.setMtime(plan.before, requireNotNull(plan.temporaryMtimeMs)))
                    assertEquals(journal.copy(updatedAtMs = journal.updatedAtMs + 1L),
                        isolatedDao.unresolvedRepairJournals().single())
                    assertEquals(reviewed, noWrite.snapshot())
                } finally { isolated.close() }
                val port = RepairAndroidPort(context, dao, owner, plan,
                    consentLive = { uri in owned }, reviewStillCurrent = { true }, writeMtime = writer,
                    renameReviewed = reviewed.takeIf { plan.targetName != null }, renameMetadata = metadata, renamePeers = peerMetadata,
                    timestampReviewed = reviewed.takeIf { plan.temporaryMtimeMs != null })
                // Stop after the actual rename return is durably recorded but
                // before terminal verification. The fresh reader must recover it
                // without replay, even after the disposable Room DB is reopened.
                val execution: RepairExecutionPort = if (plan.targetName == null) port else object : RepairExecutionPort by port {
                    override suspend fun advance(from: String, to: String): Boolean =
                        to != "VERIFIED" && port.advance(from, to)
                }
                assertEquals(if (plan.targetName == null) RepairExecutionResult.VERIFIED else RepairExecutionResult.UNRESOLVED,
                    executeRepairPlan(plan, reviewed, execution))
                if (plan.targetName != null) assertTrue(requireNotNull(metadata).matchesRename(
                    requireNotNull(RepairReindexMetadata.read(context, uri)), plan.before.name, requireNotNull(plan.targetName)))
                if (plan.targetName != null) assertTrue(RepairReindexMetadata.stillExact(context, peerMetadata))
                assertEquals(plan.targetName != null, dao.hasUnresolvedRepairJournal())
                db.openHelper.readableDatabase.query("SELECT operationId, stage FROM repair_journal").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(if (plan.targetName == null) "VERIFIED" else "RENAME_RETURNED", cursor.getString(1))
                    val id = cursor.getString(0)
                    assertFalse(cursor.moveToNext())
                    val entry = requireNotNull(dao.repairJournalFor(id))
                    assertEquals(plan, entry.plan())
                    if (plan.targetName != null) {
                        assertNotNull(entry.renameReturnedEvidence)
                        returnedEntry = entry
                    }
                }
                // The old exact review cannot replay the completed write.
                assertEquals(RepairExecutionResult.REFUSED, executeRepairPlan(plan, reviewed, port))
                if (plan.targetName == null)
                    Log.i(TAG, "REPAIR_EXECUTOR_PROBE verified_stage=true replay_rejected=true owned_only=true")
            }
            returnedEntry?.let { entry ->
                MediaBatchRuntime.finish(owner, "Disposable returned rename ready for read-only recovery")
                db.close()
                db = openDb()
                val dao = db.dao()
                val reader = RepairInventoryReader(context)
                val before = requireNotNull(reader.snapshot(uri, plan.before, protectBurstPeers = true))
                assertEquals(listOf(entry), dao.unresolvedRepairJournals())
                assertFalse(reconcileReturnedRename(context, dao, entry) { false })
                assertFalse(reconcileReturnedRename(context, dao, entry.copy(stage = "RENAME_INTENT")))
                val proof = requireNotNull(entry.renameReturnedEvidence)
                val altered = "rename-v1:" + (if (proof[10] == 'a') "b" else "a").repeat(64) + ":" + proof.substringAfterLast(':')
                db.openHelper.writableDatabase.execSQL("UPDATE repair_journal SET renameReturnedEvidence = ? WHERE operationId = ?",
                    arrayOf(altered, entry.operationId))
                val corrupted = requireNotNull(dao.repairJournalFor(entry.operationId))
                assertFalse(reconcileReturnedRename(context, dao, corrupted))
                assertEquals(listOf(corrupted), dao.unresolvedRepairJournals())
                assertEquals(before, reader.snapshot(uri, plan.before, protectBurstPeers = true))
                db.openHelper.writableDatabase.execSQL("UPDATE repair_journal SET renameReturnedEvidence = ? WHERE operationId = ?",
                    arrayOf(proof, entry.operationId))
                assertEquals(entry, dao.repairJournalFor(entry.operationId))
                assertEquals(true, recheckInterruptedRepairOnRefresh(context, dao) { true })
                val closed = requireNotNull(dao.repairJournalFor(entry.operationId))
                assertEquals(entry.copy(stage = "VERIFIED", updatedAtMs = closed.updatedAtMs), closed)
                assertFalse(dao.hasUnresolvedRepairJournal())
                assertFalse(reconcileReturnedRename(context, dao, entry))
                assertEquals(before, reader.snapshot(uri, plan.before, protectBurstPeers = true))
                Log.i(TAG, "REPAIR_RENAME_RECOVERY_PROBE durable_reopen=true corrupt_refused=true stale_refused=true exact_readonly=true replay_refused=true")
                Log.i(TAG, "REPAIR_EXECUTOR_PROBE verified_stage=true replay_rejected=true owned_only=true")
            }
        } finally {
            MediaBatchRuntime.finish(owner, "Disposable repair characterization finished")
            db.close()
            if (dbName != null) context.deleteDatabase(dbName)
        }
    }

    private companion object {
        const val TAG = "SPC_D24_PROBE"
        val EXPECTED = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
    }
}
