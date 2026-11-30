package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PhotoDifferenceTest {
    private val w = 80
    private val h = 80
    private fun photo(seed: Int = 17): IntArray {
        val random = Random(seed)
        return IntArray(w*h) { val value = random.nextInt(35,195)
            (255 shl 24) or (value shl 16) or (value shl 8) or value }
    }
    private fun brighten(p: Int, change: Int): Int {
        val v = ((p and 255)+change).coerceIn(0,255)
        return (255 shl 24) or (v shl 16) or (v shl 8) or v
    }
    @Test fun unchangedPixelsHaveAbsolutelyZeroAlpha() {
        val a=photo()
        val result=requireNotNull(PhotoDifference.compare(a,a.copyOf(),w,h))
        assertTrue(result.first.all { it == 0 })
        assertTrue(result.second.all { it == 0 })
        assertEquals(0.0,result.changedFraction,0.0)
    }
    @Test fun localChangesStayLocalAndSourceIsUntouched() {
        val a=photo()
        val before=a.copyOf()
        val b=a.copyOf()
        for (y in 30..35) for (x in 30..35) b[y*w+x]=0xffff0000.toInt()
        val result=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(result.first[32*w+32] ushr 24 > 0)
        assertEquals(0,result.first[10*w+10])
        assertTrue(result.changedFraction < .03)
        assertArrayEquals(before,a)
    }
    @Test fun uniformIlluminationAndSmallNoiseRemainTransparent() {
        val a=photo()
        val b=IntArray(a.size) { brighten(a[it],15+(it%3)-1) }
        val r=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(r.first.all { it == 0 })
    }
    @Test fun translatedInputProjectsMapsIntoEachImage() {
        val a=photo()
        val b=IntArray(a.size) { i ->
            val x=i%w; val y=i/w
            if (x>=3 && y>=2) a[(y-2)*w+x-3] else 0xff777777.toInt()
        }
        b[32*w+33]=0xffff0000.toInt()
        val r=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(r.overlap < 1.0)
        assertTrue(r.first[30*w+30] != 0)
        assertEquals(r.first[30*w+30],r.second[32*w+33])
        assertEquals(0,r.second[0])
    }
    @Test fun unrelatedAndUnalignableFlatInputsFailClosed() {
        assertNull(PhotoDifference.compare(photo(),photo(999),w,h))
        assertNull(PhotoDifference.compare(IntArray(w*h){0xff202020.toInt()},
            IntArray(w*h){0xff505050.toInt()},w,h))
    }
}
