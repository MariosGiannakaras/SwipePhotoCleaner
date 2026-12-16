package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.PendingDecision
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewAvailabilityTest {
    @Test fun mixedReviewDoesNotTreatRefreshDenialOrJournalAsVerifiedMedia() {
        val trash = PendingDecision("content://media/external_primary/images/media/1", null,
            "trash", "Pictures/Camera/", "external_primary", "fixture.jpg", null, null,
            sourceSize = 100L)
        val move = trash.copy(target = "folder", destinationPath = "Pictures/Sorted/")
        fun status(row: PendingDecision = trash, access: MediaAccess = MediaAccess.FULL,
            ready: Boolean = true, failed: Boolean = false, exact: Boolean = true) =
            reviewAvailability(row, access, ready, failed, exact)
        assertEquals(ReviewAvailability.READY, status())
        assertEquals(ReviewAvailability.READY, status(access = MediaAccess.LIMITED))
        assertEquals(ReviewAvailability.READY, status(row = trash.copy(operationState = "failed")))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(exact = false))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(access = MediaAccess.DENIED))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(move, MediaAccess.LIMITED))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(move.copy(destinationPath = null)))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(trash.copy(target = "unknown")))
        assertEquals(ReviewAvailability.UNAVAILABLE, status(trash.copy(destinationPath = "unexpected")))
        assertEquals(ReviewAvailability.UNCHECKED, status(ready = false, exact = false))
        assertEquals(ReviewAvailability.UNCHECKED, status(failed = true, exact = false))
        assertEquals(ReviewAvailability.LOCKED, status(row = trash.copy(operationState = "in_flight"), access = MediaAccess.DENIED))
        assertEquals(ReviewAvailability.LOCKED, status(row = trash.copy(operationState = "quarantined"), exact = false))
        assertEquals(ReviewAvailability.LOCKED, status(row = trash.copy(operationState = "unexpected"), exact = false))

        assertEquals(ReviewUnavailableReason.ACCESS, assessReview(move, MediaAccess.LIMITED, true, false, true).reason)
        assertEquals(ReviewUnavailableReason.LIMITED, assessReview(trash, MediaAccess.LIMITED, true, false, false).reason)
        assertEquals(ReviewUnavailableReason.CHANGED, assessReview(trash, MediaAccess.FULL, true, false, false, true).reason)
        assertEquals(ReviewUnavailableReason.NOT_OBSERVED, assessReview(trash, MediaAccess.FULL, true, false, false).reason)
        assertEquals(null, assessReview(trash, MediaAccess.FULL, true, true, false).reason)
        assertEquals(ReviewUnavailableReason.INVALID, assessReview(trash, MediaAccess.FULL, true, false, true, knownKind = false).reason)
        val mixed = listOf(ReviewAvailability.READY, ReviewAvailability.UNAVAILABLE,
            ReviewAvailability.UNCHECKED, ReviewAvailability.LOCKED)
        val hidden = reviewCounts(6, mixed, 2)
        assertEquals(ReviewCounts(6, 4, 1, 2, 1, 1, 1), hidden)
        assertEquals(hidden.copy(visible = 3), reviewCounts(6, mixed, 3))

        val chosen = setOf("a", "b")
        val verified = mapOf("a" to ReviewAvailability.READY, "b" to ReviewAvailability.READY)
        assertEquals(true, reviewConfirmationReady(chosen, verified))
        assertEquals(false, reviewConfirmationReady(emptySet(), verified))
        assertEquals(false, reviewConfirmationReady(chosen, verified - "b"))
        for (blocked in ReviewAvailability.entries.filter { it != ReviewAvailability.READY }) {
            assertEquals(false, reviewConfirmationReady(chosen, verified + ("b" to blocked)))
        }
        assertEquals(true, reviewConfirmationReady(chosen, verified + ("other" to ReviewAvailability.LOCKED)))
    }
}
