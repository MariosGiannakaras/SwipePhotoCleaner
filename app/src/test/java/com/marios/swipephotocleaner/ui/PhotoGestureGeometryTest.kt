package com.marios.swipephotocleaner.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test

class PhotoGestureGeometryTest {
    @Test fun fitAndPortraitLandscapePanBoundsAvoidBlankSpace() {
        assertEquals(Offset.Zero, boundedPhotoPan(Offset(50f, 80f), 1f, 100, 200, 300f, 500f))
        assertEquals(Offset(100f, -250f), boundedPhotoPan(Offset(1000f, -1000f), 2f, 100, 200, 300f, 500f))
        assertEquals(Offset(150f, 0f), boundedPhotoPan(Offset(999f, 999f), 2f, 200, 100, 300f, 500f))
    }

    @Test fun focalScalingKeepsTappedPointUnderFingerAndResetCanClampToFit() {
        val center = Offset(100f, 100f)
        val tap = Offset(150f, 100f)
        assertEquals(Offset(-50f, 0f), focalPan(Offset.Zero, tap, center, 2f, Offset.Zero))
        assertEquals(Offset(0f, 0f), focalPan(Offset(-50f, 0f), tap, center, .5f, Offset.Zero))
    }
}
