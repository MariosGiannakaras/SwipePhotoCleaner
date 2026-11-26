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
}
