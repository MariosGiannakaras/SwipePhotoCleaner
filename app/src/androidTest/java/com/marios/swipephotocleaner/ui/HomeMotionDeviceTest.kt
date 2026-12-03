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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.marios.swipephotocleaner.R
import com.marios.swipephotocleaner.data.DiskUsage
import com.marios.swipephotocleaner.data.FolderPair
import com.marios.swipephotocleaner.data.MediaAccess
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
        // Inflates the actual packaged vector/animator resources on Android.
        instrumentation.runOnMainSync {
            val animated = drawable as AnimatedVectorDrawable
            animated.start(); animated.stop()
        }
        val device = UiDevice.getInstance(instrumentation)
        val directory = "/data/local/tmp/SwipePhotoCleanerM07"
        device.executeShellCommand("mkdir -p $directory")
        fun capture(label: String): android.graphics.Bitmap {
            compose.waitForIdle()
            device.executeShellCommand("screencap -p $directory/$label.png")
            return ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("cat $directory/$label.png")
            ).use { requireNotNull(BitmapFactory.decodeStream(it)) }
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
        val visible = mutableStateOf(true)
        val played = mutableStateOf(false)
        val pairs = mutableStateOf(listOf(FolderPair(42, "Pictures/A/", "Pictures/B/")))
        var starts = 0; var taps = 0
        val categories = StorageCategories()
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                OrganizerTheme(Appearance.DARK) {
                    Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = OrganizerDarkColors.background) {
                        if (visible.value) HomeScreen(pairs.value, emptyList(), emptyList(),
                            onCreate = { taps++ }, onEdit = {}, onSort = {}, onReview = { _, _ -> },
                            onSettings = {}, onReorder = { _, done -> done(true) },
                            animateEntrance = !played.value,
                            onEntranceStarted = { starts++; played.value = true }, storageHeader = {
                                StorageUsageHeader(HomeStorage(DiskUsage(128_000_000_000, 64_000_000_000), false,
                                    StorageUsage(categories, categories)), MediaAccess.FULL, MediaAccess.FULL,
                                    false, false, {}, {}, {})
                            }) else Text("Away")
                    }
                }
            }
            compose.mainClock.advanceTimeBy(80)
            val create = compose.onNodeWithTag("homeNewPair")
            val earlyBounds = create.fetchSemanticsNode().boundsInRoot
            create.assertIsEnabled()
            val early = capture("home-entrance-early")
            // Actual touch during the entrance must not be delayed or dropped.
            create.performTouchInput { click() }
            compose.runOnIdle { assertEquals(1, taps); assertEquals(1, starts) }
            compose.mainClock.advanceTimeBy(500)
            val settled = capture("home-entrance-settled")
            try {
                assertEquals(earlyBounds, create.fetchSemanticsNode().boundsInRoot)
                assertTrue("Actual animated Home must differ from settled pixels", delta(early, settled) > 0.5)
            } finally { early.recycle(); settled.recycle() }
            // A route return and data re-emission must not restart the entry.
            compose.runOnIdle { visible.value = false }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(80)
            compose.onNodeWithTag("homeNewPair").assertIsEnabled()
            compose.runOnIdle { pairs.value = pairs.value.toList(); assertEquals(1, starts) }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { assertEquals(1, starts); assertEquals(1, taps) }
            // With a zero duration scale, the same startup clock settles at the
            // first frames rather than enforcing the 360 ms animation.
            compose.runOnIdle { visible.value = false; played.value = false; scale.scaleFactor = 0f }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { visible.value = true }
            compose.mainClock.advanceTimeBy(64)
            val reduced = capture("home-entrance-reduced")
            compose.mainClock.advanceTimeBy(500)
            val reducedSettled = capture("home-entrance-reduced-settled")
            try { assertTrue("Disabled animation must settle immediately", delta(reduced, reducedSettled) < 0.5) }
            finally { reduced.recycle(); reducedSettled.recycle() }
            compose.runOnIdle { assertEquals(2, starts); assertEquals(1, taps) }
        } finally { compose.mainClock.autoAdvance = true }
    }
}
