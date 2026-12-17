package com.marios.swipephotocleaner.ui

import android.graphics.BitmapFactory
import android.graphics.drawable.AnimatedVectorDrawable
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.marios.swipephotocleaner.R
import com.marios.swipephotocleaner.data.DiskUsage
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.MediaUsage
import com.marios.swipephotocleaner.data.StorageCategories
import com.marios.swipephotocleaner.data.StorageUsage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Test-owned clock and synthetic metadata; no provider, permission or media mutation. */
@RunWith(AndroidJUnit4::class)
class HomeMotionDeviceTest {
    private class TestMotionScale : MotionDurationScale {
        @Volatile override var scaleFactor = 1f
    }
    private val scale = TestMotionScale()
    @get:Rule val compose = createComposeRule(effectContext = scale)

    @Test fun firstHomeEntranceRendersGroupsWithoutMovingTargetsOrReplaying() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val drawable = instrumentation.targetContext.getDrawable(R.drawable.ic_splash_animated)
        assertTrue(drawable is AnimatedVectorDrawable)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val themed = android.view.ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SwipePhotoCleaner)
            val behavior = android.util.TypedValue()
            assertTrue(themed.theme.resolveAttribute(android.R.attr.windowSplashScreenBehavior, behavior, true))
            assertEquals("Android 13+ must prefer the actual splash icon", 1, behavior.data)
        }
        // Inflates the actual packaged vector/animator resources on Android.
        instrumentation.runOnMainSync {
            val animated = drawable as AnimatedVectorDrawable
            animated.start(); animated.stop()
        }
        val device = UiDevice.getInstance(instrumentation)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $directory")
        fun capture(label: String, official: Boolean = true): android.graphics.Bitmap {
            compose.waitForIdle()
            val path = if (official) "$directory/$label.png" else "/data/local/tmp/spc-home-$label.png"
            device.executeShellCommand("screencap -p $path")
            return try {
                ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.uiAutomation.executeShellCommand("cat $path")
                ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
            } finally { if (!official) device.executeShellCommand("rm -f $path") }
        }
        fun delta(a: android.graphics.Bitmap, b: android.graphics.Bitmap): Double {
            assertEquals(a.width, b.width); assertEquals(a.height, b.height)
            var sum = 0L; var samples = 0
            for (y in a.height / 12 until a.height * 2 / 3 step 5) {
                for (x in a.width / 12 until a.width * 11 / 12 step 5) {
                    val left = a.getPixel(x, y); val right = b.getPixel(x, y)
                    sum += kotlin.math.abs(android.graphics.Color.red(left) - android.graphics.Color.red(right))
                    sum += kotlin.math.abs(android.graphics.Color.green(left) - android.graphics.Color.green(right))
                    sum += kotlin.math.abs(android.graphics.Color.blue(left) - android.graphics.Color.blue(right))
                    samples += 3
                }
            }
            return sum.toDouble() / samples
        }
        // The Compose test clock is frozen at each stationary phase, but
        // screencap samples the real compositor and a touch ripple may still
        // be committing. Observe each phase independently (never wait for
        // the next phase to match the previous one or relax its assertion).
        fun captureStable(label: String, official: Boolean = true): android.graphics.Bitmap {
            var previous = capture(label, official)
            val observed = mutableListOf<Double>()
            try {
                repeat(4) {
                    android.os.SystemClock.sleep(120)
                    val current = capture(label, official)
                    val change = delta(previous, current)
                    observed += change
                    previous.recycle()
                    previous = current
                    if (change < 0.05) {
                        android.util.Log.i("SPC_M07_GESTURE", "home-motion stable phase=$label changes=$observed")
                        return previous
                    }
                }
                error("Physical Home phase did not stabilize: $label changes=$observed")
            } catch (failure: Throwable) {
                previous.recycle()
                throw failure
            }
        }
        val visible = mutableStateOf(true)
        val presented = mutableStateOf(false)
        val awaitingCallback = mutableStateOf(true)
        val suppressed = mutableStateOf(false)
        val played = mutableStateOf(false)
        val pairs = mutableStateOf(listOf(FolderPair(42, "Pictures/A/", "Pictures/B/")))
        var starts = 0; var taps = 0
        val categories = StorageCategories(
            images = MediaUsage(12345, 37_000_000_000L),
            screenshots = MediaUsage(420, 400_000_000L),
            videos = MediaUsage(712, 12_000_000_000L)
        )
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                OrganizerTheme(Appearance.DARK) {
                    Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = OrganizerDarkColors.background) {
                        if (visible.value) HomeScreen(pairs.value, emptyList(), emptyList(),
                            onCreate = { taps++ }, onEdit = {}, onSort = {}, onReview = { _, _ -> },
                            onSettings = {}, onReorder = { _, done -> done(true) },
                            animateEntrance = !played.value,
                            entranceReady = presented.value,
                            entranceAwaitingCallback = awaitingCallback.value,
                            entranceSuppressed = suppressed.value,
                            onEntranceStarted = { starts++; played.value = true }, storageHeader = {
                                StorageUsageHeader(HomeStorage(DiskUsage(128_000_000_000, 64_000_000_000), false,
                                    StorageUsage(categories, categories)), MediaAccess.FULL, MediaAccess.FULL,
                                    false, false, {}, {}, {})
                            }) else Text("Away")
                    }
                }
            }
            // Simulate the late transfer in #190/#197: the first real Home
            // frame is already staged, but its clock has not started.
            // Initial touch remains available; waiting cannot consume it.
            compose.mainClock.advanceTimeBy(1500)
            compose.runOnIdle { assertEquals(0, starts) }
            val initial = capture("home-initial-diagnostic")
            val create = compose.onNodeWithTag("homeNewPair")
            create.assertIsEnabled().performTouchInput { click() }
            compose.runOnIdle { assertEquals(1, taps); assertEquals(0, starts) }
            // Isolate native ownership from the preceding intentional touch.
            // Settle its feedback while still awaiting the callback, then
            // compare two independently stable, otherwise identical phases.
            compose.mainClock.advanceTimeBy(700)
            val awaiting = captureStable("home-awaiting-diagnostic")
            compose.runOnIdle { assertEquals(0, starts); awaitingCallback.value = false }
            compose.mainClock.advanceTimeBy(700)
            val armed = captureStable("home-armed-diagnostic")
            val ownershipDelta = try { delta(awaiting, armed) }
                finally { awaiting.recycle(); armed.recycle() }
            compose.runOnIdle { assertEquals(0, starts); presented.value = true }
            compose.mainClock.advanceTimeBy(80)
            val earlyBounds = create.fetchSemanticsNode().boundsInRoot
            create.assertIsEnabled()
            val early = capture("home-entrance-early")
            // Actual touch during the entrance must not be delayed or dropped.
            create.performTouchInput { click() }
            compose.runOnIdle { assertEquals(2, taps); assertEquals(1, starts) }
            compose.mainClock.advanceTimeBy(160)
            val middle = capture("home-entrance-mid")
            compose.mainClock.advanceTimeBy(600)
            val settled = captureStable("home-entrance-settled")
            try {
                val settledBounds = create.fetchSemanticsNode().boundsInRoot
                assertEquals(earlyBounds.width, settledBounds.width, 1f)
                assertEquals(earlyBounds.height, settledBounds.height, 1f)
                assertEquals(earlyBounds.left, settledBounds.left, 1f)
                val shift = earlyBounds.top - settledBounds.top
                assertTrue("Only the bounded entrance layer may move: $shift",
                    shift >= 0f && shift <= with(compose.density) { 8.dp.toPx() } + 1f)
                val initialDelta = delta(initial, settled)
                android.util.Log.i("SPC_M07_GESTURE", "home-motion initialDelta=$initialDelta ownershipDelta=$ownershipDelta")
                assertTrue("First visible Home must not flash fully assembled: $initialDelta", initialDelta > 0.5)
                assertTrue("Native ownership alone must not change staged pixels: $ownershipDelta", ownershipDelta < 0.2)
                assertTrue("Actual animated Home must differ from settled pixels", delta(early, settled) > 0.5)
                assertTrue("Stagger must still be visibly progressing", delta(early, middle) > 0.5)
                assertTrue("Middle must differ from settled frame", delta(middle, settled) > 0.2)
            } finally { initial.recycle(); early.recycle(); middle.recycle() }
            // Expanded storage uses its existing control; verify measured breakdown,
            // explicit category keys, and reversible disclosure on actual UI.
            val details = compose.onNodeWithTag("storageDetails")
            details.performTouchInput { click() }
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithTag("storageBreakdown").assertIsDisplayed()
            compose.onNodeWithTag("storagePhotoLine").assertTextContains("Photos: 12765", substring = true)
            compose.onNodeWithTag("storageScreenshotSubset").assertTextContains(
                "Screenshots (estimated subset): 420", substring = true)
            capture("home-storage-expanded").recycle()
            details.performTouchInput { click() }
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithTag("storageBreakdown").assertDoesNotExist()
            // A route return and data re-emission must not restart the entry.
            compose.runOnIdle { visible.value = false }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(80)
            compose.onNodeWithTag("homeNewPair").assertIsEnabled()
            compose.runOnIdle { pairs.value = pairs.value.toList(); assertEquals(1, starts) }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { assertEquals(1, starts); assertEquals(2, taps) }
            // Warm/embedded and missing-callback escape are SKIP, including
            // a late callback and navigation. No entrance may replay.
            compose.runOnIdle { visible.value = false; played.value = false; suppressed.value = true
                presented.value = false; awaitingCallback.value = true }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(80)
            val warm = captureStable("warm", official = false)
            // Separately exercise WAITING -> SKIP after a missing transfer.
            compose.runOnIdle { visible.value = false; suppressed.value = false }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(80)
            val reserved = captureStable("reserved", official = false)
            compose.runOnIdle { suppressed.value = true }
            compose.mainClock.advanceTimeByFrame()
            val skipped = captureStable("skipped", official = false)
            compose.runOnIdle { awaitingCallback.value = false; presented.value = true }
            compose.mainClock.advanceTimeBy(80)
            val afterLate = captureStable("late", official = false)
            try {
                assertTrue("Missing-transfer escape settles staged Home", delta(reserved, skipped) > 0.5)
                assertTrue("SKIP stays settled despite callback", delta(skipped, afterLate) < 0.2)
                assertTrue("No-splash Home stays fully visible", delta(warm, settled) < 0.5)
                assertTrue("Missing-transfer escape stays fully visible", delta(skipped, settled) < 0.5)
                compose.runOnIdle { assertEquals(1, starts) }
            } finally { warm.recycle(); reserved.recycle(); skipped.recycle(); afterLate.recycle(); settled.recycle() }
            // With a zero duration scale, the same startup clock settles at the
            // first frames rather than enforcing the 360 ms animation.
            compose.runOnIdle { visible.value = false; played.value = false; suppressed.value = false; scale.scaleFactor = 0f }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(64)
            val reduced = captureStable("home-entrance-reduced")
            compose.mainClock.advanceTimeBy(600)
            val reducedSettled = captureStable("home-entrance-reduced-settled")
            try { assertTrue("Disabled animation must settle immediately", delta(reduced, reducedSettled) < 0.5) }
            finally { reduced.recycle(); reducedSettled.recycle() }
            compose.runOnIdle { assertEquals(2, starts); assertEquals(2, taps) }
        } finally { compose.mainClock.autoAdvance = true }
    }
}
