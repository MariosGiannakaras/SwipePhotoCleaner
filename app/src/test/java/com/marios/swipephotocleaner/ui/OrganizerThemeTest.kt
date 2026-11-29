package com.marios.swipephotocleaner.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrganizerThemeTest {
    @Test fun unknownOrMissingPreferenceFollowsSystem() {
        assertEquals(Appearance.SYSTEM, Appearance.fromPreference(null))
        assertEquals(Appearance.SYSTEM, Appearance.fromPreference("invalid"))
        Appearance.entries.forEach { assertEquals(it, Appearance.fromPreference(it.name)) }
    }

    @Test fun keyTextAndActionPairsMeetNormalTextContrast() {
        fun contrast(a: Color, b: Color): Float {
            val first = a.luminance()
            val second = b.luminance()
            return (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
        }
        for (scheme in listOf(OrganizerLightColors, OrganizerDarkColors)) {
            val pairs = listOf(
                scheme.onBackground to scheme.background,
                scheme.onSurface to scheme.surface,
                scheme.onSurfaceVariant to scheme.surface,
                scheme.onSurfaceVariant to scheme.surfaceContainerHigh,
                scheme.onPrimary to scheme.primary,
                scheme.primary to scheme.background,
                scheme.onPrimaryContainer to scheme.primaryContainer,
                scheme.onSecondaryContainer to scheme.secondaryContainer,
                scheme.onError to scheme.error,
                scheme.onErrorContainer to scheme.errorContainer
            )
            pairs.forEach { (foreground, background) ->
                assertTrue("Contrast ${contrast(foreground, background)} for $foreground / $background",
                    contrast(foreground, background) >= 4.5f)
            }
        }
    }
}
