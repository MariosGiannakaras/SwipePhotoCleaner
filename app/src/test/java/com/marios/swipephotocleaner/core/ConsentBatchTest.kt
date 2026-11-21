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

    @Test fun emptyApprovalNeverExecutes() {
        assertFalse(ConsentBatch.isUnchanged(emptySet(), true, null, emptyList()))
    }
}
