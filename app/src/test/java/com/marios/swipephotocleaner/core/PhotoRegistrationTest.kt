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
    // Synthetic camera scene: distributed distinctive smooth neighborhoods
    // around a largely changed foreground, plus genuinely low-texture space.
    private fun scene(w: Int = 192, h: Int = 144, seed: Int = 17): IntArray {
        fun noise(x:Int,y:Int):Int {
            var v=(x.toLong()*73856093L xor y.toLong()*19349663L xor
                seed.toLong()*83492791L) and 0x7fffffffL
            v=((v xor (v shr 13))*1274126177L) and 0x7fffffffL
            return 30+(v and 191L).toInt()
        }
        fun gray(v:Int) = (255 shl 24) or (v shl 16) or (v shl 8) or v
        return IntArray(w*h) { i ->
            val x=i%w; val y=i/w; val gx=x/4; val gy=y/4
            val fx=(x%4)/4.0; val fy=(y%4)/4.0
            val value=((noise(gx,gy)*(1-fx)+noise(gx+1,gy)*fx)*(1-fy)+
                (noise(gx,gy+1)*(1-fx)+noise(gx+1,gy+1)*fx)*fy)
            val anchor=kotlin.math.abs((x+.5)%(w/6.0)-w/12.0)<11 &&
                kotlin.math.abs((y+.5)%(h/6.0)-h/12.0)<9
            val central=x>w*.29 && x<w*.71 && y>h*.29 && y<h*.71
            gray(if (central) 45+(x*2+y*3)%130 else if (anchor) kotlin.math.round(value).toInt() else 215)
        }
    }

    private fun movedForeground(a:IntArray,w:Int,h:Int,dx:Double,dy:Double,
                                angle:Double=0.0,scale:Double=1.0):IntArray {
        val c=kotlin.math.cos(angle)*scale; val s=kotlin.math.sin(angle)*scale
        val cx=(w-1)/2.0; val cy=(h-1)/2.0
        fun sample(x:Double,y:Double):Int {
            if (x<0 || y<0 || x>w-1 || y>h-1) return 215
            val x0=x.toInt(); val y0=y.toInt(); val x1=minOf(w-1,x0+1); val y1=minOf(h-1,y0+1)
            val fx=x-x0; val fy=y-y0
            fun v(u:Int,v:Int)=a[v*w+u] and 255
            return kotlin.math.round((v(x0,y0)*(1-fx)+v(x1,y0)*fx)*(1-fy)+
                (v(x0,y1)*(1-fx)+v(x1,y1)*fx)*fy).toInt().coerceIn(0,255)
        }
        return IntArray(w*h){ i ->
            val x=i%w;val y=i/w;val u=x-cx-dx;val v=y-cy-dy
            val ax=(c*u+s*v)/(scale*scale)+cx;val ay=(-s*u+c*v)/(scale*scale)+cy
            val changed=x>w*.29+dx && x<w*.71+dx && y>h*.29+dy && y<h*.71+dy
            val gray=if (changed) 180+(x*3)%35 else sample(ax,ay)
            (255 shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
    }

    @Test fun stationarySceneAnchorsRecoverTranslationWithChangedForeground() {
        val w=192; val h=144
        val a=scene(w,h);val b=movedForeground(a,w,h,3.0,-2.0)
        val beforeA=a.copyOf();val beforeB=b.copyOf()
        val r=requireNotNull(PhotoRegistration.compare(a,w,h,b,w,h))
        assertTrue("Expected independently verified scene registration",r.sceneRegistered)
        assertTrue(r.overlap>.9)
        assertTrue(r.first[(h/2)*w+w/2] ushr 24>0)
        assertTrue(r.second[(h/2-2)*w+w/2+3] ushr 24>0)
        assertEquals(0,r.first[10*w+10])
        assertEquals(0,r.first[0])
        assertEquals(0,r.second[0])
        assertArrayEquals(beforeA,a);assertArrayEquals(beforeB,b)
    }

    @Test fun boundedSmallRotationAndScaleProjectLocalChangesBackToBothSources() {
        val w=192;val h=144;val a=scene(w,h)
        val b=movedForeground(a,w,h,2.0,-1.0,.025,1.018)
        val r=requireNotNull(PhotoRegistration.compare(a,w,h,b,w,h))
        assertTrue(r.sceneRegistered)
        assertTrue(r.overlap>.75)
        assertTrue(r.first[(h/2)*w+w/2] ushr 24>0)
        assertTrue(r.second[(h/2-1)*w+w/2+2] ushr 24>0)
        assertEquals(0,r.first[0])
        assertTrue("Unchanged majority must stay clear",r.first.count{it ushr 24>0}<w*h/2)
    }

    @Test fun unrelatedAnchorTexturesAndFlatRastersDoNotReceiveSceneRegistration() {
        val w=192;val h=144;val a=scene(w,h)
        assertNull(PhotoRegistration.compare(a,w,h,scene(w,h,921),w,h))
        assertNull(PhotoRegistration.compare(a,w,h,IntArray(w*h){0xff787878.toInt()},w,h))
    }

}
