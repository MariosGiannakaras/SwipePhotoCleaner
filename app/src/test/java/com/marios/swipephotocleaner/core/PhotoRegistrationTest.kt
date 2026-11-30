package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PhotoRegistrationTest {
    private fun photo(w: Int, h: Int, seed: Int=17): IntArray {
        val r=Random(seed)
        return IntArray(w*h){ i ->
            val x=i%w; val y=i/w
            val v=(r.nextInt(30,200)+x/2+y/3).coerceAtMost(245)
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
    }
    @Test fun quarterTurnHasNoArtificialDifferences() {
        val w=100; val h=80
        val a=photo(w,h)
        val b=IntArray(a.size){ i -> val x=i%h; val y=i/h; a[(h-1-x)*w+y] }
        val r=requireNotNull(PhotoRegistration.compare(a,w,h,b,h,w))
        assertEquals(1.0,r.overlap,0.0)
        assertTrue(r.first.all{it==0})
        assertTrue(r.second.all{it==0})
    }
    @Test fun rotatedEditIsProjectedIntoBothOriginalCoordinateSystems() {
        val w=100; val h=80
        val a=photo(w,h)
        val modified=a.copyOf()
        for (y in 30..36) for (x in 40..46) modified[y*w+x]=0xffff0000.toInt()
        val b=IntArray(a.size){ i -> val x=i%h; val y=i/h; modified[(h-1-x)*w+y] }
        val r=requireNotNull(PhotoRegistration.compare(a,w,h,b,h,w))
        assertTrue(r.first[33*w+43] ushr 24 > 0)
        assertEquals(r.first[33*w+43],r.second[43*h+(h-1-33)])
        assertEquals(0,r.first[5*w+5])
    }
    @Test fun centerCropPreservesTransparentUncoveredAndUnchangedAreas() {
        val w=100;val h=80;val cw=82;val ch=66
        val a=photo(w,h);val before=a.copyOf()
        val b=IntArray(cw*ch){ i->a[(i/cw+7)*w+i%cw+9] }
        for (y in 25..31) for (x in 30..36) b[y*cw+x]=0xffff0000.toInt()
        val r=requireNotNull(PhotoRegistration.compare(a,w,h,b,cw,ch))
        assertTrue(r.overlap in .65.. .75)
        assertTrue(r.first[(28+7)*w+33+9] ushr 24 > 0)
        assertTrue(r.second[28*cw+33] ushr 24 > 0)
        assertEquals(0,r.first[0])
        assertEquals(0,r.first[12*w+14])
        assertArrayEquals(before,a)
    }
    @Test fun unrelatedDifferentGeometryFailsClosedAndCancellationIsRespected() {
        assertNull(PhotoRegistration.compare(photo(100,80),100,80,photo(80,100,999),80,100))
        try {
            PhotoRegistration.compare(photo(100,80),100,80,photo(80,100),80,100) {
                throw kotlinx.coroutines.CancellationException("cancelled")
            }
            fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) {}
    }
}
