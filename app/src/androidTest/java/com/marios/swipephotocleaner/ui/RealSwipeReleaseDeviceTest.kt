package com.marios.swipephotocleaner.ui

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.MotionDurationScale
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.mediaReadAccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Native touch and real Compose frame clock. Sparse Window PixelCopy
 * checks the endpoints; a host physical-display recorder observes release
 * without the repeated guest/GPU readbacks that stalled CI #204. */
@RunWith(AndroidJUnit4::class)
class RealSwipeReleaseDeviceTest {
    private data class Frame(val time: Long, val copied: Long, val blue: Int, val yellow: Int,
                             val mixed: Int, val mixedBlue: Double, val total: Int)

    @Test fun acceptedReleaseShowsDistinctRealTimeBlendedFrames() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        // This lane starts from a clean install after the independent launch test.
        // Own JPEGs can supply thumbnails without a gallery permission, but the
        // production original-frame owner requires readable photo access.
        val accessBefore = mediaReadAccess(context, MediaKind.PHOTO)
        if (accessBefore != MediaAccess.FULL) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.READ_MEDIA_IMAGES
            )
        }
        val accessAfter = mediaReadAccess(context, MediaKind.PHOTO)
        android.util.Log.i("SPC_M07_GESTURE",
            "real-release original access before=$accessBefore after=$accessAfter")
        assertEquals("Motion fixture requires full photo read access", MediaAccess.FULL, accessAfter)
        val device = UiDevice.getInstance(instrumentation)
        val uris = mutableListOf<Uri>()
        val scale = device.executeShellCommand("settings get global animator_duration_scale").trim()
        require(scale == "null" || scale.toFloatOrNull()?.let { it.isFinite() && it >= 0f } == true)
        val originalMotionScale = scale.toFloatOrNull() ?: 1f
        fun providerScale(): Float = Settings.Global.getFloat(
            resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        )
        fun restoreScale() {
            if (device.executeShellCommand("settings get global animator_duration_scale").trim() != scale) {
                device.executeShellCommand(if (scale == "null") "settings delete global animator_duration_scale"
                    else "settings put global animator_duration_scale $scale")
            }
            assertEquals(scale, device.executeShellCommand("settings get global animator_duration_scale").trim())
        }
        val worker = HandlerThread("release-window-pixels").apply { start() }
        val handler = Handler(worker.looper)
        val bitmap = Bitmap.createBitmap(180, 360, Bitmap.Config.ARGB_8888)
        fun fixture(name: String, color: Int): GalleryPhoto {
            val path = "Pictures/SwipePhotoCleanerRealRelease/"
            val uri = requireNotNull(resolver.insert(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            ))
            uris += uri
            val pixels = Bitmap.createBitmap(320, 560, Bitmap.Config.ARGB_8888)
            try {
                pixels.eraseColor(color)
                resolver.openOutputStream(uri, "w")!!.use {
                    check(pixels.compress(Bitmap.CompressFormat.JPEG, 95, it))
                }
            } finally { pixels.recycle() }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            val id = ContentUris.parseId(uri)
            return GalleryPhoto(id, uri, "external_primary", path, name, id, id, 0L)
        }
        fun capture(window: Window): Frame? {
            val ready = CountDownLatch(1)
            var result = PixelCopy.ERROR_UNKNOWN
            val requested = SystemClock.uptimeMillis()
            try {
                PixelCopy.request(window, bitmap, { status -> result = status; ready.countDown() }, handler)
            } catch (_: IllegalArgumentException) {
                // Activity may be resumed before its first window buffer.
                return null
            }
            check(ready.await(2, TimeUnit.SECONDS)) { "Window pixel copy timed out" }
            if (result != PixelCopy.SUCCESS) return null
            val copied = SystemClock.uptimeMillis()
            var blue = 0
            var yellow = 0
            var mixed = 0
            var blueSum = 0
            var total = 0
            for (y in 180 until 252 step 3) for (x in 18 until 162 step 3) {
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                if (b >= 220 && r <= 40 && g <= 40) blue++
                if (r >= 220 && g >= 220 && b <= 40) yellow++
                // Inspect actual composited blue over yellow, not the tint,
                // letterbox, antialiased edge or a generic image hash.
                if (r in 25..230 && g in 25..230 && b in 25..230 &&
                    kotlin.math.abs(r - g) < 25 && r + b in 220..285) {
                    mixed++
                    blueSum += b
                }
                total++
            }
            return Frame(requested, copied, blue, yellow, mixed,
                if (mixed == 0) 0.0 else blueSum.toDouble() / mixed, total)
        }
        fun awaitFrame(window: Window, predicate: (Frame) -> Boolean): Frame {
            val deadline = SystemClock.uptimeMillis() + 12_000
            var last: Frame? = null
            while (SystemClock.uptimeMillis() < deadline) {
                last = capture(window)
                if (last != null && predicate(last)) return last
                SystemClock.sleep(24)
            }
            error("Expected real window state; last=$last")
        }
        try {
            // Keep the original system scale until a real window is composed.
            // AndroidX caches the scale in an application-scoped StateFlow.
            // Writing while its last window is disposed can miss the observer.
            val first = fixture("real-release-blue.jpg", Color.BLUE)
            val second = fixture("real-release-yellow.jpg", Color.YELLOW)
            val current = mutableStateOf<GalleryPhoto?>(first)
            val next = mutableStateOf<GalleryPhoto?>(second)
            val accepted = AtomicInteger()
            val acceptedAt = AtomicLong(0L)
            val acceptedMarker = mutableStateOf(false)
            val composeScale = AtomicReference<Float?>()
            val scaleReady = CountDownLatch(1)
            val scaleChanges = AtomicInteger()
            val scaleObserver = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) { scaleChanges.incrementAndGet() }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                lateinit var window: Window
                scenario.onActivity { activity ->
                    window = activity.window
                    activity.setContent {
                        // Read the actual animation context, not merely the
                        // Settings provider (whose observer can update later).
                        LaunchedEffect(Unit) {
                            val motion = coroutineContext[MotionDurationScale]
                            // Access the real scale first: AndroidX may start observing
                            // lazily. Publish readiness only after two real window frames.
                            composeScale.set(motion?.scaleFactor)
                            withFrameNanos { }
                            withFrameNanos { }
                            scaleReady.countDown()
                            while (true) {
                                composeScale.set(motion?.scaleFactor)
                                delay(32)
                            }
                        }
                        MaterialTheme {
                            fun accept(): Boolean {
                                acceptedAt.set(SystemClock.uptimeMillis())
                                accepted.incrementAndGet()
                                acceptedMarker.value = true
                                current.value = next.value
                                next.value = null
                                return true
                            }
                            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                                SwipePhoto(current.value, next.value, "Trash", "Keep",
                                    onLeft = { accept() }, onRight = { accept() },
                                    onNext = { false }, onPrevious = { false },
                                    modifier = Modifier.fillMaxSize())
                                // Test-only visual timestamp of accepted callback.
                                // Fixed outside sampled photo region; no pointer
                                // handler, semantic action or product-layer change.
                                Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                                    .size(24.dp).background(if (acceptedMarker.value)
                                        ComposeColor.Cyan else ComposeColor.Magenta))
                            }
                        }
                    }
                }
                fun awaitScale(expected: Float, phase: String, afterChange: Int? = null) {
                    val deadline = SystemClock.uptimeMillis() + 8_000
                    fun observedChange() = afterChange == null || scaleChanges.get() > afterChange
                    while ((providerScale() != expected || composeScale.get() != expected || !observedChange()) &&
                        SystemClock.uptimeMillis() < deadline) {
                        SystemClock.sleep(32)
                    }
                    val provider = providerScale()
                    val inherited = composeScale.get()
                    android.util.Log.i("SPC_M07_GESTURE",
                        "real-release scale phase=$phase provider=$provider inherited=$inherited expected=$expected " +
                            "observerChanges=${scaleChanges.get()} afterChange=$afterChange")
                    check(provider == expected && inherited == expected && observedChange()) {
                        "Compose motion context $phase: provider=$provider inherited=$inherited expected=$expected " +
                            "observerChanges=${scaleChanges.get()} afterChange=$afterChange"
                    }
                }
                fun changeScale(value: Float, phase: String) {
                    // Observe a real setting change, not a same-value write.
                    check(providerScale() != value) { "No system motion change for $phase" }
                    val before = scaleChanges.get()
                    device.executeShellCommand("settings put global animator_duration_scale $value")
                    awaitScale(value, phase, afterChange = before)
                }
                // Independent provider observer distinguishes a missing settings
                // notification from a stale inherited Compose context. No manual
                // notification, context override, or repeat write on failure.
                resolver.registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, scaleObserver
                )
                try {
                    // The initial real pixels and inherited context precede
                    // the write. Keep this same window/subscription alive
                    // through activation, both gestures and restoration.
                    awaitFrame(window) { it.blue > it.total / 2 }
                    check(scaleReady.await(8, TimeUnit.SECONDS)) { "No inherited window MotionDurationScale frame readiness" }
                    instrumentation.waitForIdleSync()
                    val initial = providerScale()
                    awaitScale(initial, "initial")
                    if (initial != 0f) changeScale(0f, "reduced")
                    changeScale(1f, "normal")
                    fun awaitHost(direction: String, phase: String, expected: String, timeoutMs: Long) {
                        val deadline = SystemClock.uptimeMillis() + timeoutMs
                        val path = "/data/local/tmp/spc-d15-$direction-$phase"
                        var observed = ""
                        while (SystemClock.uptimeMillis() < deadline) {
                            observed = device.executeShellCommand("cat $path 2>/dev/null").trim()
                            if (observed.isNotEmpty()) break
                            SystemClock.sleep(80)
                        }
                        check(observed == expected) {
                            "Host physical recorder $direction/$phase expected=$expected observed=$observed"
                        }
                    }
                    var settledViewport: IntSize? = null
                    for (right in listOf(true, false)) {
                        val direction = if (right) "right" else "left"
                        scenario.onActivity {
                            acceptedMarker.value = false
                            acceptedAt.set(0L)
                            current.value = first
                            next.value = second
                        }
                        val resting = awaitFrame(window) { it.blue > it.total / 2 }
                        val geometry = IntArray(4)
                        scenario.onActivity {
                            val decor = it.window.decorView
                            val pos = IntArray(2)
                            decor.getLocationOnScreen(pos)
                            geometry[0] = pos[0]; geometry[1] = pos[1]
                            geometry[2] = decor.width; geometry[3] = decor.height
                        }
                        val startX = geometry[0] + geometry[2] * (if (right) .32f else .68f)
                        val endX = geometry[0] + geometry[2] * (if (right) .68f else .32f)
                        val y = geometry[1] + geometry[3] * .53f
                        val down = SystemClock.uptimeMillis()
                        fun touch(action: Int, x: Float, sync: Boolean = true) {
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                            try {
                                event.source = InputDevice.SOURCE_TOUCHSCREEN
                                check(instrumentation.uiAutomation.injectInputEvent(event, sync))
                            } finally { event.recycle() }
                        }
                        touch(MotionEvent.ACTION_DOWN, startX)
                        var released = false
                        try {
                            for (i in 1..12) {
                                SystemClock.sleep(16)
                                touch(MotionEvent.ACTION_MOVE, startX + (endX - startX) * i / 12)
                            }
                            val held = awaitFrame(window) { it.blue > it.total / 10 && it.yellow > it.total / 10 }
                            assertTrue("Held card must remain opaque: $held", held.mixed < held.total / 20)
                            assertTrue(held.time >= resting.time)
                            // Host recorder is already listening on a fresh
                            // run-specific trace. Begin with a genuinely held
                            // opaque frame and never copy guest pixels during
                            // the animation. No app clock or scale override.
                            android.util.Log.i("SPC_M07_GESTURE", "real-release host phase=held direction=$direction")
                            awaitHost(direction, "ready", "READY", 15_000)
                            val up = SystemClock.uptimeMillis()
                            touch(MotionEvent.ACTION_UP, endX, sync = false)
                            released = true
                            val injected = SystemClock.uptimeMillis()
                            // Do not request *any* guest PixelCopy while the
                            // independent recorder owns the display (#205
                            // settled copy timed out). The host alone proves
                            // the real sharp endpoint, not a delayed readback.
                            val expectedCount = if (right) 1 else 2
                            val acceptedDeadline = up + 1_000L
                            while (accepted.get() < expectedCount && SystemClock.uptimeMillis() < acceptedDeadline) {
                                SystemClock.sleep(16)
                            }
                            val callbackMs = acceptedAt.get() - up
                            check(callbackMs in 0L..500L) { "Accepted callback outside input bound: $callbackMs ms" }
                            assertEquals(expectedCount, accepted.get())
                            check(composeScale.get() == 1f) { "Inherited motion scale changed at acceptance" }
                            android.util.Log.i("SPC_M07_GESTURE",
                                "real-release right=$right scale=${composeScale.get()} upDispatchMs=${injected - up} callbackMs=$callbackMs")
                            android.util.Log.i("SPC_M07_GESTURE",
                                "real-release host phase=accepted direction=$direction callbackMs=$callbackMs")
                            // Recorder tail is test-only; no guest shell
                            // polling during the 500 ms evidence interval.
                            SystemClock.sleep(1_000)
                            awaitHost(direction, "result", "PASS", 60_000)
                            check(providerScale() == 1f && composeScale.get() == 1f) {
                                "Motion scale changed during release: provider=${providerScale()} inherited=${composeScale.get()}"
                            }
                            assertEquals(expectedCount, accepted.get())
                            // Recorder has acknowledged PASS: accessibility reads
                            // here cannot compete with physical motion capture.
                            assertEquals(MediaAccess.FULL, mediaReadAccess(context, MediaKind.PHOTO))
                            val settled = requireNotNull(device.wait(
                                Until.findObject(By.res("sortPhoto:${second.uri}")), 5_000L
                            )) { "Missing settled photo viewport: $direction" }
                            val bounds = settled.visibleBounds
                            check(bounds.width() > 0 && bounds.height() > 0)
                            settledViewport = IntSize(bounds.width(), bounds.height())
                            instrumentation.waitForIdleSync()
                            check(!device.hasObject(By.text("Original unavailable"))) {
                                "Original preview unavailable after $direction release"
                            }
                            android.util.Log.i("SPC_M07_GESTURE", "real-release original UI direction=$direction no_error=true")
                        } finally {
                            if (!released) touch(MotionEvent.ACTION_CANCEL, endX)
                        }
                    }
                    // Independently exercise the exact production original decoder
                    // on both real JPEGs, after both recorder acknowledgements.
                    // A colored thumbnail and absence of an error alone do not
                    // prove that original decoding succeeded.
                    val viewport = requireNotNull(settledViewport)
                    for (fixture in listOf(first, second)) {
                        val original = requireNotNull(runBlocking {
                            withTimeout(8_000L) {
                                decodeOriginal(resolver, fixture, viewport, 1f, Offset.Zero, false)
                            }
                        }) { "Original decode failed for ${fixture.name}" }
                        try {
                            assertEquals(320, original.sourceWidth)
                            assertEquals(560, original.sourceHeight)
                            assertTrue(original.bitmap.width > 0 && original.bitmap.height > 0)
                            val center = original.bitmap.getPixel(original.bitmap.width / 2, original.bitmap.height / 2)
                            if (fixture == first) {
                                assertTrue(Color.blue(center) >= 220 && Color.red(center) <= 40 && Color.green(center) <= 40)
                            } else {
                                assertTrue(Color.red(center) >= 220 && Color.green(center) >= 220 && Color.blue(center) <= 40)
                            }
                            android.util.Log.i("SPC_M07_GESTURE", "real-release original decode ${fixture.name} PASS")
                        } finally { original.bitmap.recycle() }
                    }
                    instrumentation.waitForIdleSync()
                    check(!device.hasObject(By.text("Original unavailable"))) { "Original preview unavailable after decode verification" }
                } finally {
                    try {
                        restoreScale()
                        if (composeScale.get() != null) awaitScale(originalMotionScale, "restored")
                    } finally {
                        resolver.unregisterContentObserver(scaleObserver)
                    }
                }
            }
        } finally {
            worker.quitSafely()
            worker.join(2_000)
            bitmap.recycle()
            uris.forEach { runCatching { resolver.delete(it, null, null) } }
            // Also restore if ActivityScenario failed before reaching its
            // live-window finally. In the normal path this is a read/check.
            restoreScale()
        }
    }
}
