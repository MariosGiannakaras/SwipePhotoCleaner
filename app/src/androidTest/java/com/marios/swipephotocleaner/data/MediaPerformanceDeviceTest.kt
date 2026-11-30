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
        val resolver = context.contentResolver
        val run = System.nanoTime()
        val source = "Pictures/SPCA05_${run}/"
        val destination = "Pictures/SPCA05Moved_${run}/"
        val owned = mutableListOf<Uri>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

        fun create(index: Int, width: Int, height: Int, textured: Boolean): Uri {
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
                    val rng = Random(508)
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
        } finally {
            db.close()
            // Never delete foreign/user media; only URIs created by this test.
            owned.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
        }
    }
}
