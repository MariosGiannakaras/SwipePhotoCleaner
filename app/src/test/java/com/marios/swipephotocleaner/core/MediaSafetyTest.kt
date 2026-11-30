package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class MediaSafetyTest {
    private val queued = QueuedMediaSource(
        "external_primary", "DCIM/Camera/", "synthetic.jpg", 1730000000000L, size = 2048L
    )
    private val current = ObservedMediaSource(
        "external_primary", "DCIM/Camera/", "synthetic.jpg", 1730000000000L, false, size = 2048L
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

    @Test fun incompleteMetadataNeverAuthorizesMoveEvenForSameIncarnation() {
        for (invalid in listOf(null, 0L, -1L)) {
            for (knownGeneration in listOf(null, 7L)) {
                val expected = queued.copy(generation = knownGeneration)
                val observed = current.copy(generation = knownGeneration)
                for (pair in listOf(expected.copy(modifiedMs = invalid) to observed,
                    expected to observed.copy(modifiedMs = invalid),
                    expected.copy(size = invalid) to observed,
                    expected to observed.copy(size = invalid))) {
                    assertEquals("Photo metadata is incomplete.", MediaSafety.rejectMove(pair.first, pair.second, destination))
                    assertEquals("Photo metadata is incomplete.", MediaSafety.rejectTrash(pair.first, pair.second))
                }
            }
        }
    }

    @Test fun modifiedSizeWithUnchangedTimestampRequiresNewDecision() {
        val original = queued.copy(size = 2048L)
        val currentSize = current.copy(size = 4096L)
        assertTrue(MediaSafety.rejectMove(original, currentSize, destination)
            .orEmpty().contains("size changed"))
        assertNull(MediaSafety.rejectMove(original, current.copy(size = 2048L), destination))
        assertNotNull(MediaSafety.rejectMove(queued.copy(size = null), currentSize, destination))
    }

    @Test fun trashRequiresCompleteUnchangedSourceEvidence() {
        val original = queued.copy(size = 2048L)
        val actual = current.copy(size = 2048L)
        assertNull(MediaSafety.rejectTrash(original, actual))
        listOf(
            actual.copy(trashed = true), actual.copy(volume = "other"),
            actual.copy(path = "Pictures/Other/"), actual.copy(name = "renamed.jpg"),
            actual.copy(modifiedMs = 1730000001000L), actual.copy(size = 4096L),
            actual.copy(size = null), actual.copy(modifiedMs = null)
        ).forEach { assertNotNull(MediaSafety.rejectTrash(original, it)) }
        assertNotNull(MediaSafety.rejectTrash(original.copy(size = null), actual))
        assertNotNull(MediaSafety.rejectTrash(original.copy(modifiedMs = null), actual))
    }

    @Test fun incompleteNonpositiveMetadataMustNeverAuthorizeTrash() {
        val validQueued = queued.copy(size = 2048L)
        val validObserved = current.copy(size = 2048L)
        for (invalid in listOf(0L, -1L)) {
            assertNotNull(MediaSafety.rejectTrash(validQueued.copy(size = invalid),
                validObserved.copy(size = invalid)))
            assertNotNull(MediaSafety.rejectTrash(validQueued.copy(modifiedMs = invalid),
                validObserved.copy(modifiedMs = invalid)))
        }
    }

    @Test fun pendingMediaCannotBeMovedOrTrashed() {
        val validQueued = queued.copy(size = 2048L)
        val unpublished = current.copy(size = 2048L, pending = true)
        assertNotNull(MediaSafety.rejectMove(validQueued, unpublished, destination))
        assertNotNull(MediaSafety.rejectTrash(validQueued, unpublished))
    }

    @Test fun sameSizeAndTimestampCannotHideChangedOrMissingKnownGeneration() {
        val original = queued.copy(size = 2048L, generation = 7L)
        val actual = current.copy(size = 2048L, generation = 7L)
        assertNull(MediaSafety.rejectMove(original, actual, destination))
        assertNull(MediaSafety.rejectTrash(original, actual))
        for (changed in listOf(actual.copy(generation = 8L), actual.copy(generation = null))) {
            assertNotNull(MediaSafety.rejectMove(original, changed, destination))
            assertNotNull(MediaSafety.rejectTrash(original, changed))
        }
        // Pre-v11 rows have no generation; preserve their existing safeguards.
        assertNull(MediaSafety.rejectMove(original.copy(generation = null), actual, destination))
        assertNull(MediaSafety.rejectTrash(original.copy(generation = null), actual))
    }

    @Test fun trashedOrAlreadyLocatedInDestinationIsRejected() {
        assertNotNull(MediaSafety.rejectMove(queued,
            current.copy(trashed = true), destination))
        assertNotNull(MediaSafety.rejectMove(queued.copy(path = destination),
            current.copy(path = destination), destination))
    }
}
