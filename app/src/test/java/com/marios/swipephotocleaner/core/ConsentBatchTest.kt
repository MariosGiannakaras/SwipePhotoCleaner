package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class ConsentBatchTest {
    private val one = ConsentRow("photo:1", "folder", "Pictures/Keep/", "pending")
    private val two = ConsentRow("photo:2", "folder", "Pictures/Keep/", "failed")
    private val uris = setOf(one.photoUri, two.photoUri)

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
    }
}
