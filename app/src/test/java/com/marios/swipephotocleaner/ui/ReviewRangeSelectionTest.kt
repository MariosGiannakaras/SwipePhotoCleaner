package com.marios.swipephotocleaner.ui

import org.junit.Assert.*
import org.junit.Test

class ReviewRangeSelectionTest {
    private val order = listOf("a", "b", "c", "d", "e", "f")
    private val eligible = order.toSet() - "c"

    @Test fun selectionCanReverseAndNeverRechecksInFlightRows() {
        val initial = setOf("f")
        assertEquals(setOf("b", "d", "e", "f"),
            reviewRangeSelection(order, eligible, initial, 1, 4, true))
        assertEquals(setOf("b", "f"),
            reviewRangeSelection(order, eligible, initial, 1, 2, true))
        assertEquals(setOf("a", "b", "f"),
            reviewRangeSelection(order, eligible, initial, 1, 0, true))
    }

    @Test fun draggingFromSelectedItemDeselectsOnlyRangeFromOriginalSelection() {
        val initial = eligible + "c"
        assertEquals(setOf("a", "b", "f"),
            reviewRangeSelection(order, eligible, initial, 4, 3, false))
        assertEquals(setOf("a", "b", "d", "f"),
            reviewRangeSelection(order, eligible, initial, 4, 4, false))
    }
}
