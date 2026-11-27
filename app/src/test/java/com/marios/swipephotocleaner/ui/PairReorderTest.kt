package com.marios.swipephotocleaner.ui

import org.junit.Assert.*
import org.junit.Test

class PairReorderTest {
    @Test fun stableIdsCanMoveBothDirectionsWithoutChangingMembership() {
        val original = listOf(1L, 2L, 3L, 4L)
        assertEquals(listOf(2L, 3L, 1L, 4L), movedPair(original, 1L, 2))
        assertEquals(listOf(4L, 1L, 2L, 3L), movedPair(original, 4L, 0))
        assertEquals(original, movedPair(original, 8L, 1))
        assertEquals(original, movedPair(original, 1L, -1))
        assertEquals(original, movedPair(original, 3L, 2))
    }
}
