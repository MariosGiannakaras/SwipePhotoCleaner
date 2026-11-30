package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Conservative fallback for quarter-turns and moderate rectangular crops.
 * It evaluates only global geometry (no local warps that could erase an
 * object change). Low-confidence/ambiguous pairs return null; pixels outside
 * the verified common view remain transparent in both source coordinates.
 */
object PhotoRegistration {
    private data class Rect(val x: Int, val y: Int, val w: Int, val h: Int)
    private data class Raster(val pixels: IntArray, val w: Int, val h: Int)
    internal data class Geometry(val first: IntArray, val second: IntArray, val overlap: Double)
    private data class Fit(val turn: Int, val a: Rect, val b: Rect, val score: Double,
                           val fraction: Double)

    private fun full(r: Raster) = Rect(0,0,r.w,r.h)
    private fun area(r: Rect, image: Raster) = r.w.toDouble()*r.h/(image.w*image.h)
    private fun rotateIndex(x: Int, y: Int, w: Int, h: Int, turn: Int): Int = when (turn) {
        0 -> y*w+x
        1 -> (h-1-x)*w+y
        2 -> (h-1-y)*w+(w-1-x)
        else -> x*w+(w-1-y)
    }

    private fun rotate(image: Raster, turn: Int, check: () -> Unit): Raster {
        if (turn == 0) return image
        val w = if (turn % 2 == 0) image.w else image.h
        val h = if (turn % 2 == 0) image.h else image.w
        val pixels = IntArray(w*h)
        for (y in 0 until h) {
            check()
            for (x in 0 until w) pixels[y*w+x] = image.pixels[rotateIndex(x,y,image.w,image.h,turn)]
        }
        return Raster(pixels,w,h)
    }

    private fun crops(image: Raster, aspect: Double): List<Rect> {
        val maxW = minOf(image.w.toDouble(), image.h * aspect)
        val maxH = maxW / aspect
        val result = LinkedHashSet<Rect>()
        for (scale in listOf(1.0,.95,.90,.85,.82)) {
            val w = (maxW*scale).roundToInt().coerceIn(1,image.w)
            val h = (maxH*scale).roundToInt().coerceIn(1,image.h)
            if (w < 8 || h < 8 || w.toDouble()*h < image.w.toDouble()*image.h*.65) continue
            val dx = image.w-w; val dy = image.h-h
            // Center and modest off-center framing, not arbitrary crop hunting.
            for ((fx,fy) in listOf(.5 to .5,.25 to .5,.75 to .5,.5 to .25,.5 to .75))
                result += Rect((dx*fx).roundToInt(),(dy*fy).roundToInt(),w,h)
        }
        return result.toList()
    }

    private fun resample(image: Raster, rect: Rect, w: Int, h: Int, check: () -> Unit): IntArray {
        val out = IntArray(w*h)
        for (y in 0 until h) {
            check()
            val sy = (rect.y+(y+.5)*rect.h/h-.5).coerceIn(rect.y.toDouble(),(rect.y+rect.h-1).toDouble())
            val y0 = floor(sy).toInt(); val y1 = minOf(y0+1,rect.y+rect.h-1)
            val fy = sy-y0
            for (x in 0 until w) {
                val sx = (rect.x+(x+.5)*rect.w/w-.5).coerceIn(rect.x.toDouble(),(rect.x+rect.w-1).toDouble())
                val x0 = floor(sx).toInt(); val x1 = minOf(x0+1,rect.x+rect.w-1)
                val fx = sx-x0
                val a=image.pixels[y0*image.w+x0]; val b=image.pixels[y0*image.w+x1]
                val c=image.pixels[y1*image.w+x0]; val d=image.pixels[y1*image.w+x1]
                fun channel(shift: Int): Int {
                    val top=((a ushr shift) and 255)*(1-fx)+((b ushr shift) and 255)*fx
                    val bottom=((c ushr shift) and 255)*(1-fx)+((d ushr shift) and 255)*fx
                    return (top*(1-fy)+bottom*fy).roundToInt().coerceIn(0,255)
                }
                out[y*w+x]=(channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
        }
        return out
    }

    private fun compare(a: Raster, ar: Rect, b: Raster, br: Rect, maxSide: Int,
                        translation: Boolean, check: () -> Unit): Triple<PhotoDifference.Result,Int,Int>? {
        if (abs(ar.w.toDouble()/ar.h/(br.w.toDouble()/br.h)-1) > .025) return null
        val w0 = minOf(ar.w,br.w); val h0 = minOf(ar.h,br.h)
        val ratio = minOf(1.0,maxSide.toDouble()/maxOf(w0,h0))
        val w = (w0*ratio).roundToInt(); val h = (h0*ratio).roundToInt()
        if (w < 8 || h < 8) return null
        val r = PhotoDifference.compare(resample(a,ar,w,h,check),resample(b,br,w,h,check),
            w,h,check,translation) ?: return null
        return Triple(r,w,h)
    }

    private fun project(mask: IntArray, w: Int, h: Int, image: Raster, rect: Rect,
                        check: () -> Unit): IntArray {
        val out = IntArray(image.w*image.h)
        for (y in 0 until rect.h) {
            check()
            val sy = ((y+.5)*h/rect.h).toInt().coerceIn(0,h-1)
            for (x in 0 until rect.w) {
                val sx = ((x+.5)*w/rect.w).toInt().coerceIn(0,w-1)
                out[(rect.y+y)*image.w+rect.x+x]=mask[sy*w+sx]
            }
        }
        return out
    }

    internal fun compare(first: IntArray, aw: Int, ah: Int, second: IntArray, bw: Int, bh: Int,
                         check: () -> Unit = {}): Geometry? {
        require(aw in 8..768 && ah in 8..768 && bw in 8..768 && bh in 8..768)
        require(first.size == aw*ah && second.size == bw*bh)
        val a=Raster(first,aw,ah); val originalB=Raster(second,bw,bh)
        val fits = mutableListOf<Fit>()
        for (turn in 0..3) {
            check()
            val b=rotate(originalB,turn,check)
            val pairs=LinkedHashSet<Pair<Rect,Rect>>()
            for (ar in crops(a,b.w.toDouble()/b.h)) pairs += ar to full(b)
            for (br in crops(b,a.w.toDouble()/a.h)) pairs += full(a) to br
            for ((ar,br) in pairs) {
                check()
                val r=compare(a,ar,b,br,72,false,check)?.first ?: continue
                if (r.meanResidual > 14 || r.changedFraction > .30) continue
                // Prefer full coverage where the evidence is otherwise close.
                val score=r.meanResidual+r.changedFraction*12+2*(1-minOf(area(ar,a),area(br,b)))
                fits += Fit(turn,ar,br,score,r.changedFraction)
            }
        }
        val best=fits.minWithOrNull(compareBy<Fit> { it.score }.thenBy { it.turn }) ?: return null
        // Repetitive/symmetric structure must not choose an arbitrary
        // orientation that paints differences in the wrong location.
        if (best.fraction > 0 && fits.any { it.turn != best.turn && it.score <= best.score+.35 }) return null
        val b=rotate(originalB,best.turn,check)
        val (result,w,h)=compare(a,best.a,b,best.b,768,true,check) ?: return null
        val overlap=minOf(area(best.a,a),area(best.b,b))*result.overlap
        if (overlap < .65 || result.changedFraction > .35) return null
        val ma=project(result.first,w,h,a,best.a,check)
        val mb=project(result.second,w,h,b,best.b,check)
        val originalMask=IntArray(second.size)
        for (y in 0 until b.h) {
            check()
            for (x in 0 until b.w) originalMask[rotateIndex(x,y,bw,bh,best.turn)]=mb[y*b.w+x]
        }
        return Geometry(ma,originalMask,overlap)
    }
}
