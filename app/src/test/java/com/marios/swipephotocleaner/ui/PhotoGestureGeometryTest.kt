package com.marios.swipephotocleaner.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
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

    @Test fun comparisonSharesNormalizedFocalOffsetAcrossSizeAndAspectChanges() {
        val viewport = IntSize(400, 400)
        val zoomed = ComparisonTransform().apply(200, 200, viewport,
            Offset(300f, 240f), 2f, Offset.Zero)
        assertEquals(2f, zoomed.zoom, .001f)
        assertEquals(Offset(-100f, -40f), zoomed.pan(200, 200, viewport))
        assertEquals(Offset(-100f, -40f), zoomed.pan(1000, 1000, viewport))
        // Landscape can clamp its letterboxed axis; switching back retains A's position.
        val landscapePan = zoomed.pan(400, 200, viewport)
        assertEquals(-100f, landscapePan.x, .001f)
        assertEquals(0f.toBits(), landscapePan.y.toBits()) // immovable axis is canonical zero
        assertEquals(Offset(-100f, -40f), zoomed.pan(200, 200, viewport))
        val moved = zoomed.apply(200, 200, viewport, Offset(200f, 200f), 1f, Offset(20f, 30f))
        val movedPan = moved.pan(1000, 1000, viewport)
        assertEquals(-80f, movedPan.x, .001f)
        assertEquals(-10f, movedPan.y, .001f)
        assertEquals(ComparisonTransform(), moved.apply(200, 200, viewport,
            Offset(200f, 200f), .5f, Offset.Zero))
    }
}
