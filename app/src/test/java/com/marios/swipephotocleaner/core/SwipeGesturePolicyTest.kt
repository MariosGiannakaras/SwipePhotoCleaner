package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class SwipeGesturePolicyTest {
    @Test fun horizontalDirectionMatchesFolderDecision() {
        assertEquals(SwipeRelease.LEFT, SwipeGesturePolicy.classify(-240f, 10f, 800f, 1000f))
        assertEquals(SwipeRelease.RIGHT, SwipeGesturePolicy.classify(240f, 10f, 800f, 1000f))
    }

    @Test fun verticalGesturesOnlyBrowse() {
        assertEquals(SwipeRelease.NEXT, SwipeGesturePolicy.classify(10f, -180f, 800f, 1000f))
        assertEquals(SwipeRelease.PREVIOUS, SwipeGesturePolicy.classify(10f, 180f, 800f, 1000f))
    }

    @Test fun shortAndReversedDragReturnsToOriginalPhoto() {
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(0f, 0f, 800f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(120f, 60f, 800f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(176f, 120f, 800f, 1000f))
    }

    @Test fun dominantAxisWinsForDiagonalMotion() {
        assertEquals(SwipeRelease.PREVIOUS, SwipeGesturePolicy.classify(230f, 300f, 800f, 1000f))
        assertEquals(SwipeRelease.LEFT, SwipeGesturePolicy.classify(-240f, 170f, 800f, 1000f))
    }

    @Test fun compactVerticalGestureOnTallPhoneBrowsesWithoutAssignment() {
        // 220 px is below the old 12% full-screen-height threshold.
        assertEquals(SwipeRelease.NEXT, SwipeGesturePolicy.classify(20f, -220f, 1080f, 2400f))
        assertEquals(SwipeRelease.PREVIOUS, SwipeGesturePolicy.classify(-20f, 220f, 1080f, 2400f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(20f, -100f, 1080f, 2400f))
    }

    @Test fun lockedAxisCannotTurnBrowsingIntoAssignmentOrViceVersa() {
        assertEquals(SwipeAxis.VERTICAL, SwipeGesturePolicy.axis(8f, -50f, 800f, 1600f))
        assertEquals(SwipeAxis.HORIZONTAL, SwipeGesturePolicy.axis(50f, 8f, 800f, 1600f))
        assertNull(SwipeGesturePolicy.axis(300f, 310f, 800f, 1600f))
        assertEquals(SwipeRelease.CANCEL,
            SwipeGesturePolicy.classify(400f, -80f, 800f, 1600f, SwipeAxis.VERTICAL))
        assertEquals(SwipeRelease.CANCEL,
            SwipeGesturePolicy.classify(80f, -400f, 800f, 1600f, SwipeAxis.HORIZONTAL))
        assertEquals(SwipeRelease.LEFT,
            SwipeGesturePolicy.classify(-260f, 20f, 800f, 1600f, SwipeAxis.HORIZONTAL))
    }

    @Test fun nonFiniteAndZeroDimensionsCannotCommit() {
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(Float.NaN, 100f, 800f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(240f, 0f, 0f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(240f, 0f, 800f, Float.POSITIVE_INFINITY))
    }
    @Test fun sharedSwipeProgressTracksPositionWithoutChangingClassification() {
        for (width in listOf(320f, 800f, 1080f, 1920f)) {
            for (height in listOf(320f, 1000f, 2400f)) {
                val radians = SWIPE_CARD_MAX_TILT_DEGREES * Math.PI / 180.0
                val halfProjection = (width * kotlin.math.cos(radians) +
                    height * kotlin.math.sin(radians)) / 2.0
                val exit = swipeCardExitDistance(width, height)
                assertTrue("Rotated card must fully clear viewport: $width x $height",
                    exit - halfProjection > width / 2.0)
                for (sign in listOf(-1f, 1f)) {
                    assertEquals(0f, swipeProgress(0f, width, height), 0f)
                    assertEquals(0f, swipeProgress(width * .03f * sign, width, height), 0f)
                    val partial = swipeProgress(width * .06f * sign, width, height)
                    assertTrue(partial > 0f && partial < 1f)
                    assertEquals(1f, swipeProgress(exit * sign, width, height), 0f)
                    assertEquals(1f, swipeProgress(exit * 2f * sign, width, height), 0f)
                    assertEquals(SwipeRelease.CANCEL,
                        SwipeGesturePolicy.classify(width * .18f * sign, 0f, width, height))
                    assertEquals(if (sign < 0f) SwipeRelease.LEFT else SwipeRelease.RIGHT,
                        SwipeGesturePolicy.classify(width * .30f * sign, 0f, width, height))
                    val start = width * .30f * sign
                    val p = swipeProgress(start, width, height)
                    assertEquals(p, swipeProgress(-start, width, height), 0f)
                    assertEquals(p, swipeProgress(start + (exit * sign - start) *
                        swipeReleaseTravel(0f), width, height), 0f)
                    for (i in 1..100) {
                        val t = i / 100f
                        val prior = (i - 1) / 100f
                        assertTrue(swipeProgress(start * (1f - t), width, height) <=
                            swipeProgress(start * (1f - prior), width, height))
                        assertTrue(swipeProgress(start + (exit * sign - start) * swipeReleaseTravel(t), width, height) >=
                            swipeProgress(start + (exit * sign - start) * swipeReleaseTravel(prior), width, height))
                    }
                }
            }
        }
        assertEquals(0f, swipeProgress(Float.NaN, 800f, 1000f), 0f)
        assertEquals(0f, swipeProgress(100f, 0f, 1000f), 0f)
        assertEquals(0f, swipeProgress(100f, 800f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, swipeCardExitDistance(0f, 1000f), 0f)
        assertEquals(0f, swipeCardExitDistance(800f, Float.NaN), 0f)
    }

    @Test fun sharedProgressUsesDistinctSmoothCurvesForTintOpacityAndBlur() {
        val anchors = listOf(
            floatArrayOf(0f, 0f, 1f, 1f),
            floatArrayOf(.25f, .35f, .95f, .80f),
            floatArrayOf(.50f, .65f, .80f, .50f),
            floatArrayOf(.75f, .90f, .45f, .20f),
            floatArrayOf(1f, 1f, 0f, 0f)
        )
        for ((progress, tint, opacity, blur) in anchors) {
            assertEquals(tint, swipeTintStrength(progress), .06f)
            assertEquals(opacity, swipeCardOpacity(progress), .06f)
            assertEquals(blur, swipeNeighborBlurOpacity(progress), .06f)
        }
        for (i in 1..100) {
            val p = i / 100f
            val previous = (i - 1) / 100f
            assertTrue(swipeTintStrength(p) > swipeTintStrength(previous))
            assertTrue(swipeCardOpacity(p) < swipeCardOpacity(previous))
            assertTrue(swipeNeighborBlurOpacity(p) < swipeNeighborBlurOpacity(previous))
            assertTrue(swipeReleaseTravel(p) > swipeReleaseTravel(previous))
        }
        // Check the held-to-early-release spatial interval at both physical
        // motion-lane geometries. An opaque hold should start dissolving
        // while ample card area remains on-screen, not at the last edge.
        for (width in listOf(540f, 1080f)) {
            val height = width * (1200f / 540f)
            for (sign in listOf(-1f, 1f)) {
                for (dragFraction in listOf(.325f, .34f, .35f)) {
                    val start = width * dragFraction * sign
                    val exit = swipeCardExitDistance(width, height) * sign
                    val held = swipeProgress(start, width, height)
                    val early = swipeProgress(start + (exit - start) *
                        swipeReleaseTravel(.05f), width, height)
                    assertTrue("Held photo should stay clear", swipeCardOpacity(held) >= .9f)
                    assertTrue("Early release overlap should visibly blend",
                        swipeCardOpacity(early) in .85f..0.9f)
                }
            }
        }
        // The extra early fade must remain monotonic and continuous, including
        // the ramp/taper boundaries; endpoints and anchor checks above stand.
        for (i in 1..1000) {
            val change = swipeCardOpacity((i - 1) / 1000f) - swipeCardOpacity(i / 1000f)
            assertTrue("Continuous monotonic opacity at $i", change in 0f..0.003f)
        }
        // An early, smooth label reveal is separate from the decorative tint;
        // it must remain legible at the native held positions even while the
        // parent card itself fades on the same spatial progress.
        assertEquals(0f, swipeChoiceLabelOpacity(0f), 0f)
        assertEquals(.5f, swipeChoiceLabelOpacity(.05f), .00001f)
        assertEquals(1f, swipeChoiceLabelOpacity(.10f), 0f)
        for (i in 1..100) {
            assertTrue(swipeChoiceLabelOpacity(i / 100f) >=
                swipeChoiceLabelOpacity((i - 1) / 100f))
        }
        for (sign in listOf(-1f, 1f)) {
            for (dragFraction in listOf(.225f, .315f)) {
                val heldProgress = swipeProgress(sign * 1080f * dragFraction, 1080f, 1661f)
                assertEquals(1f, swipeChoiceLabelOpacity(heldProgress), 0f)
                // Opaque white label over black has a conservative lower bound.
                assertTrue(255f * swipeCardOpacity(heldProgress) * swipeChoiceLabelOpacity(heldProgress) >= 230f)
            }
        }
        // Pure geometry: portrait, tall, landscape, square, and panorama.
        for ((w, h) in listOf(320 to 560, 560 to 320, 1000 to 1000, 4000 to 100)) {
            val bounds = requireNotNull(swipeImageBounds(1080f, 1800f, w, h))
            assertTrue(bounds.left >= -0.001f && bounds.top >= -0.001f)
            assertEquals(1080f, bounds.width + bounds.left * 2f, .001f)
            assertEquals(1800f, bounds.height + bounds.top * 2f, .001f)
            assertEquals(w.toFloat() / h, bounds.width / bounds.height, .001f)
        }
        assertEquals(null, swipeImageBounds(0f, 1000f, 320, 560))
        assertEquals(null, swipeImageBounds(1000f, 1000f, 0, 560))
        for (sign in listOf(-1f, 1f)) {
            val start = 300f * sign
            val end = 1100f * sign
            assertEquals(.8f, swipeReleaseSlope(start, end, -2000f * sign), 0f)
            assertEquals(1.35f, swipeReleaseSlope(start, end, 9000f * sign), 0f)
            val slope = swipeReleaseSlope(start, end, 3000f * sign)
            assertTrue(slope in .8f..1.35f)
            for (i in 1..100) {
                val progress = i / 100f
                assertTrue(swipeReleaseTravel(progress, slope) > swipeReleaseTravel((i - 1) / 100f, slope))
            }
        }
        assertEquals(.8f, swipeReleaseSlope(100f, 100f, 200f), 0f)
        for (extent in listOf(1, 2, 3, 4, 319, 540, 1080, 2401, Int.MAX_VALUE)) {
            for ((radius, divisor) in listOf(.5f to 1, 2.99f to 1, 3f to 2,
                5.99f to 2, 6f to 4, 7.875f to 4, 16f to 4)) {
                val raster = swipeDefocusRasterExtent(extent, radius)
                assertTrue(raster in 1..extent)
                assertEquals(((extent.toLong() + divisor - 1) / divisor).toInt(), raster)
                assertEquals(radius, swipeDefocusRasterRadius(radius, extent) *
                    extent / raster, .00001f)
            }
        }
        assertEquals(0, swipeDefocusRasterExtent(0, 6f))
        assertEquals(0, swipeDefocusRasterExtent(-1, 6f))
        assertEquals(540, swipeDefocusRasterExtent(540, Float.NaN))
        assertEquals(540, swipeDefocusRasterExtent(540, -1f))
        assertEquals(135, swipeDefocusRasterExtent(540, 7.875f))
        assertEquals(300, swipeDefocusRasterExtent(1200, 7.875f))
        assertEquals(0f, swipeDefocusRasterRadius(6f, 0), 0f)
        assertEquals(0f, swipeDefocusRasterRadius(Float.NaN, 1080), 0f)
        assertEquals(0f, swipeReleaseTravel(-1f), 0f)
        assertEquals(1f, swipeReleaseTravel(2f), 0f)
        assertEquals(0f, swipeReleaseTravel(Float.NaN), 0f)
        assertEquals(.45f, swipeReleaseTravel(.5f), .00001f)
        assertEquals(.5875f, swipeReleaseTravel(.5f, 1.35f), .00001f)
        for (progress in listOf(Float.NaN, Float.NEGATIVE_INFINITY, -1f, 0f)) {
            assertEquals(0f, swipeTintStrength(progress), 0f)
            assertEquals(0f, swipeChoiceLabelOpacity(progress), 0f)
            assertEquals(1f, swipeCardOpacity(progress), 0f)
            assertEquals(1f, swipeNeighborBlurOpacity(progress), 0f)
        }
        for (progress in listOf(1f, 2f)) {
            assertEquals(1f, swipeTintStrength(progress), 0f)
            assertEquals(1f, swipeChoiceLabelOpacity(progress), 0f)
            assertEquals(0f, swipeCardOpacity(progress), 0f)
            assertEquals(0f, swipeNeighborBlurOpacity(progress), 0f)
        }
    }
}
