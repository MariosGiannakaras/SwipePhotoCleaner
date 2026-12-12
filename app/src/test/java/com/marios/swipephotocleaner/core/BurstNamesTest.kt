package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class BurstNamesTest {
    @Test fun recognizesNativeSequencesAndRejectsOrdinaryOrInvalidNames() {

        val input = "20210701_223000_001.JPG"
        assertEquals("20210701_223000_001_saved.JPG", RepairMutationPolicy.ungroupName(input, emptyList()))
        assertEquals("20210701_223000_001_saved_2.JPG",
            RepairMutationPolicy.ungroupName(input, listOf("20210701_223000_001_SAVED.jpg")))
        val occupied = (1..100).map {
            "20210701_223000_001_saved" + (if (it == 1) "" else "_$it") + ".JPG"
        }
        assertNull(RepairMutationPolicy.ungroupName(input, occupied))
        listOf("ordinary.jpg", "../$input", "20210230_223000_001.JPG",
            "20210701_223000_000.JPG", "20210701_223000_001.mp4",
            "20210701_223000_001_saved.JPG").forEach {
            assertNull(it, RepairMutationPolicy.ungroupName(it, emptyList()))
        }
        listOf(input, "IMG_20210701_223000_BURST001_COVER.jpg",
            "DSC_0001_BURST20210701223000123.JPG", "20210701_223000_002.heic").forEach {
            val chosen = requireNotNull(RepairMutationPolicy.ungroupName(it, emptyList()))
            assertNull(BurstNames.parse(chosen))
            assertEquals(it.substringAfterLast('.'), chosen.substringAfterLast('.'))
        }
        val first = requireNotNull(BurstNames.parse("20261208_131415_001.jpg"))
        val last = requireNotNull(BurstNames.parse("20261208_131415_100.JPG"))
        assertEquals(first.sequence, last.sequence)
        assertEquals(1, first.ordinal)
        assertEquals(100, last.ordinal)
        assertNotEquals(first.sequence, BurstNames.parse("20261208_131416_001.jpg")?.sequence)
        assertEquals(BurstNames.parse("IMG_20261208_131415_BURST001_COVER.jpg")?.sequence,
            BurstNames.parse("IMG_20261208_131415_BURST002.jpg")?.sequence)
        assertEquals(BurstNames.parse("DSC_0001_BURST20261208131415123.JPG")?.sequence,
            BurstNames.parse("DSC_0002_BURST20261208131415123.JPG")?.sequence)
        listOf("IMG_0001.jpg", "20261208_131415.jpg", "20261208_131415_000.jpg",
            "20260230_131415_001.jpg", "20261208_251415_001.jpg",
            "20261208_131415_001.mp4", "20261208_131415_001 (1).jpg").forEach {
            assertNull(it, BurstNames.parse(it))
        }
    }
}
