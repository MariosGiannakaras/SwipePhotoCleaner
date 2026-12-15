package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class TrashNotificationPresentationTest {
    @Test fun progressIsBasedOnDurableCheckedAndVerifiedCounts() {
        val start = trashNotificationPresentation(20, 0, 0, "running")
        assertEquals(0, start.percent)
        assertEquals("0% checked · 0/20 trashed", start.text)
        val partial = trashNotificationPresentation(20, 9, 7, "running")
        assertEquals(45, partial.percent)
        assertEquals(9, partial.checked)
        assertEquals(7, partial.trashed)
        assertEquals("45% checked · 7/20 trashed", partial.text)
        assertEquals(100, trashNotificationPresentation(20, 20, 18, "running").percent)
        assertEquals(0, trashNotificationPresentation(0, 3, 5, "running").percent)
        assertEquals(3, trashNotificationPresentation(20, 3, 7, "running").trashed)
    }

    @Test fun terminalResultsSeparateFailedVerificationFromUncheckedItems() {
        val complete = trashNotificationPresentation(20, 20, 20, "completed")
        assertEquals("Photo trash completed", complete.title)
        assertEquals("20/20 trashed · 0 failed checks", complete.text)
        val partial = trashNotificationPresentation(20, 20, 18, "completed")
        assertEquals("Photo trash needs review", partial.title)
        assertEquals("18/20 trashed · 2 failed checks", partial.text)
        val interrupted = trashNotificationPresentation(20, 8, 7, "interrupted")
        assertEquals("Photo trash interrupted", interrupted.title)
        assertEquals("7/20 trashed · 1 failed checks · 12 unchecked", interrupted.text)

        // Cooperative moves have a distinct, truthful terminal presentation.
        assertEquals("1 of 4 verified · 1 checked, not verified · 2 not started",
            stoppedMoveSummary(4, 2, 1))
        assertEquals("0 of 4 verified · 0 checked, not verified · 4 not started",
            stoppedMoveSummary(4, 0, 0))
        assertEquals("4 of 4 verified · 0 checked, not verified · 0 not started",
            stoppedMoveSummary(4, 4, 4))
        assertEquals("2 of 4 verified · 0 checked, not verified · 2 not started",
            stoppedMoveSummary(4, 2, 9))
        assertEquals("0 of 0 verified · 0 checked, not verified · 0 not started",
            stoppedMoveSummary(-1, -3, 5))
    }
}
