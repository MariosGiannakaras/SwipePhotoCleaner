package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.core.SWIPE_RELEASE_MS
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrganizerMotionTest {
    @Test fun homeEntranceIsBoundedOrderedAndSettlesWithoutGeometryOrDataChanges() {
        val prior = FloatArray(4) { 0f }
        for (frame in 0..100) {
            val progress = frame / 100f
            val alphas = (0..3).map { homeEntranceAlpha(progress, it) }
            for (group in 0..3) {
                assertTrue(alphas[group] in 0.20f..1f)
                assertTrue(alphas[group] >= prior[group])
                prior[group] = alphas[group]
                if (group > 0) assertTrue(alphas[group - 1] >= alphas[group])
            }
        }
        assertTrue(homeEntranceAlpha(.25f, 0) > homeEntranceAlpha(.25f, 3))
        for (group in -1..4) {
            assertEquals(.20f, homeEntranceAlpha(-.1f, group), .001f)
            assertEquals(1f, homeEntranceAlpha(1.1f, group), .001f)
        }
        assertEquals(510, OrganizerMotion.HOME_ENTRANCE_MS)
        assertEquals(0f, homeEntranceFraction(60f / 510f, 1), .001f)
        assertEquals(0f, homeEntranceFraction(200f / 510f, 3), .001f)
        assertEquals(1f, homeEntranceFraction(300f / 510f, 0), .001f)
        assertTrue(homeEntranceFraction(210f / 510f, 0) > .9f)
        // First launcher draw must be staged, while warm/embedded,
        // restored/reduced motion and pre-native-splash behavior stay distinct.
        assertEquals(LaunchPresentation.WAITING_FOR_CALLBACK, initialLaunchPresentation(true, true, true))
        assertEquals(LaunchPresentation.SKIP, initialLaunchPresentation(true, true, false))
        for (native in listOf(false, true)) for (first in listOf(false, true)) {
            assertEquals(LaunchPresentation.SKIP, initialLaunchPresentation(false, native, first))
        }
        assertEquals(LaunchPresentation.READY, initialLaunchPresentation(true, false, true))
        assertEquals(LaunchPresentation.READY, initialLaunchPresentation(true, false, false))
        // Navy platform splash owns system-bar contrast until actual removal
        // or a bounded SKIP; saved/system light theme cannot override it early.
        for (phase in LaunchPresentation.entries) {
            val covered = phase == LaunchPresentation.WAITING_FOR_CALLBACK ||
                phase == LaunchPresentation.EXITING
            assertEquals(covered, phase.nativeSplashOwnsSystemBars)
            assertEquals(!covered, launchSystemBarsUseDarkIcons(false, phase))
            assertEquals(false, launchSystemBarsUseDarkIcons(true, phase))
        }
        // Check the actual settled theme backdrops, not the removed timer
        // or a nominal two-polarity neutral color. SystemUI's dynamic gesture
        // tint transition is measured separately from these solid pairs.
        val light = OrganizerLightColors.background.luminance()
        val dark = OrganizerDarkColors.background.luminance()
        assertTrue("Nominal settled light backdrop contrast", (light + .05f) / .05f >= 4.5f)
        assertTrue("Nominal settled dark backdrop contrast", 1.05f / (dark + .05f) >= 4.5f)
        assertEquals(1700L, OrganizerMotion.SPLASH_ICON_MS)
        assertEquals(300, OrganizerMotion.SPLASH_EXIT_MS)
        assertEquals(2000L, OrganizerMotion.SPLASH_ICON_MS + OrganizerMotion.SPLASH_EXIT_MS)
        assertEquals(1700L, remainingSplashMotionMs(1000L, 1700L, 1000L, 1f))
        assertEquals(1050L, remainingSplashMotionMs(1000L, 1700L, 1650L, 1f))
        assertEquals(0L, remainingSplashMotionMs(1000L, 1700L, 2700L, 1f))
        assertEquals(0L, remainingSplashMotionMs(1000L, 1700L, 5000L, 1f))
        assertEquals(650L, remainingSplashMotionMs(1000L, 1700L, 1200L, .5f))
        assertEquals(1700L, remainingSplashMotionMs(1000L, 1700L, 1000L, 10f))
        assertEquals(900L, remainingSplashMotionMs(1000L, 900L, 1000L, 1f))
        assertEquals(1700L, remainingSplashMotionMs(1000L, Long.MAX_VALUE, 1000L, 1f))
        for (duration in listOf(null, 0L, -10L)) {
            assertEquals(0L, remainingSplashMotionMs(1000L, duration, 1000L, 1f))
        }
        for (start in listOf(null, 0L, -1L, 2000L)) {
            assertEquals(0L, remainingSplashMotionMs(start, 1700L, 1000L, 1f))
        }
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(0L, remainingSplashMotionMs(1000L, 1700L, 1000L, scale))
        }
        assertEquals(5000L, OrganizerMotion.MISSING_SPLASH_SKIP_MS)
        assertTrue(OrganizerMotion.HOME_OFFSET_DP in 1..8)
        // The two visible clocks retain nominal frame duration and system
        // motion scaling, yet a stalled UI frame cannot consume the transition.
        for (duration in listOf(SWIPE_RELEASE_MS, OrganizerMotion.HOME_ENTRANCE_MS)) {
            assertEquals(16f / duration, visibleProgressStep(0f, 16_000_000L, duration, 1f), .00001f)
            assertEquals(8f / duration, visibleProgressStep(0f, 16_000_000L, duration, 2f), .00001f)
            assertEquals(32f / duration, visibleProgressStep(0f, 16_000_000L, duration, .5f), .00001f)
            assertEquals(1f, visibleProgressStep(0f, 0L, duration, 0f), 0f)
            assertEquals(.25f, visibleProgressStep(.25f, -1L, duration, 1f), 0f)
            val stalled = visibleProgressStep(0f, 1_200_000_000L, duration, 1f)
            assertEquals(48f / duration, stalled, .00001f)
            var progress = stalled
            repeat(20) { progress = visibleProgressStep(progress, 250_000_000L, duration, 1f) }
            assertEquals(1f, progress, 0f)
        }
    }
}
