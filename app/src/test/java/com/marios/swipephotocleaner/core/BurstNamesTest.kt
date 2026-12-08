package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class BurstNamesTest {
    @Test fun recognizesNativeSequencesAndRejectsOrdinaryOrInvalidNames() {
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
