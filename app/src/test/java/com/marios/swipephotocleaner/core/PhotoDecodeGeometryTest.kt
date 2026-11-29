package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class PhotoDecodeGeometryTest {
    @Test fun fitNeverUpsamplesAndRetainsOriginalAspect() {
        val r = PhotoDecodeGeometry.region(12000, 8000, 1080, 2200, 1f, 0f, 0f, false)!!
        assertEquals(1080, r.targetWidth)
        assertEquals(720, r.targetHeight)
        assertEquals(0, r.left)
        assertEquals(r.targetWidth, r.right)
        val small = PhotoDecodeGeometry.region(24, 24, 1200, 1200, 5f, 0f, 0f, true)!!
        assertEquals(24, small.targetWidth)
        assertEquals(24, small.targetHeight)
    }

    @Test fun zoomUsesSourceDetailAndCropsToVisibleArea() {
        val base = PhotoDecodeGeometry.region(12000, 8000, 1080, 2200, 1f, 0f, 0f, false)!!
        val detail = PhotoDecodeGeometry.region(12000, 8000, 1080, 2200, 5f, 0f, 0f, true)!!
        assertTrue(detail.targetWidth > base.targetWidth * 2)
        assertTrue(detail.width < detail.targetWidth)
        assertTrue(detail.height < detail.targetHeight)
        assertTrue(detail.width.toLong() * detail.height <= PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
        val panned = PhotoDecodeGeometry.region(12000, 8000, 1080, 2200, 5f, 2000f, 0f, true)!!
        assertTrue(panned.left.toDouble() / panned.targetWidth < detail.left.toDouble() / detail.targetWidth)
    }

    @Test fun giantAndExtremeAspectRatiosNeverRequestHugeOutput() {
        for (w in listOf(1, 24, 1080, 16000, Int.MAX_VALUE))
            for (h in listOf(1, 24, 1080, 16000, Int.MAX_VALUE))
                for (zoom in listOf(1f, 2.5f, 5f))
                    for (detail in listOf(false, true)) {
                        val r = PhotoDecodeGeometry.region(w, h, 2560, 1600, zoom, 0f, 0f, detail)!!
                        assertTrue(r.targetWidth in 1..minOf(w, 16384))
                        assertTrue(r.targetHeight in 1..minOf(h, 16384))
                        assertTrue(r.left in 0 until r.right && r.right <= r.targetWidth)
                        assertTrue(r.top in 0 until r.bottom && r.bottom <= r.targetHeight)
                        assertTrue(r.width.toLong() * r.height <= PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
                    }
    }

    @Test fun invalidRequestsAreRejected() {
        assertNull(PhotoDecodeGeometry.region(0, 2, 1, 1, 1f, 0f, 0f, false))
        assertNull(PhotoDecodeGeometry.region(2, 2, 1, 1, Float.NaN, 0f, 0f, true))
        assertNull(PhotoDecodeGeometry.region(2, 2, 1, 1, 5f, Float.NaN, 0f, true))
    }
}
