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
                      val changedFraction: Double, val meanResidual: Double,
                      val strongLocalPatch: Boolean = false, val illuminationShift: Int = 0,
                      val distributedSceneAgreement: Boolean = false) {
        /** Conservative interim threshold; representative camera/receipt tests still required. */
        val visuallyEquivalent: Boolean get() = !strongLocalPatch && abs(illuminationShift) <= 5 &&
            changedFraction <= .06 && meanResidual <= 5.0
        /** Only for a pair with substantially different source resolution. */
        val resizedCopyEquivalent: Boolean get() = !strongLocalPatch && abs(illuminationShift) <= 5 &&
            changedFraction <= .07 && meanResidual <= 6.5
    }

    fun compare(a: IntArray, b: IntArray, width: Int, height: Int,
                check: () -> Unit = {}, registration: Boolean = true): Result? =
        compareInternal(a, b, width, height, check, registration, verifiedAlignment = false)

    /** Only the heatmap's independently verified, globally registered overlap may use
     * this path. Strict visual-copy verification always calls compare() above. */
    internal fun compareVerifiedAlignment(a: IntArray, b: IntArray, width: Int, height: Int,
                                          check: () -> Unit): Result? =
        compareInternal(a, b, width, height, check, registration = true, verifiedAlignment = true)

    private fun compareInternal(a: IntArray, b: IntArray, width: Int, height: Int,
                                check: () -> Unit, registration: Boolean, verifiedAlignment: Boolean): Result? {
        require(width in 8..768 && height in 8..768 && a.size == width * height && b.size == a.size)
        val n = a.size
        if (a.contentEquals(b)) return Result(IntArray(n), IntArray(n), 1.0, 0.0, 0.0)
        fun channel(pixel: Int, shift: Int) = (pixel ushr shift) and 255
        fun luma(pixel: Int) = (77 * channel(pixel, 16) + 150 * channel(pixel, 8) + 29 * channel(pixel, 0)) shr 8
        val al = IntArray(n) { luma(a[it]) }
        var bl = IntArray(n) { luma(b[it]) }
        // Match image gradients, independent of global additive illumination.
        fun edges(p: IntArray): IntArray = IntArray(n) { i ->
            if (i % width == 0 || i < width) 0
            else abs(p[i] - p[i - 1]) + abs(p[i] - p[i - width])
        }
        val ae = edges(al); var be = edges(bl)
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
        // Search relative to both dimensions so the allowed motion does
        // not shrink at the higher-resolution comparison/zoom tier.
        val radiusX = if (registration && !verifiedAlignment) minOf(48, width/12) else 0
        val radiusY = if (registration && !verifiedAlignment) minOf(48, height/12) else 0
        val fits = mutableListOf(fit(0, 0))
        val evaluated=HashSet<Long>()
        evaluated+=0L
        fun evaluate(dx: Int,dy: Int) {
            val key=(dx.toLong() shl 32) or (dy.toLong() and 0xffffffffL)
            if (evaluated.add(key)) fits+=fit(dx,dy)
        }
        val stride=max(1,maxOf(radiusX,radiusY)/10)
        for (dy in -radiusY..radiusY step stride)
            for (dx in -radiusX..radiusX step stride) evaluate(dx,dy)
        // Refine several strongest spatially distinct neighborhoods; keep
        // the coarse competitors for the subsequent ambiguity check.
        if (stride>1) {
            val seeds=mutableListOf<Fit>()
            for (candidate in fits.sortedBy { it.error }) {
                if (seeds.none { abs(it.dx-candidate.dx)<=stride && abs(it.dy-candidate.dy)<=stride })
                    seeds+=candidate
                if (seeds.size>=8) break
            }
            for (seed in seeds)
                for (dy in max(-radiusY,seed.dy-stride)..minOf(radiusY,seed.dy+stride))
                    for (dx in max(-radiusX,seed.dx-stride)..minOf(radiusX,seed.dx+stride)) evaluate(dx,dy)
        }
        val best = fits.minWith(compareBy<Fit> { it.error }.thenBy { abs(it.dx)+abs(it.dy) })
        // A changed foreground can dominate the global edge error even when
        // the surrounding scene provides a reliable geometric anchor. In the
        // heatmap path only, accept a fixed global translation if textured
        // tiles independently agree across most of the view. Never relax the
        // strict visual-copy path or warp individual objects.
        fun distributedAgreement(dx: Int, dy: Int): Boolean {
            val left = max(0, -dx); val right = minOf(width, width - dx)
            val top = max(0, -dy); val bottom = minOf(height, height - dy)
            if ((right - left) * (bottom - top).toDouble() / n < .85) return false
            var accepted = 0
            val quadrants = mutableSetOf<Int>()
            val offsets = mutableListOf<Double>()
            for (ty in 0..3) for (tx in 0..3) {
                val x0 = left + (right-left)*tx/4; val x1 = left + (right-left)*(tx+1)/4
                val y0 = top + (bottom-top)*ty/4; val y1 = top + (bottom-top)*(ty+1)/4
                var count = 0
                var sa = 0.0; var sb = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0
                var colorError = 0.0
                for (y in y0 until y1 step step) {
                    check()
                    for (x in x0 until x1 step step) {
                        val i = y*width+x; val j = (y+dy)*width+x+dx
                        val u = al[i].toDouble(); val v = bl[j].toDouble()
                        sa += u; sb += v; aa += u*u; bb += v*v; ab += u*v; count++
                        val d = v-u
                        colorError += (abs(channel(b[j],16)-channel(a[i],16)-d) +
                            abs(channel(b[j],8)-channel(a[i],8)-d) +
                            abs(channel(b[j],0)-channel(a[i],0)-d))/3
                    }
                }
                if (count < 16) continue
                val va = aa-sa*sa/count; val vb = bb-sb*sb/count
                val covariance = ab-sa*sb/count
                val offset = (sb-sa)/count
                val residual = sqrt(max(0.0, (va+vb-2*covariance)/count))
                if (va/count >= 100 && vb/count >= 100 && covariance/sqrt(va*vb) >= .92 &&
                    residual <= 14 && abs(offset) <= 35 && colorError/count <= 10) {
                    accepted++; quadrants += (ty/2)*2+tx/2; offsets += offset
                }
            }
            if (accepted < 10 || quadrants.size < 3) return false
            val median = offsets.sorted()[offsets.size/2]
            return offsets.count { abs(it-median) <= 12 } >= 10
        }
        // Reject unrelated/flat/ambiguous registrations instead of coloring the whole photograph.
        val agreement = verifiedAlignment || registration && distributedAgreement(best.dx, best.dy)
        if (!verifiedAlignment && (best.texture < 3.0 || best.error > (if (registration) .35 else .75) && !agreement)) return null
        if ((best.dx != 0 || best.dy != 0) && fits.any {
                abs(it.dx-best.dx)+abs(it.dy-best.dy) > 2 && it.error <= best.error+0.035
            }) return null
        var left=max(0,-best.dx); var top=max(0,-best.dy)
        var right=minOf(width,width-best.dx); var bottom=minOf(height,height-best.dy)
        var overlap=(right-left).toDouble()*(bottom-top)/n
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
        if ((variance <= 0 || (sab-sa*sb/samples)/sqrt(variance) < (if (registration) .80 else .96)) &&
            !agreement) return null
        // An original pixel translation often becomes fractional after
        // bounded source decoding. A global subpixel refinement may remove
        // edge fringes, but cannot move an individual object. Refine only a
        // nonzero, already reliable integer fit; demand a robust improvement
        // before touching the raster. Strict-copy verification is unchanged.
        var actualB=b
        if (registration && (best.dx != 0 || best.dy != 0)) {
            val offset=((sb-sa)/samples).coerceIn(-40.0,40.0)
            fun interpolated(pixels: IntArray, x: Int, y: Int, fx: Double, fy: Double,
                             value: (Int)->Int): Double {
                val sx=(x+fx).coerceIn(0.0,width-1.0); val sy=(y+fy).coerceIn(0.0,height-1.0)
                val x0=sx.toInt(); val y0=sy.toInt()
                val x1=minOf(width-1,x0+1); val y1=minOf(height-1,y0+1)
                val xr=sx-x0; val yr=sy-y0
                val v0=value(pixels[y0*width+x0])*(1-xr)+value(pixels[y0*width+x1])*xr
                val v1=value(pixels[y1*width+x0])*(1-xr)+value(pixels[y1*width+x1])*xr
                return v0*(1-yr)+v1*yr
            }
            fun error(fx: Double, fy: Double): Double {
                var sum=0.0; var count=0
                for (y in top+1 until bottom-1 step step) {
                    check()
                    for (x in left+1 until right-1 step step) {
                        val value=interpolated(bl,x+best.dx,y+best.dy,fx,fy){ it }
                        sum+=abs(value-al[y*width+x]-offset).coerceAtMost(32.0)
                        count++
                    }
                }
                return if(count==0) Double.POSITIVE_INFINITY else sum/count
            }
            val baselineError=error(0.0,0.0)
            var fx=0.0; var fy=0.0; var minError=baselineError
            for (iy in -2..2) for (ix in -2..2) {
                if(ix==0 && iy==0) continue
                val x=ix*.25; val y=iy*.25
                val e=error(x,y)
                if(e<minError) { fx=x; fy=y; minError=e }
            }
            if (minError <= baselineError*.85 && baselineError-minError >= .75) {
                actualB=IntArray(n) { i ->
                    val x=i%width; val y=i/width
                    if(x==0) check()
                    fun adjusted(shift: Int) = interpolated(b,x,y,fx,fy){ channel(it,shift) }
                        .roundToInt().coerceIn(0,255)
                    (adjusted(24) shl 24) or (adjusted(16) shl 16) or (adjusted(8) shl 8) or adjusted(0)
                }
                bl=IntArray(n) { luma(actualB[it]) }; be=edges(bl)
                // Pixels with incomplete interpolation support stay clear.
                if(fx<0 && left+best.dx==0) left++
                if(fx>0 && right+best.dx==width) right--
                if(fy<0 && top+best.dy==0) top++
                if(fy>0 && bottom+best.dy==height) bottom--
                overlap=(right-left).toDouble()*(bottom-top)/n
                if(overlap<.85) return null
            }
        }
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
        // Exposure can change multiplicatively, not only add a uniform offset.
        // Estimate a single bounded achromatic gain from medians in luminance
        // bins of unsaturated corresponding pixels. A local object edit cannot
        // dominate the fit unless it occupies much of several tonal ranges.
        // Keep strict visual-copy verification on its existing residual path.
        var expected = a
        var expectedLuma = al
        var expectedEdges = ae
        var residualOffset = illumination
        if (registration) {
            val bins = Array(16) { ArrayList<Int>() }
            for (y in top until bottom step step) {
                check()
                for (x in left until right step step) {
                    val i=y*width+x; val j=(y+best.dy)*width+x+best.dx
                    if (channel(a[i],0) !in 8..245 || channel(a[i],8) !in 8..245 || channel(a[i],16) !in 8..245 ||
                        channel(actualB[j],0) !in 8..245 || channel(actualB[j],8) !in 8..245 || channel(actualB[j],16) !in 8..245) continue
                    // Store paired luminance, keeping the actual A level to
                    // avoid the midpoint bias of broad, sparsely filled bins.
                    bins[al[i]/16].add((al[i] shl 8) or bl[j])
                }
            }
            val points=bins.filter { it.size >= 12 }.map { bin ->
                val u=bin.map { it ushr 8 }.sorted()[bin.size/2]
                val delta=bin.map { (it and 255)-(it ushr 8) }.sorted()[bin.size/2]
                u.toDouble() to (u+delta).toDouble()
            }
            val slopes=points.flatMapIndexed { index, p ->
                points.drop(index+1).filter { it.first-p.first >= 48 }.map { q ->
                    (q.second-p.second)/(q.first-p.first)
                }
            }.sorted()
            if (points.size >= 4 && slopes.isNotEmpty()) {
                val gain=slopes[slopes.size/2]
                val offsets=points.map { (x,y) -> y-gain*x }.sorted()
                val offset=offsets[offsets.size/2]
                val oldError=points.sumOf { (x,y) -> abs(y-x-illumination) }
                val newError=points.sumOf { (x,y) -> abs(y-gain*x-offset) }
                if (gain in .8..1.25 && abs(gain-1.0)>=.025 && abs(offset)<=40 &&
                    newError + points.size < oldError*.8) {
                    expected=IntArray(n) { i ->
                        fun adjust(shift: Int) = (channel(a[i],shift)*gain+offset).roundToInt().coerceIn(0,255)
                        (a[i] and 0xff000000.toInt()) or (adjust(16) shl 16) or (adjust(8) shl 8) or adjust(0)
                    }
                    expectedLuma=IntArray(n) { luma(expected[it]) }
                    expectedEdges=edges(expectedLuma)
                    residualOffset=0
                }
            }
        }
        val raw=IntArray(n)
        var sum=0L
        for (y in top until bottom) {
            check()
            for (x in left until right) {
                val i=y*width+x; val j=(y+best.dy)*width+x+best.dx
                // JPEG chroma subsampling creates narrow colored fringes
                // at otherwise unchanged edges. Compare perceptual luminance
                // directly and local opponent-color averages independently.
                var red=0; var blue=0; var window=0
                for (yy in max(top,y-1)..minOf(bottom-1,y+1)) {
                    for (xx in max(left,x-1)..minOf(right-1,x+1)) {
                        val ai=yy*width+xx; val bi=(yy+best.dy)*width+xx+best.dx
                        red += (channel(actualB[bi],16)-bl[bi])-(channel(expected[ai],16)-expectedLuma[ai])
                        blue += (channel(actualB[bi],0)-bl[bi])-(channel(expected[ai],0)-expectedLuma[ai])
                        window++
                    }
                }
                val chroma=max(abs(red),abs(blue)).toDouble()/window
                val edge=abs(expectedEdges[i]-be[j])
                raw[i]=maxOf(abs(bl[j]-expectedLuma[i]-residualOffset), (chroma*0.8).roundToInt(),
                    abs(channel(a[i],24)-channel(actualB[j],24)), (edge*0.55).roundToInt())
                sum+=raw[i]
            }
        }
        val first=IntArray(n); val second=IntArray(n)
        var changed=0
        var strongPatch=false
        for (y in top until bottom) {
            check()
            for (x in left until right) {
                val i=y*width+x
                val v=raw[i]
                if (v < 15) continue // transparent noise floor
                var support=0; var strong=0
                for (yy in max(top,y-1)..minOf(bottom-1,y+1))
                    for (xx in max(left,x-1)..minOf(right-1,x+1)) {
                        val neighbor=raw[yy*width+xx]
                        if (neighbor>=15) support++
                        if (neighbor>=42) strong++
                    }
                if (strong >= 4) strongPatch=true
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
        return Result(first,second,overlap,changed.toDouble()/count,sum.toDouble()/count,strongPatch,median, agreement)
    }
}
