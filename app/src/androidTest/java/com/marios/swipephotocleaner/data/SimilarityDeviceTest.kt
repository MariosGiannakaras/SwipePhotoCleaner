package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.MainActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.marios.swipephotocleaner.core.PhotoSimilarity
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.SortScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class SimilarityDeviceTest {
    @Test fun bundledModelExecutesLocallyAndExactVisualScannerNeverWritesMedia() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_VIDEO)
        val resolver = context.contentResolver
        val directory = "Pictures/SPCSimilarity_${System.nanoTime()}/"
        val owned = mutableListOf<Uri>()
        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(224 * 224) { i ->
                val x = i % 224; val y = i / 224
                Color.rgb((x * 3 + y) % 256, (y * 2 + x) % 256, (x + y * 5) % 256)
            }
            bitmap.setPixels(pixels, 0, 224, 0, 0, 224, 224)
            val embedder = ImageEmbedder.createFromOptions(context, ImageEmbedder.ImageEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("mobilenet_v3_small.tflite").build())
                .setL2Normalize(true).build())
            try {
                val image = BitmapImageBuilder(requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))).build()
                try {
                    val embedding = embedder.embed(image).embeddingResult().embeddings().first().floatEmbedding()
                    assertEquals(1024, embedding.size)
                    val vector = requireNotNull(PhotoSimilarity.quantize(embedding))
                    assertEquals(1.0, PhotoSimilarity.cosine(vector, vector), 0.0001)
                } finally { image.close() }
            } finally { embedder.close() }

            fun create(name: String, bytes: ByteArray, mime: String): Uri {
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                ))
                owned += uri
                requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                return uri
            }
            fun encoded(format: Bitmap.CompressFormat, quality: Int) =
                ByteArrayOutputStream().also { assertTrue(bitmap.compress(format, quality, it)) }.toByteArray()
            val png = encoded(Bitmap.CompressFormat.PNG, 100)
            val jpeg = encoded(Bitmap.CompressFormat.JPEG, 92)
            val a = create("a.png", png, "image/png")
            val b = create("b.png", png, "image/png")
            val c = create("c.jpg", jpeg, "image/jpeg")
            val inputs = MediaCatalog(context).loadPhotos().filter { it.uri in owned }
            assertEquals(3, inputs.size)
            val scanner = SimilarityScanner(context)
            val result = scanner.scan(inputs) {}
            assertTrue(result.groups.any { it.kind == SimilarityKind.EXACT &&
                it.photos.map { p -> p.uri }.toSet() == setOf(a, b) })
            assertTrue(result.groups.any { it.kind == SimilarityKind.VISUAL &&
                it.photos.map { p -> p.uri }.containsAll(listOf(a, b, c)) })
            val usage = StorageUsageReader(context).read(inputs)
            assertEquals(3L, usage.images.count)
            assertEquals(inputs.sumOf { it.size }, usage.images.bytes)
            assertTrue(usage.videoAccess)
            assertNotNull(usage.videos)
            val again = scanner.scan(inputs) {}
            assertEquals(result.groups.map { it.id }, again.groups.map { it.id })
            // Actual Compose route: top storage summary, on-demand sheet, and
            // isolated group sorting without touching the existing queue.
            val dao = AppDatabase.get(context).dao()
            val pair = FolderPair(leftPath = "Pictures/SPCLeft_${System.nanoTime()}/",
                rightPath = "Pictures/SPCRight_${System.nanoTime()}/", name = "Similarity validation")
            val pairId = dao.savePairWithOrder(pair) ?: error("Could not insert test pair")
            val scopePrefs = context.getSharedPreferences("sort_scopes", android.content.Context.MODE_PRIVATE)
            val folderPreference = "pair:$pairId:folders"
            assertTrue(scopePrefs.edit().putStringSet(folderPreference,
                setOf(SortScope.folderKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, directory))).commit())
            val beforeQueue = dao.allPending().toSet()
            val device = UiDevice.getInstance(instrumentation)
            fun node(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 30_000)) {
                "Missing actual UI: $text"
            }
            fun capture(label: String) {
                device.waitForIdle()
                val dir = "/data/local/tmp/SwipePhotoCleanerM07"
                device.executeShellCommand("mkdir -p $dir")
                device.executeShellCommand("screencap -p $dir/$label.png")
                assertTrue(device.executeShellCommand("ls -l $dir/$label.png").contains("$label.png"))
            }
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    node("Device storage")
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Photos:")), 30_000))
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Videos:")), 30_000))
                    capture("home-storage")
                    // The header is scrollable so existing pair actions remain
                    // reachable under large device font settings.
                    if (!device.hasObject(By.text("Similarity validation"))) {
                        UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView("Similarity validation")
                    }
                    node("Similarity validation")
                    val card = requireNotNull(device.wait(Until.findObject(By.res("pairCard:$pairId")), 15_000))
                    val sort = card.findObject(By.text("Start / Continue sorting"))
                    if (sort != null) sort.click() else {
                        UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView("Start / Continue sorting")
                        requireNotNull(device.findObject(By.res("pairCard:$pairId"))
                            ?.findObject(By.text("Start / Continue sorting"))).click()
                    }
                    requireNotNull(device.wait(Until.findObject(By.text("Find similar").enabled(true)), 30_000)).click()
                    node("Possible matches only. Inspect each photo before sorting.")
                    try { assertDarkPhotoSheetStatusBar(scenario, "Find similar photos") }
                    finally { capture("similarity-results") }
                    node("2 photos").click()
                    requireNotNull(device.wait(Until.findObject(By.textStartsWith("Exact files · 2 remaining")), 30_000))
                    node("Clear group").click()
                    requireNotNull(device.wait(Until.findObject(By.text("Find similar").enabled(true)), 30_000))
                }
                assertEquals(beforeQueue, dao.allPending().toSet())
            } finally {
                dao.deletePair(pair.copy(id = pairId))
                scopePrefs.edit().remove(folderPreference).commit()
            }
            for ((uri, original) in listOf(a to png, b to png, c to jpeg)) {
                assertArrayEquals(original, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        } finally {
            bitmap.recycle()
            owned.forEach { resolver.delete(it, null, null) }
        }
    }
}
