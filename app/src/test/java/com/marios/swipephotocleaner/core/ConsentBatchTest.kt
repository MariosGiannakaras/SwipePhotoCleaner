package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class ConsentBatchTest {
    private val one = ConsentRow("photo:1", "folder", "Pictures/Keep/", "pending")
    private val two = ConsentRow("photo:2", "folder", "Pictures/Keep/", "failed")
    private val uris = setOf(one.photoUri, two.photoUri)

    @Test fun compactConsentRoundTripsEveryDigestBitAndRejectsMismatchedCounts() {
        val random = kotlin.random.Random(166)
        val alphabet = "0123456789abcdef"
        for (size in listOf(1, 2, 100, ConsentBatch.MAX_CONSENT_ITEMS)) {
            val fingerprints = List(size) { buildString(64) {
                repeat(64) { append(alphabet[random.nextInt(alphabet.length)]) }
            } }
            val packed = ConsentBatch.packFingerprints(fingerprints)
            assertEquals(size * 32, packed.size)
            assertEquals(fingerprints, ConsentBatch.unpackFingerprints(packed, size))
            assertNull(ConsentBatch.unpackFingerprints(packed.copyOf(packed.size - 1), size))
            assertNull(ConsentBatch.unpackFingerprints(packed.copyOf(packed.size + 1), size))
            assertNull(ConsentBatch.unpackFingerprints(packed, size + 1))
            val uris = List(size) { "content://media/external_primary/images/media/" + it }
            val approved = uris.zip(fingerprints).toMap()
            val restored = uris.zip(requireNotNull(ConsentBatch.unpackFingerprints(packed, size))).toMap()
            assertTrue(ConsentBatch.sameSnapshots(approved, restored))
            // A whole byte flip can never authorize a different durable row.
            val modified = packed.copyOf()
            modified[modified.lastIndex] = (modified.last().toInt() xor 1).toByte()
            assertFalse(ConsentBatch.sameSnapshots(approved,
                uris.zip(requireNotNull(ConsentBatch.unpackFingerprints(modified, size))).toMap()))
        }
        assertNull(ConsentBatch.unpackFingerprints(byteArrayOf(), 0))
        assertNull(ConsentBatch.unpackFingerprints(byteArrayOf(), Int.MAX_VALUE))
        for (invalid in listOf(emptyList(), listOf("x".repeat(64)), listOf("0".repeat(63)),
            List(ConsentBatch.MAX_CONSENT_ITEMS + 1) { "0".repeat(64) })) {
            assertTrue(runCatching { ConsentBatch.packFingerprints(invalid) }.isFailure)
        }
    }

    @Test fun identicalConsentCanProceedDespiteRowOrder() {
        assertTrue(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/", listOf(two, one)))
    }

    @Test fun missingReplacedOrDuplicatedRowsRejectApprovedBatch() {
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/", listOf(one)))
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/", listOf(one, one)))
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/",
            listOf(one, two.copy(photoUri = "photo:3"))))
    }

    @Test fun changedDestinationOrOperationRejectsApproval() {
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/",
            listOf(one, two.copy(destinationPath = "Pictures/Other/"))))
        assertFalse(ConsentBatch.isUnchanged(uris, false, null, listOf(one, two)))
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/",
            listOf(one, two.copy(operationState = "in_flight"))))
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/",
            listOf(one, two.copy(operationState = "unknown"))))
    }

    @Test fun trashConsentMustStayTrashForEveryPhoto() {
        val trash = listOf(one.copy(target = "trash", destinationPath = null),
            two.copy(target = "trash", destinationPath = null))
        assertTrue(ConsentBatch.isUnchanged(uris, true, null, trash))
        assertFalse(ConsentBatch.isUnchanged(uris, true, null, listOf(one, trash.last())))
        assertFalse(ConsentBatch.isUnchanged(uris, false, "Pictures/Keep/", trash))
        assertFalse(ConsentBatch.isUnchanged(uris, true, "Pictures/Keep/", trash))
    }

    @Test fun consentBatchLimitsEnforceOneTwoThousandAndRejectTwoThousandOne() {
        assertFalse(ConsentBatch.isWithinLimit(0))
        assertTrue(ConsentBatch.isWithinLimit(1))
        assertTrue(ConsentBatch.isWithinLimit(2000))
        assertFalse(ConsentBatch.isWithinLimit(2001))
        assertFalse(ConsentBatch.isWithinLimit(-1))
        val valid = (1..2000).map { n ->
            ConsentRow("photo:$n", "folder", "Pictures/Keep/", "pending")
        }
        val approved = valid.map { it.photoUri }.toSet()
        assertTrue(ConsentBatch.isUnchanged(approved, false, "Pictures/Keep/", valid))
        val overflow = valid + ConsentRow("photo:2001", "folder", "Pictures/Keep/", "pending")
        assertFalse(ConsentBatch.isUnchanged(
            overflow.map { it.photoUri }.toSet(), false, "Pictures/Keep/", overflow
        ))
        assertFalse(ConsentBatch.isUnchanged(
            setOf(valid[0].photoUri), false, "Pictures/Keep/", valid
        ))
    }

    @Test fun emptyApprovalNeverExecutes() {
        assertFalse(ConsentBatch.isUnchanged(emptySet(), true, null, emptyList()))
    }
    @Test fun consentCannotAuthorizeReplacedDecisionWithSameUriAndDestination() {
        val approved = mapOf("content://media/one" to "a".repeat(64))
        assertTrue(ConsentBatch.sameSnapshots(approved, approved.toMap()))
        assertFalse(ConsentBatch.sameSnapshots(approved, mapOf("content://media/one" to "b".repeat(64))))
        assertFalse(ConsentBatch.sameSnapshots(approved, emptyMap()))
        assertFalse(ConsentBatch.sameSnapshots(emptyMap(), emptyMap()))
        for (invalid in listOf("g".repeat(64), "A".repeat(64), "0".repeat(63), " ".repeat(64))) {
            val malformed = mapOf("content://media/one" to invalid)
            assertFalse(ConsentBatch.sameSnapshots(malformed, malformed))
        }
    }
}
