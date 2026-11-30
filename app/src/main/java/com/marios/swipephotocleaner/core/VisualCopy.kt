package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Strict read-only same-framing copy verifier. The common area-sampled
 * raster is symmetric in input order and rejects deliberate lighting edits.
 * Keep the coarser fallback exclusive to materially resized sources. */
object VisualCopy {
    fun verify(a: IntArray, aw: Int, ah: Int, aSourceSide: Int,
               b: IntArray, bw: Int, bh: Int, bSourceSide: Int,
               check: () -> Unit = {}): Boolean {
        if (aw !in 8..224 || ah !in 8..224 || bw !in 8..224 || bh !in 8..224 ||
            a.size != aw*ah || b.size != bw*bh || aSourceSide <= 0 || bSourceSide <= 0) return false
        val aspectA=aw.toDouble()/ah; val aspectB=bw.toDouble()/bh
        if (abs(aspectA-aspectB)/minOf(aspectA,aspectB) > .015) return false
        val w=minOf(aw,bw); val h=minOf(ah,bh)
        fun result(maxSide: Int): PhotoDifference.Result? {
            val ratio=minOf(1.0,maxSide.toDouble()/maxOf(w,h))
            val tw=(w*ratio).roundToInt(); val th=(h*ratio).roundToInt()
            if (tw < 8 || th < 8) return null
            val first=areaSample(a,aw,ah,tw,th,check)
            val second=areaSample(b,bw,bh,tw,th,check)
            if (!consistentColor(first,second,tw,th,check)) return null
            return PhotoDifference.compare(first,second,tw,th,check,false)
        }
        val first=areaSample(a,aw,ah,w,h,check)
        val second=areaSample(b,bw,bh,w,h,check)
        if (!consistentColor(first,second,w,h,check)) return false
        val fine=PhotoDifference.compare(first,second,w,h,check,false)
        if (fine?.visuallyEquivalent == true) return true
        if (maxOf(aSourceSide,bSourceSide).toDouble()/minOf(aSourceSide,bSourceSide) < 1.25 ||
            (fine != null && abs(fine.illuminationShift)>5)) return false
        return result(96)?.resizedCopyEquivalent == true
    }

    /** JPEG noise is largely zero-mean over a neighborhood. A coherent color
     * edit or patch should not disappear in a global changed-fraction average.
     * The midtone check avoids a black/white background hiding an exposure edit. */
    private fun consistentColor(a: IntArray,b: IntArray,w: Int,h: Int,
                                check: () -> Unit): Boolean {
        val block=maxOf(4,minOf(w,h)/12)
        val stride=block/2
        for (y in 0..h-block step stride) {
            check()
            for (x in 0..w-block step stride) {
                var red=0; var green=0; var blue=0
                for (yy in y until y+block) for (xx in x until x+block) {
                    val i=yy*w+xx; val p=a[i]; val q=b[i]
                    red+=((q ushr 16) and 255)-((p ushr 16) and 255)
                    green+=((q ushr 8) and 255)-((p ushr 8) and 255)
                    blue+=(q and 255)-(p and 255)
                }
                if (maxOf(abs(red),abs(green),abs(blue))>10*block*block) return false
            }
        }
        var sumA=0L; var sumB=0L; var count=0
        for (i in a.indices) {
            if (i%w==0) check()
            for (shift in 0..16 step 8) {
                val p=(a[i] ushr shift) and 255; val q=(b[i] ushr shift) and 255
                if (p in 11..219 && q in 11..219) { sumA+=p; sumB+=q; count++ }
            }
        }
        return count<32 || abs(sumA-sumB)<=.025*minOf(sumA,sumB)
    }

    // True area sampling reduces aliasing of camera-detail/JPEG artifacts:
    // nearest/bilinear shrinking can choose different source edge pixels.
    private fun areaSample(p: IntArray, sw: Int, sh: Int, w: Int, h: Int,
                           check: () -> Unit): IntArray {
        if (sw==w && sh==h) return p
        val output=IntArray(w*h)
        for (y in 0 until h) {
            check()
            val y0=y.toDouble()*sh/h; val y1=(y+1.0)*sh/h
            for (x in 0 until w) {
                val x0=x.toDouble()*sw/w; val x1=(x+1.0)*sw/w
                var aa=0.0; var rr=0.0; var gg=0.0; var bb=0.0; var total=0.0
                for (sy in floor(y0).toInt() until ceil(y1).toInt().coerceAtMost(sh))
                    for (sx in floor(x0).toInt() until ceil(x1).toInt().coerceAtMost(sw)) {
                        val weight=(minOf(x1,sx+1.0)-maxOf(x0,sx.toDouble()))*
                            (minOf(y1,sy+1.0)-maxOf(y0,sy.toDouble()))
                        val pixel=p[sy*sw+sx]
                        aa+=((pixel ushr 24) and 255)*weight
                        rr+=((pixel ushr 16) and 255)*weight
                        gg+=((pixel ushr 8) and 255)*weight
                        bb+=(pixel and 255)*weight
                        total+=weight
                    }
                fun ch(value:Double)=(value/total).roundToInt().coerceIn(0,255)
                output[y*w+x]=(ch(aa) shl 24) or (ch(rr) shl 16) or (ch(gg) shl 8) or ch(bb)
            }
        }
        return output
    }
}
