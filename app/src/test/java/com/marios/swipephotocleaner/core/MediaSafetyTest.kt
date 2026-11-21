package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class MediaSafetyTest {
    private val queued = QueuedMediaSource(
        "external_primary", "DCIM/Camera/", "synthetic.jpg", 1730000000000L
    )
    private val current = ObservedMediaSource(
        "external_primary", "DCIM/Camera/", "synthetic.jpg", 1730000000000L, false
    )
    private val destination = "Pictures/Sorted/"

    @Test fun unchangedSourceIsEligibleForFurtherIntegrityChecks() {
        assertNull(MediaSafety.rejectMove(queued, current, destination))
    }

    @Test fun externalMoveAndRenameCannotUseOldQueueDecision() {
        assertNotNull(MediaSafety.rejectMove(queued,
            current.copy(path = "Pictures/Other/"), destination))
        assertNotNull(MediaSafety.rejectMove(queued,
            current.copy(name = "renamed.jpg"), destination))
        assertNotNull(MediaSafety.rejectMove(queued, current.copy(
            volume = "external_sd"), destination))
    }

    @Test fun modificationAfterQueueMustBeReapproved() {
        assertNotNull(MediaSafety.rejectMove(queued,
            current.copy(modifiedMs = 1730000001000L), destination))
    }

    @Test fun unchangedMetadataWithMissingTimestampIsNotTreatedAsProofOfMutation() {
        assertNull(MediaSafety.rejectMove(queued.copy(modifiedMs = null), current, destination))
        assertNull(MediaSafety.rejectMove(queued, current.copy(modifiedMs = null), destination))
    }

    @Test fun modifiedSizeWithUnchangedTimestampRequiresNewDecision() {
        val original = queued.copy(size = 2048L)
        val currentSize = current.copy(size = 4096L)
        assertTrue(MediaSafety.rejectMove(original, currentSize, destination)
            .orEmpty().contains("size changed"))
        assertNull(MediaSafety.rejectMove(original, current.copy(size = 2048L), destination))
        assertNull(MediaSafety.rejectMove(queued, currentSize, destination))
    }

    @Test fun trashedOrAlreadyLocatedInDestinationIsRejected() {
        assertNotNull(MediaSafety.rejectMove(queued,
            current.copy(trashed = true), destination))
        assertNotNull(MediaSafety.rejectMove(queued.copy(path = destination),
            current.copy(path = destination), destination))
    }
}
