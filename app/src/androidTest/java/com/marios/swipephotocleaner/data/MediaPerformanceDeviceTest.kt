package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.room.Room
import androidx.exifinterface.media.ExifInterface
import com.marios.swipephotocleaner.core.DATE_INDEX_REFRESH_ENABLED
import com.marios.swipephotocleaner.core.CaptureEvidenceSource
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.DateRepairCategory
import com.marios.swipephotocleaner.core.DateRepairReason
import com.marios.swipephotocleaner.core.parseExifCapture
import com.marios.swipephotocleaner.core.IndexRefreshResult
import com.marios.swipephotocleaner.core.assessCaptureDay
import com.marios.swipephotocleaner.core.indexRefreshTarget
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import kotlin.random.Random

/**
 * A-05 characterization, not a phone performance SLA. Real provider, bounded
 * owned fixtures, no personal media, no APK/report distribution. Timings and
 * process PSS are observations; identity, decode and byte preservation are assertions.
 */
@RunWith(AndroidJUnit4::class)
class MediaPerformanceDeviceTest {
    @Test fun boundedProviderScanThumbnailAndVerifiedMoveCosts() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.READ_MEDIA_IMAGES
        )
        instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION
        )
        val probeMode = InstrumentationRegistry.getArguments().getString("spcRepairProbeOnly")
        if (probeMode != null) {
            require(probeMode in setOf("date", "burst", "foreign-date", "foreign-burst", "foreign-burst-batch", "foreign-date-batch", "foreign-reindex", "foreign-reindex-journal", "foreign-reindex-recovery-start", "foreign-reindex-kill-start", "foreign-reindex-kill-resume", "foreign-reindex-recovery-resume", "foreign-reindex-recovery-restart", "foreign-reindex-unqueried-owner", "foreign-reindex-unqueried-owner-write", "foreign-owner-permission-date", "foreign-owner-permission-burst"))
            if (probeMode == "foreign-owner-permission-date" || probeMode == "foreign-owner-permission-burst") {
                val args = InstrumentationRegistry.getArguments()
                RepairForeignCapabilityProbe(context).verifyOwnerPermission(
                    requireNotNull(args.getString("spcHiddenSelected")),
                    requireNotNull(args.getString("spcHiddenPeer")),
                    requireNotNull(args.getString("spcHiddenFolder")),
                    burst = probeMode == "foreign-owner-permission-burst")
            } else if (probeMode == "foreign-reindex-unqueried-owner" || probeMode == "foreign-reindex-unqueried-owner-write") {
                val args = InstrumentationRegistry.getArguments()
                RepairForeignCapabilityProbe(context).characterizeUnqueriedOwner(
                    requireNotNull(args.getString("spcHiddenSelected")),
                    requireNotNull(args.getString("spcHiddenPeer")),
                    requireNotNull(args.getString("spcHiddenFolder")),
                    exerciseWrite = probeMode == "foreign-reindex-unqueried-owner-write")
            } else if (probeMode == "foreign-burst-batch")
                RepairForeignCapabilityProbe(context).runBurstBatch()
            else if (probeMode == "foreign-date-batch")
                RepairForeignCapabilityProbe(context).runDateBatch()
            else if (probeMode == "foreign-reindex-kill-start")
                RepairForeignCapabilityProbe(context).runReindex(journaled = true, recoverReturned = true, killInFlight = true)
            else if (probeMode == "foreign-reindex-kill-resume")
                RepairForeignCapabilityProbe(context).resumeKilledReindex()
            else if (probeMode == "foreign-reindex-recovery-start")
                RepairForeignCapabilityProbe(context).runReindex(journaled = true, recoverReturned = true)
            else if (probeMode == "foreign-reindex-recovery-resume")
                RepairForeignCapabilityProbe(context).resumeInterruptedReindex(rebooted = true)
            else if (probeMode == "foreign-reindex-recovery-restart")
                RepairForeignCapabilityProbe(context).resumeInterruptedReindex(rebooted = false)
            else if (probeMode == "foreign-reindex-journal") RepairForeignCapabilityProbe(context).runReindex(journaled = true)
            else if (probeMode == "foreign-reindex") RepairForeignCapabilityProbe(context).runReindex()
            else if (probeMode.startsWith("foreign-")) RepairForeignCapabilityProbe(context).run(probeMode.removePrefix("foreign-"))
            else RepairCapabilityProbe(context).run(probeMode)
            return@runBlocking
        }
        val resolver = context.contentResolver
        val run = System.nanoTime()
        val source = "Pictures/SPCA05_${run}/"
        val destination = "Pictures/SPCA05Moved_${run}/"
        val owned = mutableListOf<Uri>()
        var dateFixture: Uri? = null
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

        fun create(index: Int, width: Int, height: Int, textured: Boolean, seed: Int = 508): Uri {
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "a05_${index}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, source)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ))
            owned += uri
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                if (textured) {
                    val rng = Random(seed)
                    val row = IntArray(width)
                    repeat(height) { y ->
                        for (x in row.indices) row[x] = rng.nextInt() or 0xFF000000.toInt()
                        bitmap.setPixels(row, 0, width, 0, y, width, 1)
                    }
                } else {
                    bitmap.eraseColor(Color.rgb(index * 5 % 256, index * 11 % 256, index * 17 % 256))
                }
                requireNotNull(resolver.openOutputStream(uri, "w")).use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                }
            } finally { bitmap.recycle() }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            return uri
        }

        fun digest(uri: Uri): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            requireNotNull(resolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            return md.digest()
        }

        fun pssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss

        try {
            if (InstrumentationRegistry.getArguments().getString("spc_audit_dense_analysis") == "true") {
                auditDenseAnalysis(context, owned, { index -> create(index, 320, 240, true, seed = 12031 + index) },
                    ::digest, ::pssKb)
                return@runBlocking
            }
            if (InstrumentationRegistry.getArguments().getString("spc_audit_large_photo") == "true") {
                val dao = AppDatabase.get(context).dao()
                val queue = dao.allPending().toSet()
                val uri = create(0, 4000, 3000, true)
                val catalog = MediaCatalog(context)
                val photo = catalog.loadPhotos().single { it.uri == uri }
                assertTrue("Actual 12MP textured fixture must exercise substantial JPEG I/O", photo.size > 500_000L)
                val original = digest(uri)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                requireNotNull(resolver.openInputStream(uri)).use {
                    android.graphics.BitmapFactory.decodeStream(it, null, bounds)
                }
                assertEquals(4000, bounds.outWidth)
                assertEquals(3000, bounds.outHeight)
                val manager = requireNotNull(context.getSystemService(android.app.ActivityManager::class.java))
                val before = pssKb()
                verifyRepeatedResourceUse(context, photo, original)
                val after = pssKb()
                assertArrayEquals(original, digest(uri))
                assertEquals(photo, catalog.loadPhotos().single { it.uri == uri })
                assertTrue(catalog.matchesCurrent(photo))
                assertEquals(queue, dao.allPending().toSet())
                Log.i("SPC_AUDIT_A11Y", "AUDIT_LARGE_PHOTO_PASS width=4000 height=3000 cycles=26 " +
                    "bytes=" + photo.size + " memory_class_mb=" + manager.memoryClass +
                    " low_ram=" + manager.isLowRamDevice + " pss_before_kb=" + before +
                    " pss_after_kb=" + after + " original_unchanged=true queue_unchanged=true")
                return@runBlocking
            }
            verifyXmpOriginalClaims()
            repeat(48) { create(it, 640, 480, false) }
            val large = create(48, 2048, 1536, true)
            val expected = owned.toSet()
            val scans = mutableListOf<Long>()
            var gallery = emptyList<GalleryPhoto>()
            val catalog = MediaCatalog(context)
            repeat(3) {
                val start = SystemClock.elapsedRealtime()
                gallery = catalog.loadPhotos()
                scans += SystemClock.elapsedRealtime() - start
                val actual = gallery.filter { it.uri in expected }
                assertEquals(expected.size, actual.size)
                assertEquals(expected, actual.map { it.uri }.toSet())
            }
            val photo = gallery.single { it.uri == large }
            assertTrue("Textured fixture must exercise more than tiny JPEG I/O", photo.size > 500_000L)

            val pssBefore = pssKb()
            var allocationMax = 0
            val thumbnailTimes = mutableListOf<Long>()
            // Cold/warm provider behavior may vary: record both passes rather than
            // claiming a cache hit. This is provider decode, not Compose frame timing.
            val sample = owned.take(12)
            repeat(2) {
                val start = SystemClock.elapsedRealtime()
                sample.forEach { uri ->
                    val bitmap = resolver.loadThumbnail(uri, Size(1024, 1024), null)
                    try {
                        assertTrue(bitmap.width > 0 && bitmap.height > 0)
                        allocationMax = maxOf(allocationMax, bitmap.allocationByteCount)
                    } finally { bitmap.recycle() }
                }
                thumbnailTimes += SystemClock.elapsedRealtime() - start
            }
            val previewStart = SystemClock.elapsedRealtime()
            val preview = resolver.loadThumbnail(large, Size(2048, 2048), null)
            val previewMs = SystemClock.elapsedRealtime() - previewStart
            val previewBytes = try {
                assertTrue(preview.width > 0 && preview.height > 0)
                preview.allocationByteCount
            } finally { preview.recycle() }
            val pssAfter = pssKb()

            val hashStart = SystemClock.elapsedRealtime()
            val original = digest(large)
            val hashMs = SystemClock.elapsedRealtime() - hashStart
            val entry = PendingDecision(
                photoUri = large.toString(), destinationPath = destination, target = "folder",
                originalPath = photo.path, sourceVolume = photo.volume,
                originalName = photo.name, captureMs = photo.captureMs,
                modifiedMs = photo.modifiedMs, sourceSize = photo.size, sourceGeneration = photo.generation,
                sourceVersion = photo.databaseVersion, sourceAddedGeneration = photo.addedGeneration
            )
            db.dao().savePending(entry)
            val moveStart = SystemClock.elapsedRealtime()
            val outcome = MediaOperations(context, db.dao()).executeAfterConsent(listOf(entry), false)
            val moveMs = SystemClock.elapsedRealtime() - moveStart
            assertEquals("Verified move: ${outcome.lastError}", 1, outcome.completed)
            assertNull(outcome.lastError)
            assertNull(db.dao().pendingFor(large.toString()))
            val moved = catalog.loadPhotos().single { it.uri == large }
            assertEquals(destination, moved.path)
            assertEquals(photo.name, moved.name)
            assertEquals(photo.size, moved.size)
            assertArrayEquals(original, digest(large))

            Log.i("SPC_A05_PERF", "A05_PROVIDER_PASS fixtures=${expected.size} catalog_rows=${gallery.size} " +
                "scan_ms=${scans.joinToString(",")} thumbnail_12_ms=${thumbnailTimes.joinToString(",")} " +
                "thumbnail_max_bytes=$allocationMax preview_ms=$previewMs preview_bytes=$previewBytes " +
                "pss_before_kb=$pssBefore pss_after_kb=$pssAfter jpeg_bytes=${photo.size} " +
                "single_sha256_ms=$hashMs verified_move_ms=$moveMs")

            verifyRepeatedResourceUse(context, moved, original)

            val dateUri = create(49, 96, 96, false)
            dateFixture = dateUri
            verifyDateRepairProviderFixture(context, dateUri, catalog, ::digest)
            RepairCapabilityProbe(context).run()
        } finally {
            db.close()
            // Never delete foreign/user media; only URIs created by this test.
            // If Android still owes the date scanner response, leave that one
            // synthetic URI for disposal with the failed test emulator.
            owned.filterNot { it == dateFixture && MediaBatchRuntime.indexCompletionPending.value }
                .forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
        }
    }

    /** Characterization only: exercise the real decoders and readable stream
     * repeatedly, using exclusively the already-owned, verified moved JPEG.
     * Sample after explicit disposal; no forced GC or arbitrary PSS threshold. */
    /** Independent opt-in native workload; keep the existing suspend test
     * method small enough for JVM coroutine lowering. */
    private suspend fun auditDenseAnalysis(
        context: android.content.Context, owned: List<Uri>,
        createFixture: (Int) -> Uri, digest: (Uri) -> ByteArray, pssKb: () -> Int
    ) {
        val dao = AppDatabase.get(context).dao()
        val pending = dao.allPending().toSet()
        val n = 96
        // Different seeds ensure this is real image analysis, not a
        // large list of identical originals collapsed into one atom.
        repeat(n) { createFixture(it) }
        val catalog = MediaCatalog(context)
        val photos = withTimeout(20_000L) {
            var current = emptyList<GalleryPhoto>()
            do {
                current = catalog.loadPhotos().filter { it.uri in owned }
                if (current.size == n && current.all { catalog.matchesCurrent(it) }) break
                delay(150)
            } while (true)
            current
        }
        assertEquals(owned.toSet(), photos.map { it.uri }.toSet())
        val hashes = photos.associate { it.uri to digest(it.uri).toList() }
        assertEquals(n, hashes.values.toSet().size)
        val photoKind = com.marios.swipephotocleaner.core.MediaKind.PHOTO
        val videoKind = com.marios.swipephotocleaner.core.MediaKind.VIDEO
        val snapshot = ComparisonSnapshot(photos, mediaReadAccess(context, photoKind),
            mediaReadAccess(context, videoKind),
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)
        val manager = requireNotNull(context.getSystemService(android.app.ActivityManager::class.java))
        val samples = mutableListOf<Int>()
        val heap = mutableListOf<Long>()
        val native = mutableListOf<Long>()
        val fd = mutableListOf<Int>()
        fun sample() {
            samples += pssKb()
            heap += Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            native += Debug.getNativeHeapAllocatedSize()
            fd += java.io.File("/proc/self/fd").list()?.size ?: -1
        }
        val gaps = mutableListOf<Long>()
        val violations = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val progress = mutableSetOf<ComparisonStage>()
        var progressEvents = 0
        var lastSample = 0L
        val start = SystemClock.elapsedRealtime()
        sample()
        val result = coroutineScope {
            val heartbeat = launch(Dispatchers.Main) {
                var last = SystemClock.elapsedRealtime()
                while (isActive) {
                    delay(50)
                    val now = SystemClock.elapsedRealtime()
                    gaps += now-last
                    last = now
                }
            }
            try {
                withContext(Dispatchers.Main) {
                    val original = android.os.StrictMode.getThreadPolicy()
                    android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder()
                        .detectDiskReads().detectDiskWrites().detectNetwork()
                        .penaltyListener(context.mainExecutor) { violation ->
                            val owner = violation.stackTrace.firstOrNull {
                                it.className.startsWith("com.marios.swipephotocleaner.") &&
                                    !it.className.contains("MediaPerformanceDeviceTest")
                            }
                            violations.add(violation.javaClass.simpleName + ":" +
                                (owner?.className ?: "unattributed") + ":" + (owner?.methodName ?: "-"))
                        }.build())
                    try {
                        analyzeComparison(context, snapshot, ScanCacheMode.FRESH) { p ->
                            progress += p.stage
                            progressEvents++
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastSample >= 500) {
                                sample()
                                lastSample = now
                            }
                        }
                    } finally {
                        android.os.StrictMode.setThreadPolicy(original)
                    }
                }
            } finally { heartbeat.cancelAndJoin() }
        }
        val duration = SystemClock.elapsedRealtime() - start
        sample()
        assertSame(snapshot, result.snapshot)
        assertEquals(ComparisonStage.entries.toSet(), progress)
        for (stage in listOf(result.exact, result.visual, result.similar, result.burst))
            assertEquals(ComparisonCompletion.COMPLETE, stage.completion)
        val work = requireNotNull(result.visualScan).work
        assertTrue("Real model inference required", work.inferenceCalls > 0)
        assertEquals(0, work.originalReads)
        assertTrue("Actual main heartbeat samples required", gaps.isNotEmpty())
        for (photo in photos) {
            assertEquals(hashes.getValue(photo.uri), digest(photo.uri).toList())
            assertTrue(catalog.matchesCurrent(photo))
        }
        assertEquals(pending, dao.allPending().toSet())
        val sorted = gaps.sorted()
        Log.i("SPC_AUDIT_A11Y", "AUDIT_DENSE_ANALYSIS_OBSERVED rows=$n elapsed_ms=$duration events=$progressEvents " +
            "inferences=${work.inferenceCalls} memory_class_mb=${manager.memoryClass} low_ram=${manager.isLowRamDevice} " +
            "pss_kb=$samples heap_bytes=$heap native_bytes=$native fd=$fd " +
            "heartbeat_count=${gaps.size} p95_ms=${sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)]} " +
            "max_ms=${sorted.last()} strictmode_count=${violations.size} strictmode=${violations.groupingBy { it }.eachCount()}")
        Log.i("SPC_AUDIT_A11Y", "AUDIT_DENSE_ANALYSIS_PASS rows=$n all_stages=true unchanged=$n queue_unchanged=true")
    }

    private suspend fun verifyRepeatedResourceUse(
        context: android.content.Context, photo: GalleryPhoto, original: ByteArray
    ) {
        val resolver = context.contentResolver
        val expectedHash = original.joinToString("") { "%02x".format(it) }
        var maximumAllocation = 0
        suspend fun cycle(index: Int) {
            val maxSide = listOf(128, 512, 1024)[index % 3]
            val bitmap = decodeStillPreview(resolver, photo.uri, photo.name, maxSide)
            try {
                assertTrue(bitmap.width in 1..maxSide && bitmap.height in 1..maxSide)
                maximumAllocation = maxOf(maximumAllocation, bitmap.allocationByteCount)
            } finally { bitmap.recycle() }
            val frame = requireNotNull(com.marios.swipephotocleaner.ui.decodeOriginal(
                resolver, photo, androidx.compose.ui.unit.IntSize(1080, 2400),
                if (index % 2 == 0) 1f else 3f, androidx.compose.ui.geometry.Offset.Zero,
                detail = index % 2 != 0))
            try {
                assertEquals(frame.region.width, frame.bitmap.width)
                assertEquals(frame.region.height, frame.bitmap.height)
                assertTrue(frame.bitmap.width.toLong() * frame.bitmap.height <=
                    com.marios.swipephotocleaner.core.PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
                maximumAllocation = maxOf(maximumAllocation, frame.bitmap.allocationByteCount)
            } finally { frame.bitmap.recycle() }
            assertEquals(expectedHash, hashReadableMediaView(resolver, photo.uri))
        }
        fun sample(): String {
            val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
            val runtime = Runtime.getRuntime()
            val fds = java.io.File("/proc/self/fd").list()?.size ?: -1
            return listOf(pss.toLong(), runtime.totalMemory() - runtime.freeMemory(),
                Debug.getNativeHeapAllocatedSize(), fds.toLong()).joinToString(":")
        }
        repeat(2) { cycle(it) } // warm-up, separate from the measured cycles
        val samples = mutableListOf(sample())
        val start = SystemClock.elapsedRealtime()
        repeat(4) { batch ->
            repeat(6) { cycle(batch * 6 + it) }
            samples += sample()
        }
        Log.i("SPC_A05_PERF", "AUDIT_RESOURCE_CYCLES_PASS cycles=24 warmup=2 " +
            "still=26 original=26 digests=26 max_bitmap_bytes=$maximumAllocation " +
            "elapsed_ms=${SystemClock.elapsedRealtime() - start} " +
            "samples_pss_kb_java_bytes_native_bytes_fds=${samples.joinToString(",")}")
    }

    /** Exercise Android's actual XML parser and the production assessment
     * boundary without mutating any media or requiring a stale provider row. */
    private fun verifyXmpOriginalClaims() {
        val zone = ZoneOffset.UTC
        val current = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val original = requireNotNull(parseExifCapture("2020:07:01 22:30:00", "+00:00", "125"))
        val target = requireNotNull(original.instant).toEpochMilli()
        fun packet(attributes: String = "", children: String = "") = (
            "<rdf:Description xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#' " +
                "xmlns:exif='http://ns.adobe.com/exif/1.0/' " +
                "xmlns:xmp='http://ns.adobe.com/xap/1.0/' $attributes>$children</rdf:Description>"
            ).toByteArray(Charsets.UTF_8)
        fun checkPacket(bytes: ByteArray, expected: DateRepairReason, incomplete: Boolean) {
            val hints = readXmpDateHints(bytes)
            assertEquals(incomplete, hints == null)
            val assessed = assessCaptureDay(current, listOf(original) + hints.orEmpty(), zone,
                today = LocalDate.parse("2026-01-01"), xmpIncomplete = hints == null)
            assertEquals(expected, assessed.reason)
            val suggested = expected == DateRepairReason.ORIGINAL_DAY_DIFFERS
            assertEquals(if (suggested) DateRepairCategory.SUGGESTED else DateRepairCategory.NEEDS_REVIEW,
                assessed.category)
            assertEquals(if (suggested) target else null, assessed.suggestedInstant?.toEpochMilli())
            assertEquals(if (suggested) target else null, indexRefreshTarget(assessed, hints == null))
        }
        val invalid = listOf(
            packet("exif:DateTimeOriginal='not a date'"),
            packet("exif:DateTimeOriginal=''"),
            packet(children = "<exif:DateTimeOriginal>2020-02-30</exif:DateTimeOriginal>"),
            packet(children = "<exif:DateTimeOriginal/>"),
            packet("exif:DateTimeOriginal='2020-07-01T22:30:00Z'",
                "<exif:DateTimeOriginal>invalid</exif:DateTimeOriginal>")
        )
        invalid.forEach { checkPacket(it, DateRepairReason.INCOMPLETE_ORIGINAL_METADATA, true) }
        val conflicts = listOf(
            packet("exif:DateTimeOriginal='2021-07-01T22:30:00Z'"),
            packet(children = "<exif:DateTimeOriginal>2021-07-01</exif:DateTimeOriginal>")
        )
        conflicts.forEach { checkPacket(it, DateRepairReason.CONFLICTING_ORIGINAL, false) }
        val compatible = listOf(
            packet(), byteArrayOf(),
            packet("xmp:CreateDate='invalid'"),
            packet(children = "<xmp:CreateDate/>"),
            packet("exif:DateTimeOriginal='2020-07-01T22:30:00Z'"),
            packet(children = "<exif:DateTimeOriginal>2020-07-01</exif:DateTimeOriginal>")
        )
        compatible.forEach { checkPacket(it, DateRepairReason.ORIGINAL_DAY_DIFFERS, false) }
    }

    /** Actual provider fixture only. Editing the EXIF here is confined to this
     * test's newly created, app-owned JPEG, never a production repair path.
     * Some providers eagerly reindex on descriptor close; observe that
     * rather than forcing DATE_TAKEN or manufacturing a successful repair. */
    private suspend fun verifyDateRepairProviderFixture(context: android.content.Context,
        uri: Uri, catalog: MediaCatalog, digest: (Uri) -> ByteArray) {
        val resolver = context.contentResolver
        requireNotNull(resolver.openFileDescriptor(uri, "rw")).use { descriptor ->
            val exif = ExifInterface(descriptor.fileDescriptor)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:07:01 22:30:00")
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
            exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "125")
            exif.saveAttributes()
        }
        val originalBytes = digest(uri)
        val zone = ZoneOffset.UTC
        val expected = Instant.parse("2020-07-01T22:30:00.125Z").toEpochMilli()
        val reader = DateRepairReader(context)
        // The test's post-publication EXIF write can schedule asynchronous
        // provider reindexing after descriptor close. One matching query is
        // not quiescence. Observe an unchanged exact row over a bounded
        // quiet interval before starting the single read-only scan; accept
        // either indexed date, never wait for a preferred repair outcome.
        fun revision(photo: GalleryPhoto): String =
            "generation=${photo.generation} added=${photo.addedGeneration} " +
                "capture=${photo.captureMs} modified=${photo.modifiedMs} size=${photo.size}"
        val photo = withTimeout(15_000L) {
            var previous: GalleryPhoto? = null
            var stableSince = 0L
            var settled: GalleryPhoto? = null
            while (settled == null) {
                val current = catalog.loadPhotos().single { it.uri == uri }
                val coherent = catalog.matchesCurrent(current)
                val now = SystemClock.elapsedRealtime()
                if (!coherent || current != previous) {
                    if (current != previous) {
                        Log.i("SPC_DATE_REPAIR_FIXTURE", "row revision: ${revision(current)} coherent=$coherent")
                    }
                    previous = if (coherent) current else null
                    stableSince = now
                } else if (now - stableSince >= 1_500L) {
                    settled = current
                }
                if (settled == null) delay(100)
            }
            requireNotNull(settled)
        }
        Log.i("SPC_DATE_REPAIR_FIXTURE", "settled: ${revision(photo)}")
        assertArrayEquals(originalBytes, digest(uri))
        val day = Instant.ofEpochMilli(requireNotNull(
            com.marios.swipephotocleaner.core.effectiveGalleryDate(photo.captureMs, photo.modifiedMs)))
            .atZone(zone).toLocalDate()
        val bounded = reader.scan(listOf(photo), DateRepairScope(day.plusDays(1), day.plusDays(1)), zone) { done, total ->
            assertEquals(0, done)
            assertEquals(0, total)
        }
        assertTrue(bounded.rows.isEmpty())
        assertEquals(1, bounded.excludedOutsideRange)
        val undated = reader.scan(listOf(photo.copy(captureMs = null, modifiedMs = null)),
            DateRepairScope(day, day), zone) { done, total ->
            assertEquals(0, done)
            assertEquals(0, total)
        }
        assertTrue(undated.rows.isEmpty())
        assertEquals(1, undated.excludedUndated)

        val scan = reader.scan(listOf(photo), DateRepairScope(day, day), zone) { done, total ->
            assertEquals(1, total)
            assertTrue(done in 0..total)
        }
        val row = scan.rows.single()
        if (row.status != DateMetadataStatus.READ) {
            val current = catalog.loadPhotos().singleOrNull { it.uri == uri }
            Log.i("SPC_DATE_REPAIR_FIXTURE",
                "scan status=${row.status} before=${revision(photo)} after=${current?.let(::revision)} " +
                    "sameRow=${current == photo} currentMatches=${catalog.matchesCurrent(photo)}")
        }
        assertEquals("Single scan must read the settled exact provider row", DateMetadataStatus.READ, row.status)
        assertEquals(photo, row.photo)
        assertEquals(0, scan.excludedOutsideRange)
        val capture = row.evidence.single { it.source == CaptureEvidenceSource.EXIF_ORIGINAL }
        assertEquals(Instant.ofEpochMilli(expected), capture.instant)
        assertEquals(LocalDate.parse("2020-07-01"), capture.day)
        // Explicitly prove the reader still refuses a stale snapshot; the
        // fixture readiness observation must never weaken production checks.
        val staleSnapshot = photo.copy(generation = if (photo.generation == 1L) 2L else 1L)
        val staleRead = reader.scan(listOf(staleSnapshot), DateRepairScope(), zone) { _, _ -> }.rows.single()
        assertEquals(DateMetadataStatus.STALE, staleRead.status)
        assertTrue(staleRead.evidence.isEmpty())
        assertNull(staleRead.assessment)
        assertArrayEquals(originalBytes, digest(uri))
        val engine = DateRepairIndexRefresh(context)
        val actualTarget = indexRefreshTarget(row.assessment, row.xmpIncomplete)
        val owner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
        val result = try {
            assertEquals(IndexRefreshResult.NOT_ELIGIBLE,
                engine.refresh(row.copy(xmpIncomplete = true), zone, owner) { true })

            // Force a stale *test input*, not a provider mutation: even a
            // plausible original proposal must not scan a changed row.
            val stale = photo.copy(generation = if (photo.generation == 1L) 2L else 1L)
            assertNotEquals(photo, stale)
            val syntheticProposal = assessCaptureDay(Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(),
                listOf(capture), zone)
            assertEquals(expected, indexRefreshTarget(syntheticProposal, false))
            if (!DATE_INDEX_REFRESH_ENABLED) {
                // Even plausible eligible evidence and a live owner cannot
                // reach provider preflight or dispatch in the preview release.
                var approvalChecked = false
                val proposedRow = row.copy(assessment = syntheticProposal, xmpIncomplete = false)
                assertEquals(IndexRefreshResult.NOT_ELIGIBLE,
                    engine.refresh(proposedRow, zone, owner) { approvalChecked = true; true })
                assertEquals(IndexRefreshResult.NOT_ELIGIBLE,
                    engine.refresh(proposedRow.copy(photo = stale), zone, owner) { approvalChecked = true; true })
                assertFalse(approvalChecked)
                assertFalse(MediaBatchRuntime.indexCompletionPending.value)
            } else {
                assertEquals(IndexRefreshResult.STALE_OR_UNAVAILABLE,
                    engine.refresh(row.copy(assessment = syntheticProposal, xmpIncomplete = false), zone, owner) { false })
                assertEquals(IndexRefreshResult.STALE_OR_UNAVAILABLE,
                    engine.refresh(row.copy(photo = stale, assessment = syntheticProposal, xmpIncomplete = false),
                        zone, owner) { true })
                assertArrayEquals(originalBytes, digest(uri))
                assertTrue(catalog.matchesCurrent(photo))
                // The real provider fixture exercises the same one-shot scanner
                // reservation as the app. A fabricated stale owner cannot dispatch.
                if (actualTarget != null) {
                    assertEquals(IndexRefreshResult.STALE_OR_UNAVAILABLE,
                        engine.refresh(row, zone, "unowned-test-token") { true })
                }
            }
            engine.refresh(row, zone, owner) { true }
        } finally {
            MediaBatchRuntime.finish(owner, "Date fixture request finished; inspect provider evidence.")
            if (MediaBatchRuntime.indexCompletionPending.value) {
                // Observe the existing callback, not a second request. A
                // missing response fails this native test before fixture cleanup.
                withTimeout(10_000L) { MediaBatchRuntime.indexCompletionPending.first { !it } }
            }
        }
        assertFalse(MediaBatchRuntime.busy.value)
        assertFalse(MediaBatchRuntime.indexCompletionPending.value)
        val after = catalog.loadPhotos().single { it.uri == uri }
        assertEquals(photo.id, after.id)
        assertEquals(photo.volume, after.volume)
        assertEquals(photo.path, after.path)
        assertEquals(photo.name, after.name)
        assertEquals(photo.size, after.size)
        assertEquals(photo.databaseVersion, after.databaseVersion)
        assertEquals(photo.addedGeneration, after.addedGeneration)
        assertArrayEquals(originalBytes, digest(uri))
        if (!DATE_INDEX_REFRESH_ENABLED || actualTarget == null) {
            assertEquals(IndexRefreshResult.NOT_ELIGIBLE, result)
            assertEquals(photo.captureMs, after.captureMs)
        } else {
            assertEquals(expected, actualTarget)
            when (result) {
                IndexRefreshResult.VERIFIED -> assertEquals(expected, after.captureMs)
                IndexRefreshResult.UNCHANGED -> assertEquals(photo.captureMs, after.captureMs)
                IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED -> {
                    assertNotEquals(expected, after.captureMs)
                    assertEquals(capture.day, Instant.ofEpochMilli(requireNotNull(after.captureMs)).atZone(zone).toLocalDate())
                }
                IndexRefreshResult.DIFFERENT_DATE -> assertNotEquals(expected, after.captureMs)
                IndexRefreshResult.STALE_OR_UNAVAILABLE, IndexRefreshResult.REQUEST_UNVERIFIED -> Unit
                IndexRefreshResult.NOT_ELIGIBLE -> fail("Eligible original rejected as ineligible")
            }
        }
        // This is an outcome marker, not a promise of actual index correction.
        val requestBoundaryReached = result !in setOf(IndexRefreshResult.NOT_ELIGIBLE, IndexRefreshResult.STALE_OR_UNAVAILABLE)
        Log.i("SPC_DATE_REPAIR_FIXTURE", "DATE_REPAIR_PROVIDER_FIXTURE eligible=${actualTarget != null} request_boundary=$requestBoundaryReached outcome=$result capability_enabled=$DATE_INDEX_REFRESH_ENABLED " +
            "before=${photo.captureMs} after=${after.captureMs} original=$expected bytes_unchanged=true")
    }
}
