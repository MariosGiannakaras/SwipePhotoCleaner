package com.marios.swipephotocleaner.ui

import org.junit.Assert.*
import org.junit.Test

class PairReorderTest {
    @Test fun derivesLayoutOffsetWithStorageHeaderAndAnyPrecedingItems() {
        val ids = listOf(101L, 102L, 103L)
        assertEquals(0, pairLayoutOffset(1, ids, 102L))
        assertEquals(1, pairLayoutOffset(2, ids, 102L))
        assertEquals(2, pairLayoutOffset(3, ids, 102L))
        assertEquals(2, pairLayoutOffset(4, ids, 103L))
        assertNull(pairLayoutOffset(3, ids, 999L))
        assertNull(pairLayoutOffset(0, ids, 103L))
    }

    @Test fun stableIdsCanMoveBothDirectionsWithoutChangingMembership() {
        val original = listOf(1L, 2L, 3L, 4L)
        assertEquals(listOf(2L, 3L, 1L, 4L), movedPair(original, 1L, 2))
        assertEquals(listOf(4L, 1L, 2L, 3L), movedPair(original, 4L, 0))
        assertEquals(original, movedPair(original, 8L, 1))
        assertEquals(original, movedPair(original, 1L, -1))
        assertEquals(original, movedPair(original, 3L, 2))
    }

    @Test fun mixedHeightSlotsReorderInBothDirectionsWithoutOscillation() {
        val order = listOf(1L, 2L, 3L)
        val initial = listOf(PairSlot(1, 4, 110f), PairSlot(2, 5, 255f), PairSlot(3, 6, 440f))
        assertEquals(order, retargetPairs(order, 1, 4, 254f, initial).order)
        val moved = retargetPairs(order, 1, 4, 260f, initial)
        assertTrue(moved.currentLayout)
        assertEquals(listOf(2L, 1L, 3L), moved.order)
        val remeasured = listOf(PairSlot(2, 4, 65f), PairSlot(1, 5, 210f), PairSlot(3, 6, 440f))
        assertEquals(moved.order, retargetPairs(moved.order, 1, 4, 260f, remeasured).order)
        assertEquals(order, retargetPairs(moved.order, 1, 4, 64f, remeasured).order)
    }

    @Test fun staleLayoutCannotReverseAJustIssuedDrop() {
        val order = listOf(2L, 1L, 3L)
        val stale = listOf(PairSlot(1, 4, 100f), PairSlot(2, 5, 220f), PairSlot(3, 6, 340f))
        val result = retargetPairs(order, 1, 4, 350f, stale)
        assertFalse(result.currentLayout)
        assertEquals(order, result.order)
        val current = listOf(PairSlot(2, 4, 100f), PairSlot(1, 5, 220f), PairSlot(3, 6, 340f))
        assertEquals(listOf(2L, 3L, 1L), retargetPairs(order, 1, 4, 350f, current).order)
    }

    @Test fun edgeScrollingCanRetargetRecycledActiveCardByStableId() {
        val order = (1L..7L).toList()
        val middle = listOf(PairSlot(4, 7, 90f), PairSlot(5, 8, 220f), PairSlot(6, 9, 370f))
        assertEquals(listOf(2L, 3L, 4L, 5L, 1L, 6L, 7L),
            retargetPairs(order, 1, 4, 320f, middle).order)
        assertEquals(listOf(1L, 2L, 3L, 7L, 4L, 5L, 6L),
            retargetPairs(order, 7, 4, 80f, middle).order)
    }

    @Test fun offscreenSlotMovesTowardViewportEvenBeforeFirstCenterCrossing() {
        val order = listOf(1L, 2L, 3L, 4L)
        val slots = listOf(PairSlot(3, 6, 80f), PairSlot(4, 7, 220f))
        assertEquals(listOf(2L, 3L, 1L, 4L), retargetPairs(order, 1, 4, 50f, slots).order)
        assertEquals(order, retargetPairs(order, 9, 4, 50f, slots).order)
    }

    @Test fun pointerAnchorAndEdgeBandsUseViewportNotCardCenter() {
        // Negative viewportStartOffset represents actual leading content padding.
        assertEquals(195f, pairCenterFromPointer(40f, 171f, -16), 0f)
        assertEquals(375f, pairCenterFromPointer(220f, 171f, -16), 0f)
        assertEquals(-18f, pairEdgeScroll(0f, 800f, 64f, 18f), 0f)
        assertEquals(0f, pairEdgeScroll(400f, 800f, 64f, 18f), 0f)
        assertEquals(18f, pairEdgeScroll(900f, 800f, 64f, 18f), 0f)
        assertEquals(9f, pairEdgeScroll(768f, 800f, 64f, 18f), 0f)
        assertEquals(0f, pairEdgeScroll(Float.NaN, 800f, 64f, 18f), 0f)
    }
}
