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
}
