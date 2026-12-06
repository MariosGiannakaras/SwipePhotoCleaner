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
    @Test fun swipeChoiceOpacityTracksDragWithoutChangingClassification() {
        for (width in listOf(320f, 800f, 1080f, 1920f)) {
            for (sign in listOf(-1f, 1f)) {
                assertEquals(0f, swipeChoiceOpacity(0f, width), 0f)
                assertEquals(0f, swipeChoiceOpacity(12f * sign, width), 0f)
                assertEquals(0f, swipeChoiceOpacity(width * .03f * sign, width), 0f)
                val partial = swipeChoiceOpacity(width * .06f * sign, width)
                assertTrue(partial > 0f && partial < 1f)
                assertEquals(1f, swipeChoiceOpacity(width * .18f * sign, width), 0f)
                assertEquals(1f, swipeChoiceOpacity(width * .95f * sign, width), 0f)
                assertEquals(1f, swipeChoiceOpacity(width * .50f * sign, width), 0f)
                assertEquals(1f, swipeChoiceOpacity(width * .88f * sign, width), 0f)
                assertEquals(1f, swipeChoiceOpacity(width * sign, width), 0f)
                for (height in listOf(320f, 1000f, 2400f)) {
                    val radians = SWIPE_CARD_MAX_TILT_DEGREES * Math.PI / 180.0
                    val halfProjection = (width * kotlin.math.cos(radians) +
                        height * kotlin.math.sin(radians)) / 2.0
                    val exit = swipeCardExitDistance(width, height)
                    assertTrue("Rotated card must fully clear viewport: $width x $height",
                        exit - halfProjection > width / 2.0)
                    assertEquals(1f, swipeChoiceOpacity(exit * sign, width), 0f)
                }
                assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(width * .18f * sign, 0f, width, 2400f))
                assertEquals(if (sign < 0f) SwipeRelease.LEFT else SwipeRelease.RIGHT,
                    SwipeGesturePolicy.classify(width * .30f * sign, 0f, width, 2400f))
            }
        }
        assertEquals(0f, swipeChoiceOpacity(Float.NaN, 800f), 0f)
        assertEquals(0f, swipeChoiceOpacity(100f, 0f), 0f)
        assertEquals(0f, swipeChoiceOpacity(100f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, swipeCardExitDistance(0f, 1000f), 0f)
        assertEquals(0f, swipeCardExitDistance(800f, Float.NaN), 0f)
    }

    @Test fun acceptedReleaseFadesAndRefocusesTogetherWithoutChangingGesturePolicy() {
        for (width in listOf(320f, 1080f, 1920f)) {
            for (sign in listOf(-1f, 1f)) {
                assertEquals(0f, swipeNeighborDefocus(0f, width), 0f)
                assertTrue(swipeNeighborDefocus(.10f * width * sign, width) in 0f..SWIPE_NEXT_DEFOCUS_MAX_ALPHA)
                val radius = swipeNeighborDefocus(.30f * width * sign, width)
                assertEquals(SWIPE_NEXT_DEFOCUS_MAX_ALPHA, radius, 0f)
                for (i in 0..100) {
                    val progress = i / 100f
                    assertEquals(1f - progress * (.55f + .45f * progress), swipeDepartureOpacity(progress), .00001f)
                    val travel = swipeReleaseTravel(progress)
                    assertTrue(travel in 0f..1f)
                    if (i > 0) {
                        val previous = (i - 1) / 100f
                        assertTrue(travel > swipeReleaseTravel(previous))
                        assertTrue(swipeDepartureOpacity(progress) < swipeDepartureOpacity(previous))
                    }
                    assertEquals(1f - progress, swipeReleaseDefocusOpacity(progress), .00001f)
                }
                assertEquals(1f, swipeDepartureOpacity(-1f), 0f)
                assertEquals(0f, swipeDepartureOpacity(2f), 0f)
                assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(.18f * width * sign, 0f, width, 2400f))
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
        assertEquals(.6125f, swipeDepartureOpacity(.5f), .00001f)
        assertEquals(.45f, swipeReleaseTravel(.5f), .00001f)
        assertEquals(.5875f, swipeReleaseTravel(.5f, 1.35f), .00001f)
        assertEquals(0f, swipeNeighborDefocus(Float.NaN, 1080f), 0f)
        assertEquals(0f, swipeNeighborDefocus(100f, 0f), 0f)
        assertEquals(1f, swipeDepartureOpacity(Float.NaN), 0f)
        assertEquals(0f, swipeReleaseDefocusOpacity(Float.NaN), 0f)
        assertEquals(1f, swipeReleaseDefocusOpacity(-1f), 0f)
        assertEquals(0f, swipeReleaseDefocusOpacity(2f), 0f)
    }
}
