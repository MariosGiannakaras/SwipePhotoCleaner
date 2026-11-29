package com.marios.swipephotocleaner.data

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.marios.swipephotocleaner.MainActivity
import com.marios.swipephotocleaner.ui.Appearance
import com.marios.swipephotocleaner.ui.AppearancePreferences
import org.junit.Assert.assertTrue

/** Inspect raw pixels in the actual status-bar clock region, not app semantics. */
internal fun assertThemedPhotoStatusBar(scenario: ActivityScenario<MainActivity>, label: String) {
    var topInset = 0
    var darkTheme = false
    scenario.onActivity { activity ->
        darkTheme = when (AppearancePreferences.read(activity)) {
            Appearance.DARK -> true
            Appearance.LIGHT -> false
            Appearance.SYSTEM -> (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        topInset = activity.window.decorView.rootWindowInsets
            ?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0
    }
    assertTrue("$label: status-bar inset not available", topInset > 0)
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val deadline = SystemClock.uptimeMillis() + 6_000
    var detail = ""
    do {
        val raw = requireNotNull(automation.takeScreenshot())
        try {
            val image = if (raw.config == Bitmap.Config.HARDWARE)
                requireNotNull(raw.copy(Bitmap.Config.ARGB_8888, false)) else raw
            try {
                // AOSP clock is in the leading third. Exclude the colorful
                // battery, photo content, nav bar and any bright sheet area.
                val height = topInset.coerceAtMost(image.height)
                val width = image.width / 3
                val pixels = IntArray(width * height)
                image.getPixels(pixels, 0, width, 0, 0, width, height)
                var dark = 0
                var light = 0
                var lightBackdrop = 0
                for (pixel in pixels) {
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    if (r < 70 && g < 70 && b < 70) dark++
                    if (r > 185 && g > 185 && b > 185) light++
                    if (r > 120 && g > 120 && b > 120) lightBackdrop++
                }
                detail = "themeDark=$darkTheme light=$light dark=$dark lightBackdrop=$lightBackdrop pixels=${pixels.size}"
                // Screen pixels, not the configuration flag alone, prove
                // that the clock is distinguishable from the actual backdrop.
                val minimumGlyphs = maxOf(12, pixels.size / 1000)
                if (darkTheme && dark >= pixels.size * 3 / 4 && light >= minimumGlyphs) return
                if (!darkTheme && lightBackdrop >= pixels.size * 3 / 4 && dark >= minimumGlyphs) return
            } finally {
                if (image !== raw) image.recycle()
            }
        } finally {
            raw.recycle()
        }
        SystemClock.sleep(150)
    } while (SystemClock.uptimeMillis() < deadline)
    assertTrue("$label: theme-aware clock/status-bar contrast ($detail)", false)
}
