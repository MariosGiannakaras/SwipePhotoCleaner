package com.marios.swipephotocleaner.ui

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
        assertEquals(240, OrganizerMotion.SPLASH_EXIT_MS)
        assertEquals(5000L, OrganizerMotion.MISSING_SPLASH_SKIP_MS)
        assertTrue(OrganizerMotion.HOME_OFFSET_DP in 1..8)
    }
}
