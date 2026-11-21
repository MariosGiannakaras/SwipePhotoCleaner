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

    @Test fun nonFiniteAndZeroDimensionsCannotCommit() {
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(Float.NaN, 100f, 800f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(240f, 0f, 0f, 1000f))
        assertEquals(SwipeRelease.CANCEL, SwipeGesturePolicy.classify(240f, 0f, 800f, Float.POSITIVE_INFINITY))
    }
}
