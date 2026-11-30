package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class VisualCopyTest {
    private fun gray(v: Int) = (255 shl 24) or (v shl 16) or (v shl 8) or v
    private fun photo(w: Int,h: Int) = IntArray(w*h) { i ->
        val x=i%w; val y=i/w
        gray((40+70*(x/w.toDouble())+75*(y/h.toDouble())+
            20*kotlin.math.sin(x/w.toDouble()*20)+20*kotlin.math.cos(y/h.toDouble()*20)).toInt())
    }
    @Test fun resizedCopyUsesSymmetricAreaComparison() {
        val a=photo(224,168); val b=photo(112,84)
        assertTrue(VisualCopy.verify(a,224,168,224,b,112,84,112))
        assertTrue(VisualCopy.verify(b,112,84,112,a,224,168,224))
        assertFalse(VisualCopy.verify(a,224,168,224,b,84,112,112))
    }
    @Test fun smallCoherentColorPatchCannotDisappearInGlobalAverage() {
        val a=photo(224,224)
        val b=a.copyOf()
        for(y in 96..112) for(x in 96..112) {
            val i=y*224+x; val pixel=a[i]; val red=((pixel ushr 16) and 255)+30
            b[i]=(pixel and 0xff00ffff.toInt()) or (red.coerceAtMost(255) shl 16)
        }
        assertFalse(VisualCopy.verify(a,224,224,224,b,224,224,224))
        assertFalse(VisualCopy.verify(a,224,224,448,b,224,224,224))
    }
    @Test fun exposureNormalizationIsOnlyForVisualizationNotCopyVerdicts() {
        val a=photo(224,224)
        val b=IntArray(a.size) { gray(((a[it] and 255)+15).coerceAtMost(255)) }
        val result=requireNotNull(PhotoDifference.compare(a,b,224,224,registration=false))
        assertTrue(result.first.all { it==0 })
        assertFalse(result.visuallyEquivalent)
        assertFalse(VisualCopy.verify(a,224,224,224,b,224,224,224))
    }
}
