package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Bounded, conservative translation registration and local RGB/edge residuals.
 * No inpainting, local warp or source modification. Uncovered pixels stay clear.
 * The caller supplies equal-aspect, orientation-correct sRGB rasters. */
object PhotoDifference {
    data class Result(val first: IntArray, val second: IntArray, val overlap: Double,
                      val changedFraction: Double, val meanResidual: Double)

    fun compare(a: IntArray, b: IntArray, width: Int, height: Int,
                check: () -> Unit = {}, registration: Boolean = true): Result? {
        require(width in 8..768 && height in 8..768 && a.size == width * height && b.size == a.size)
        val n = a.size
        if (a.contentEquals(b)) return Result(IntArray(n), IntArray(n), 1.0, 0.0, 0.0)
        fun channel(pixel: Int, shift: Int) = (pixel ushr shift) and 255
        fun luma(pixel: Int) = (77 * channel(pixel, 16) + 150 * channel(pixel, 8) + 29 * channel(pixel, 0)) shr 8
        val al = IntArray(n) { luma(a[it]) }
        val bl = IntArray(n) { luma(b[it]) }
        // Match image gradients, independent of global additive illumination.
        fun edges(p: IntArray): IntArray = IntArray(n) { i ->
            if (i % width == 0 || i < width) 0
            else abs(p[i] - p[i - 1]) + abs(p[i] - p[i - width])
        }
        val ae = edges(al); val be = edges(bl)
        val step = max(1, minOf(width, height) / 100)
        data class Fit(val dx: Int, val dy: Int, val error: Double, val texture: Double)
        fun fit(dx: Int, dy: Int): Fit {
            var diff = 0L; var signal = 0L; var count = 0
            for (y in max(1, 1-dy) until minOf(height, height-dy) step step) {
                check()
                for (x in max(1, 1-dx) until minOf(width, width-dx) step step) {
                    val i = y * width + x; val j = (y+dy)*width+x+dx
                    diff += abs(ae[i]-be[j]); signal += ae[i]+be[j]; count++
                }
            }
            return Fit(dx,dy, if (signal == 0L) 1.0 else diff.toDouble()/signal,
                if (count == 0) 0.0 else signal.toDouble()/count)
        }
        val radius = if (registration) minOf(12, minOf(width,height)/16) else 0
        val fits = mutableListOf(fit(0, 0))
        // All bounded integer offsets, subsampled in the scoring pass, avoid
        // missing an odd-pixel shift on high-frequency details.
        for (dy in -radius..radius) for (dx in -radius..radius)
            if (dx != 0 || dy != 0) fits += fit(dx,dy)
        val best = fits.minWith(compareBy<Fit> { it.error }.thenBy { abs(it.dx)+abs(it.dy) })
        // Reject unrelated/flat/ambiguous registrations instead of coloring the whole photograph.
        if (best.texture < 3.0 || best.error > 0.35) return null
        if ((best.dx != 0 || best.dy != 0) && fits.any {
                abs(it.dx-best.dx)+abs(it.dy-best.dy) > 2 && it.error <= best.error+0.035
            }) return null
        val left=max(0,-best.dx); val top=max(0,-best.dy)
        val right=minOf(width,width-best.dx); val bottom=minOf(height,height-best.dy)
        val overlap=(right-left).toDouble()*(bottom-top)/n
        if (overlap < 0.85) return null
        // Gradient magnitude alone can correlate unrelated textures. Require
        // actual luminance structure to coincide as well.
        var sa=0.0; var sb=0.0; var saa=0.0; var sbb=0.0; var sab=0.0; var samples=0
        for (y in top until bottom step step) {
            check()
            for (x in left until right step step) {
                val av=al[y*width+x].toDouble()
                val bv=bl[(y+best.dy)*width+x+best.dx].toDouble()
                sa+=av; sb+=bv; saa+=av*av; sbb+=bv*bv; sab+=av*bv; samples++
            }
        }
        val variance=(saa-sa*sa/samples)*(sbb-sb*sb/samples)
        if (variance <= 0 || (sab-sa*sb/samples)/sqrt(variance) < .80) return null
        // Median luminance change, bounded; do not normalize chroma or local change.
        val histogram=IntArray(511)
        var count=0
        for (y in top until bottom) {
            check()
            for (x in left until right) {
                val i=y*width+x; val j=(y+best.dy)*width+x+best.dx
                histogram[bl[j]-al[i]+255]++; count++
            }
        }
        var cumulative=0
        val median=histogram.indexOfFirst { cumulative+=it; cumulative>= (count+1)/2 }-255
        val illumination=median.coerceIn(-40,40)
        val raw=IntArray(n)
        var sum=0L
        for (y in top until bottom) {
            check()
            for (x in left until right) {
                val i=y*width+x; val j=(y+best.dy)*width+x+best.dx
                val rgb=maxOf(abs(channel(b[j],16)-channel(a[i],16)-illumination),
                    abs(channel(b[j],8)-channel(a[i],8)-illumination),
                    abs(channel(b[j],0)-channel(a[i],0)-illumination))
                val edge=abs(ae[i]-be[j])
                raw[i]=maxOf(rgb, abs(channel(a[i],24)-channel(b[j],24)), (edge*0.55).roundToInt())
                sum+=raw[i]
            }
        }
        val first=IntArray(n); val second=IntArray(n)
        var changed=0
        for (y in top until bottom) {
            check()
            for (x in left until right) {
                val i=y*width+x
                val v=raw[i]
                if (v < 15) continue // transparent noise floor
                var support=0
                for (yy in max(top,y-1)..minOf(bottom-1,y+1))
                    for (xx in max(left,x-1)..minOf(right-1,x+1))
                        if (raw[yy*width+xx]>=15) support++
                if (support < 3 && v < 42) continue
                val strength=((v-15)/85.0).coerceIn(0.0,1.0)
                val green=(235*(1-strength)).roundToInt()
                val alpha=(55+140*strength).roundToInt()
                val color=(alpha shl 24) or (255 shl 16) or (green shl 8)
                first[i]=color
                second[(y+best.dy)*width+x+best.dx]=color
                changed++
            }
        }
        return Result(first,second,overlap,changed.toDouble()/count,sum.toDouble()/count)
    }
}
