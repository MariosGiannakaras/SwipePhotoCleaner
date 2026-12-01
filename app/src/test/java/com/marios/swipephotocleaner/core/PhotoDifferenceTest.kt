package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.IIOImage
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream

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
        assertTrue(result.strongLocalPatch)
        assertFalse(result.visuallyEquivalent)
        assertArrayEquals(before,a)
    }
    @Test fun uniformIlluminationAndSmallNoiseRemainTransparent() {
        val a=photo()
        val b=IntArray(a.size) { brighten(a[it],15+(it%3)-1) }
        val r=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(r.first.all { it == 0 })
    }
    @Test fun boundedExposureGainDoesNotHideLocalChangeOrRelaxStrictCopy() {
        val a=photo()
        val b=IntArray(a.size) { i ->
            val v=((a[i] and 255)*1.15).toInt()
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val exposure=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(exposure.first.all { it == 0 })
        assertFalse(requireNotNull(PhotoDifference.compare(a,b,w,h,registration=false)).visuallyEquivalent)
        for (y in 30..35) for (x in 30..35) b[y*w+x]=0xffff0000.toInt()
        val edited=requireNotNull(PhotoDifference.compare(a,b,w,h))
        assertTrue(edited.first[32*w+32] != 0)
        assertEquals(0,edited.first[10*w+10])
        assertTrue(edited.changedFraction < .03)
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
        // The high-resolution tier must support the same fractional camera
        // movement rather than shrink to a 12-pixel absolute limit.
        val width=384; val height=256
        val original=IntArray(width*height) { i ->
            val x=i%width; val y=i/width
            val v=(120+45*kotlin.math.sin(x*.08)+38*kotlin.math.cos(y*.13)+
                20*kotlin.math.sin((x+y)*.17)).toInt()
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val shifted=IntArray(original.size) { i ->
            val x=i%width; val y=i/width
            if(x>=15 && y>=10) original[(y-10)*width+x-15] else 0xff333333.toInt()
        }
        val edit=(70+10)*width+100+15
        shifted[edit]=0xffff0000.toInt()
        val larger=requireNotNull(PhotoDifference.compare(original,shifted,width,height))
        assertTrue(larger.first[70*width+100]!=0)
        assertEquals(larger.first[70*width+100],larger.second[edit])
        // Fractional translation after a bounded decode: suppress shared
        // edge fringes without moving/erasing a separately edited region.
        val fw=192; val fh=144
        val fine=IntArray(fw*fh) { index ->
            val x=index%fw; val y=index/fw
            val v=(120+45*kotlin.math.sin(x*.23)+38*kotlin.math.cos(y*.27)+
                24*kotlin.math.sin((x+y)*.38)+17*kotlin.math.cos((x-y)*.67)).toInt().coerceIn(0,255)
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val moved=IntArray(fine.size) { index ->
            val x=index%fw-6.5; val y=index/fw-4.25
            if (x<0 || y<0) 0xff444444.toInt() else {
                val x0=x.toInt(); val y0=y.toInt()
                val fx=x-x0; val fy=y-y0
                fun v(xx:Int,yy:Int)=fine[yy*fw+xx] and 255
                val q=kotlin.math.round(v(x0,y0)*(1-fx)*(1-fy)+v(x0+1,y0)*fx*(1-fy)+
                    v(x0,y0+1)*(1-fx)*fy+v(x0+1,y0+1)*fx*fy).toInt()
                (255 shl 24) or (q shl 16) or (q shl 8) or q
            }
        }
        for(y in 60..65) for(x in 80..85) moved[y*fw+x]=0xffff0000.toInt()
        val subpixel=requireNotNull(PhotoDifference.compare(fine,moved,fw,fh))
        assertTrue(subpixel.meanResidual < 4.5)
        assertTrue(subpixel.changedFraction < .03)
        assertTrue(subpixel.first[57*fw+76]!=0)
        assertEquals(0,subpixel.first[30*fw+30])
    }
    @Test fun changedForegroundRetainsIndependentSpatialEvidenceAndLocalizedMasks() {
        val width = 128; val height = 128
        val random = kotlin.random.Random(91)
        val first = IntArray(width*height) {
            val value = random.nextInt(25,231)
            (255 shl 24) or (value shl 16) or (value shl 8) or value
        }
        val second = first.copyOf()
        for (y in 32 until 96) for (x in 32 until 96) {
            val value = random.nextInt(25,231)
            second[y*width+x] = (255 shl 24) or (value shl 16) or (value shl 8) or value
        }
        val result = requireNotNull(PhotoDifference.compare(first,second,width,height))
        assertTrue(result.distributedSceneAgreement)
        assertTrue(result.changedFraction > .08)
        assertEquals(0, result.first[10*width+10])
        assertTrue(result.first.sliceArray((45*width+45)..(45*width+65)).any { it != 0 })
        assertTrue(PhotoDifference.compare(first,second,width,height,registration=false)?.distributedSceneAgreement != true)
        val unrelated = IntArray(first.size) { random.nextInt() or 0xff000000.toInt() }
        assertNull(PhotoDifference.compare(first,unrelated,width,height))
    }

    @Test fun jpegRecompressionDoesNotBecomeAColorChange() {
        val edgeSize=224
        val a=IntArray(edgeSize*edgeSize) { i ->
            val x=i%edgeSize; val y=i/edgeSize
            (255 shl 24) or ((255-(x*3+y)%256) shl 16) or
                ((255-(y*2+x)%256) shl 8) or (255-(x+y*5)%256)
        }
        val image=BufferedImage(edgeSize,edgeSize,BufferedImage.TYPE_INT_RGB)
        image.setRGB(0,0,edgeSize,edgeSize,a,0,edgeSize)
        for (quality in listOf(.85f,.92f,.96f)) {
            val bytes=ByteArrayOutputStream()
            val writer=ImageIO.getImageWritersByFormatName("jpeg").next()
            try {
                ImageIO.createImageOutputStream(bytes).use { output ->
                    writer.output=output
                    val params=writer.defaultWriteParam
                    params.compressionMode=ImageWriteParam.MODE_EXPLICIT
                    params.compressionQuality=quality
                    writer.write(null,IIOImage(image,null,null),params)
                }
            } finally { writer.dispose() }
            val b=ImageIO.read(ByteArrayInputStream(bytes.toByteArray()))
                .getRGB(0,0,edgeSize,edgeSize,null,0,edgeSize)
            val result=requireNotNull(PhotoDifference.compare(a,b,edgeSize,edgeSize,registration=false))
            assertTrue("quality=$quality: fraction=${result.changedFraction}, residual=${result.meanResidual}",
                result.visuallyEquivalent)
        }
    }
    @Test fun unrelatedAndUnalignableFlatInputsFailClosed() {
        assertNull(PhotoDifference.compare(photo(),photo(999),w,h))
        assertNull(PhotoDifference.compare(IntArray(w*h){0xff202020.toInt()},
            IntArray(w*h){0xff505050.toInt()},w,h))
    }
}
