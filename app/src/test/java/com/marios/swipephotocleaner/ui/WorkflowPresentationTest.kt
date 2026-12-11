package com.marios.swipephotocleaner.ui

import org.junit.Assert.*
import org.junit.Test

class WorkflowPresentationTest {
    @Test fun quickUndoNeverCrossesWorkflowAndDoesNotSkipGlobalHistory() {
        assertTrue(undoBelongsToMode("pair:7:scope:abc:similar:123", "pair:7"))
        assertFalse(undoBelongsToMode("pair:70:scope:abc", "pair:7"))
        assertFalse(undoBelongsToMode("keep-trash", "pair:7"))
        assertFalse(undoBelongsToMode(null, "keep-trash"))
        assertEquals("Keep / Trash", undoWorkflowLabel("keep-trash:scope:abc", "pair:7", "Pair"))
        assertEquals("Another folder pair", undoWorkflowLabel("pair:8", "pair:7", "Pair"))
        assertEquals("Pair", undoWorkflowLabel("pair:7:scope:abc", "pair:7", "Pair"))
        assertEquals("Compare or pending review", undoWorkflowLabel(null, "pair:7", "Pair"))
    }

    @Test fun reviewActionReflectsSelectionBeforeVisibleQueueAndNeverAuthorizesMixedSelection() {
        fun action(selected: List<String>, visible: List<String>, one: Boolean = false) =
            reviewExecutionPresentation(false, true, selected, visible, one)
        assertEquals(ReviewExecutionPresentation(true, "Move to trash (0)"),
            action(emptyList(), listOf("trash")))
        assertEquals(ReviewExecutionPresentation(false, "Move (0)"),
            action(emptyList(), listOf("folder")))
        assertEquals(ReviewExecutionPresentation(false, "Select items"),
            action(emptyList(), listOf("folder", "trash")))
        assertEquals(ReviewExecutionPresentation(true, "Move to trash (1)"),
            action(listOf("trash"), listOf("folder", "trash"), true))
        assertEquals("Select one destination", action(listOf("folder", "folder"), listOf("folder")).label)
        assertEquals("Select one destination", action(listOf("folder", "trash"), listOf("folder", "trash")).label)
        assertEquals(ReviewExecutionPresentation(true, "Move to trash (0)"),
            reviewExecutionPresentation(true, false, emptyList(), emptyList(), false))
    }
    @Test fun batchProgressUsesActualCheckedAndVerifiedCountsIndependently() {
        val running = reviewBatchProgress(1488, 1346, 1346)
        assertEquals(142, running.remaining)
        assertEquals(90, running.percent)
        assertEquals(1346f / 1488f, running.fraction, .000001f)
        val partial = reviewBatchProgress(1488, 1488, 1484)
        assertEquals(0, partial.remaining)
        assertEquals(100, partial.percent)
        assertEquals(4, partial.checked - partial.verified)
        assertEquals(ReviewBatchProgressModel(7, 7, 7), reviewBatchProgress(7, 19, 20))
        assertEquals(ReviewBatchProgressModel(7, 0, 0), reviewBatchProgress(7, -1, 5))
        assertNull(reviewBatchProgress(0, 4, 4).percent)
        assertEquals(100, reviewBatchProgress(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE).percent)
        val folder = "Pictures/Chosen/"
        val other = "Pictures/Other/"
        fun matches(trash: Boolean, destination: String?, reviewTrash: Boolean = false,
            path: String? = null, target: String = "all", filterDestination: String? = null) =
            reviewReceiptMatchesQueue(trash, destination, reviewTrash, path, target, filterDestination)
        assertTrue(matches(true, null, reviewTrash = true))
        assertFalse(matches(false, folder, reviewTrash = true))
        assertTrue(matches(false, folder, path = folder))
        assertFalse(matches(false, folder, path = other))
        assertFalse(matches(false, null, path = folder))
        assertFalse(matches(true, null, path = folder))
        assertTrue(matches(true, null))
        assertTrue(matches(false, folder))
        assertTrue(matches(false, folder, target = "folder"))
        assertFalse(matches(true, null, target = "folder"))
        assertTrue(matches(true, null, target = "trash"))
        assertFalse(matches(false, folder, target = "trash"))
        assertTrue(matches(false, folder, filterDestination = folder))
        assertFalse(matches(false, folder, filterDestination = other))
        assertFalse(matches(true, null, filterDestination = folder))
    }
}
