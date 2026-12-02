package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.hypot

/**
 * Conservative fallback for quarter-turns and moderate rectangular crops.
 * It evaluates only global geometry (no local warps that could erase an
 * object change). Low-confidence/ambiguous pairs return null; pixels outside
 * the verified common view remain transparent in both source coordinates.
 */
object PhotoRegistration {
    private data class Rect(val x: Int, val y: Int, val w: Int, val h: Int)
    private data class Raster(val pixels: IntArray, val w: Int, val h: Int)
    internal data class Geometry(val first: IntArray, val second: IntArray, val overlap: Double,
                                 val sceneRegistered: Boolean = false)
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

    // Heatmap-only fallback for near-equal aspect consecutive camera frames.
    // Patch matches establish a single global similarity transform, never a
    // local warp. Mutual/unique matching, spatial consensus and ambiguity
    // rejection are separate from the residual/visual-copy thresholds.
    private data class Patch(val x: Int, val y: Int, val values: IntArray,
                             val mean: Double, val variance: Double)
    private data class Match(val x: Double, val y: Double, val u: Double, val v: Double)
    private data class Transform(val a: Double, val b: Double, val tx: Double, val ty: Double) {
        fun x(x: Double, y: Double) = a*x - b*y + tx
        fun y(x: Double, y: Double) = b*x + a*y + ty
        val scaleSquared: Double get() = a*a + b*b
    }
    private data class Consensus(val transform: Transform, val inliers: List<Match>, val error: Double)

    private fun luminance(p: Int) = (77*((p ushr 16) and 255) +
        150*((p ushr 8) and 255) + 29*(p and 255)) shr 8

    private fun patchAt(pixels: IntArray, w: Int, h: Int, x: Int, y: Int): Patch? {
        if (x !in 4 until w-4 || y !in 4 until h-4) return null
        val values = IntArray(25)
        var i=0; var sum=0.0; var square=0.0
        for (dy in -4..4 step 2) for (dx in -4..4 step 2) {
            val value=pixels[(y+dy)*w+x+dx]
            values[i++]=value; sum+=value; square+=value*value
        }
        val variance=(square-sum*sum/values.size)/values.size
        if (variance < 144) return null
        return Patch(x,y,values,sum/values.size,variance)
    }

    private fun patchScore(p: Patch, image: IntArray, w: Int, x: Int, y: Int): Double {
        var i=0; var sum=0.0; var square=0.0; var cross=0.0
        for (dy in -4..4 step 2) for (dx in -4..4 step 2) {
            val value=image[(y+dy)*w+x+dx]
            sum+=value; square+=value*value; cross+=p.values[i++]*value
        }
        val n=p.values.size
        val mean=sum/n; val variance=(square-sum*sum/n)/n
        if (variance < 100 || abs(mean-p.mean) > 40) return Double.NEGATIVE_INFINITY
        val covariance=cross/n-p.mean*mean
        val correlation=covariance/sqrt(p.variance*variance)
        val residual=sqrt(maxOf(0.0,p.variance+variance-2*covariance))
        if (correlation < .88 || residual > 19) return Double.NEGATIVE_INFINITY
        return correlation-residual*.007
    }

    private fun matchPatch(p: Patch, image: IntArray, w: Int, h: Int,
                           radiusX: Int, radiusY: Int, check: () -> Unit): Pair<Int,Int>? {
        val x0=maxOf(4,p.x-radiusX); val x1=minOf(w-5,p.x+radiusX)
        val y0=maxOf(4,p.y-radiusY); val y1=minOf(h-5,p.y+radiusY)
        if (x1<x0 || y1<y0) return null
        val width=x1-x0+1
        val scores=DoubleArray(width*(y1-y0+1)) { Double.NEGATIVE_INFINITY }
        var best=Double.NEGATIVE_INFINITY; var bx=x0; var by=y0
        for (y in y0..y1) {
            check()
            for (x in x0..x1) {
                val score=patchScore(p,image,w,x,y)
                scores[(y-y0)*width+x-x0]=score
                if (score>best) { best=score; bx=x; by=y }
            }
        }
        if (!best.isFinite()) return null
        // Adjacent subpixel solutions are not distinct competitors. A remote
        // equally good patch would make the anchor unsafe to use.
        var rival=Double.NEGATIVE_INFINITY
        for (y in y0..y1) for (x in x0..x1) {
            if (abs(x-bx)+abs(y-by)>3)
                rival=maxOf(rival,scores[(y-y0)*width+x-x0])
        }
        if (rival.isFinite() && best-rival < .045) return null
        return bx to by
    }

    private fun sceneMatches(a: IntArray, b: IntArray, w: Int, h: Int,
                             check: () -> Unit): List<Match> {
        val out=mutableListOf<Match>()
        val rx=(w*.115).roundToInt().coerceIn(3,24)
        val ry=(h*.115).roundToInt().coerceIn(3,24)
        // One independent anchor per grid cell; try up to three strong
        // neighborhoods so a changed foreground does not monopolize a cell.
        for (gy in 0..5) for (gx in 0..5) {
            check()
            val candidates=mutableListOf<Patch>()
            val x0=maxOf(4,gx*w/6); val x1=minOf(w-4,(gx+1)*w/6)
            val y0=maxOf(4,gy*h/6); val y1=minOf(h-4,(gy+1)*h/6)
            for (y in y0 until y1 step 3) for (x in x0 until x1 step 3)
                patchAt(a,w,h,x,y)?.let { candidates+=it }
            val seeds=mutableListOf<Patch>()
            for (p in candidates.sortedByDescending { it.variance }) {
                if (seeds.none { abs(it.x-p.x)+abs(it.y-p.y)<7 }) seeds+=p
                if (seeds.size==3) break
            }
            for (p in seeds) {
                val (u,v)=matchPatch(p,b,w,h,rx,ry,check) ?: continue
                val q=patchAt(b,w,h,u,v) ?: continue
                val (x,y)=matchPatch(q,a,w,h,rx,ry,check) ?: continue
                if (hypot((x-p.x).toDouble(),(y-p.y).toDouble())>1.5) continue
                out+=Match(p.x.toDouble(),p.y.toDouble(),u.toDouble(),v.toDouble())
                break
            }
        }
        return out
    }

    private fun fitTransform(matches: List<Match>): Transform? {
        if (matches.size<2) return null
        val x=matches.map { it.x }.average(); val y=matches.map { it.y }.average()
        val u=matches.map { it.u }.average(); val v=matches.map { it.v }.average()
        var norm=0.0; var same=0.0; var cross=0.0
        for (m in matches) {
            val dx=m.x-x; val dy=m.y-y; val du=m.u-u; val dv=m.v-v
            norm+=dx*dx+dy*dy; same+=dx*du+dy*dv; cross+=dx*dv-dy*du
        }
        if (norm<=1.0) return null
        val a=same/norm; val b=cross/norm
        return Transform(a,b,u-a*x+b*y,v-b*x-a*y)
    }

    private fun plausible(t: Transform, w: Int, h: Int): Boolean {
        val cx=(w-1)/2.0; val cy=(h-1)/2.0
        return t.a>0 && t.scaleSquared in (.94*.94)..(1.06*1.06) && abs(t.b)<=.065 &&
            abs(t.x(cx,cy)-cx)<=w*.10 && abs(t.y(cx,cy)-cy)<=h*.10
    }

    private fun consensus(t: Transform, matches: List<Match>, w: Int, h: Int): Consensus? {
        if (!plausible(t,w,h)) return null
        val inliers=matches.filter { hypot(t.x(it.x,it.y)-it.u,t.y(it.x,it.y)-it.v)<=1.8 }
        if (inliers.size<6 || inliers.size*100 < matches.size*55) return null
        val quadrants=inliers.map { (if (it.x>=w/2.0) 1 else 0)+(if (it.y>=h/2.0) 2 else 0) }.toSet()
        if (quadrants.size<3 || inliers.maxOf { it.x }-inliers.minOf { it.x }<w*.35 ||
            inliers.maxOf { it.y }-inliers.minOf { it.y }<h*.35) return null
        return Consensus(t,inliers,inliers.map { hypot(t.x(it.x,it.y)-it.u,t.y(it.x,it.y)-it.v) }.average())
    }

    private fun robustTransform(a: IntArray, b: IntArray, w: Int, h: Int,
                                check: () -> Unit): Transform? {
        val matches=sceneMatches(a,b,w,h,check)
        if (matches.size<6) return null
        val candidates=mutableListOf<Consensus>()
        for (i in matches.indices) for (j in i+1 until matches.size) {
            check()
            val p=matches[i]; val q=matches[j]
            if (hypot(p.x-q.x,p.y-q.y)<minOf(w,h)*.24) continue
            val t=fitTransform(listOf(p,q)) ?: continue
            consensus(t,matches,w,h)?.let { candidates+=it }
        }
        val best=candidates.minWithOrNull(compareByDescending<Consensus> { it.inliers.size }
            .thenBy { it.error }) ?: return null
        val refined=fitTransform(best.inliers)?.let { consensus(it,matches,w,h) }?.takeIf { it.inliers.size>=best.inliers.size } ?: best
        if (candidates.any { other ->
            other.inliers.size>=refined.inliers.size-1 && other.error<=refined.error+.35 &&
                listOf(0.0 to 0.0,(w-1).toDouble() to (h-1).toDouble(),
                    0.0 to (h-1).toDouble(),(w-1).toDouble() to 0.0).any { (x,y) ->
                    hypot(other.transform.x(x,y)-refined.transform.x(x,y),
                        other.transform.y(x,y)-refined.transform.y(x,y))>3.5
                }
        }) return null

        // Refine only around the independently supported global fit. The
        // bounded robust cost uses the anchor neighborhoods, not changed areas.
        fun interpolated(x: Double,y: Double): Double? {
            if (x<0 || y<0 || x>w-1 || y>h-1) return null
            val ix=floor(x).toInt(); val iy=floor(y).toInt()
            val ix1=minOf(w-1,ix+1); val iy1=minOf(h-1,iy+1)
            val fx=x-ix; val fy=y-iy
            return (b[iy*w+ix]*(1-fx)+b[iy*w+ix1]*fx)*(1-fy)+
                (b[iy1*w+ix]*(1-fx)+b[iy1*w+ix1]*fx)*fy
        }
        fun loss(t: Transform): Double {
            if (!plausible(t,w,h)) return Double.POSITIVE_INFINITY
            var total=0.0
            for (m in refined.inliers) {
                check()
                var n=0; var sum=0.0; var square=0.0
                for (dy in -4..4 step 2) for (dx in -4..4 step 2) {
                    val x=m.x+dx; val y=m.y+dy
                    val value=interpolated(t.x(x,y),t.y(x,y)) ?: return Double.POSITIVE_INFINITY
                    val delta=value-a[y.toInt()*w+x.toInt()]
                    sum+=delta; square+=delta*delta; n++
                }
                total+=sqrt(maxOf(0.0,(square-sum*sum/n)/n)).coerceAtMost(32.0)
            }
            return total/refined.inliers.size
        }
        var t=refined.transform
        var cost=loss(t)
        val cx=(w-1)/2.0; val cy=(h-1)/2.0
        for (step in listOf(.6,.3,.15)) for (parameter in 0..3) {
            for (sign in listOf(-1.0,1.0)) {
                val d=step*sign; val small=d/maxOf(w,h)
                val trial=when (parameter) {
                    0 -> t.copy(tx=t.tx+d)
                    1 -> t.copy(ty=t.ty+d)
                    2 -> t.copy(a=t.a+small,tx=t.tx-small*cx,ty=t.ty-small*cy)
                    else -> t.copy(b=t.b+small,tx=t.tx+small*cy,ty=t.ty-small*cx)
                }
                if (consensus(trial,matches,w,h)==null) continue
                val e=loss(trial)
                if (e<cost) { t=trial; cost=e }
            }
        }
        val finalConsensus=consensus(t,matches,w,h) ?: return null
        // Sparse support needs much stronger photometric evidence than broad
        // consensus. Shared low-texture borders must not register unrelated scenes.
        val maxCost=if (finalConsensus.inliers.size>=10) 17.0 else 10.0
        return t.takeIf { cost<=maxCost }
    }

    private fun supportedRectangle(w: Int,h: Int,valid: (Int,Int)->Boolean,check: ()->Unit): Rect {
        // Largest axis-aligned rectangle inside the common bilinear support.
        // Never paint a clamped, manufactured border as a real change.
        val heights=IntArray(w); val stack=IntArray(w)
        var result=Rect(0,0,0,0)
        for (y in 0 until h) {
            check()
            for (x in 0 until w) heights[x]=if (valid(x,y)) heights[x]+1 else 0
            var top=-1
            for (x in 0..w) {
                val height=if (x==w) 0 else heights[x]
                while (top>=0 && heights[stack[top]]>height) {
                    val hh=heights[stack[top--]]
                    val left=if (top>=0) stack[top]+1 else 0
                    val ww=x-left
                    if (ww*hh>result.w*result.h) result=Rect(left,y+1-hh,ww,hh)
                }
                if (x<w) stack[++top]=x
            }
        }
        return result
    }

    private fun bilinear(r: Raster,x: Double,y: Double): Int {
        val x0=floor(x).toInt().coerceIn(0,r.w-1); val y0=floor(y).toInt().coerceIn(0,r.h-1)
        val x1=minOf(x0+1,r.w-1); val y1=minOf(y0+1,r.h-1)
        val fx=(x-x0).coerceIn(0.0,1.0); val fy=(y-y0).coerceIn(0.0,1.0)
        fun channel(shift: Int): Int {
            val tl=(r.pixels[y0*r.w+x0] ushr shift) and 255
            val tr=(r.pixels[y0*r.w+x1] ushr shift) and 255
            val bl=(r.pixels[y1*r.w+x0] ushr shift) and 255
            val br=(r.pixels[y1*r.w+x1] ushr shift) and 255
            return (((tl*(1-fx)+tr*fx)*(1-fy)+(bl*(1-fx)+br*fx)*fy).roundToInt()).coerceIn(0,255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun compareScene(a: Raster,b: Raster,check: ()->Unit): Geometry? {
        if (abs(a.w.toDouble()/a.h/(b.w.toDouble()/b.h)-1)>.025) return null
        val ratio=minOf(1.0,192.0/maxOf(a.w,a.h))
        val w=(a.w*ratio).roundToInt(); val h=(a.h*ratio).roundToInt()
        if (w<40 || h<40) return null
        val al=resample(a,full(a),w,h,check).map(::luminance).toIntArray()
        val bl=resample(b,full(b),w,h,check).map(::luminance).toIntArray()
        val t=robustTransform(al,bl,w,h,check) ?: return null
        fun cx(x:Int)=(x+.5)*w/a.w-.5
        fun cy(y:Int)=(y+.5)*h/a.h-.5
        fun bx(x:Int,y:Int)=(t.x(cx(x),cy(y))+.5)*b.w/w-.5
        fun by(x:Int,y:Int)=(t.y(cx(x),cy(y))+.5)*b.h/h-.5
        val rect=supportedRectangle(a.w,a.h,{ x,y ->
            bx(x,y) in 0.0..(b.w-1.0) && by(x,y) in 0.0..(b.h-1.0)
        },check)
        val overlap=minOf(area(rect,a),area(rect,a)*t.scaleSquared)
        if (rect.w<8 || rect.h<8 || overlap<.75) return null
        val aa=IntArray(rect.w*rect.h); val bb=IntArray(aa.size)
        for (y in 0 until rect.h) {
            check()
            for (x in 0 until rect.w) {
                val u=x+rect.x; val v=y+rect.y; val i=y*rect.w+x
                aa[i]=a.pixels[v*a.w+u]; bb[i]=bilinear(b,bx(u,v),by(u,v))
            }
        }
        val result=PhotoDifference.compareVerifiedAlignment(aa,bb,rect.w,rect.h,check) ?: return null
        if (result.changedFraction>.50) return null
        val firstMask=IntArray(a.w*a.h)
        for (y in 0 until rect.h) {
            check()
            result.first.copyInto(firstMask,(rect.y+y)*a.w+rect.x,y*rect.w,(y+1)*rect.w)
        }
        val secondMask=IntArray(b.w*b.h)
        for (y in 0 until b.h) {
            check()
            for (x in 0 until b.w) {
                val u=(x+.5)*w/b.w-.5-t.tx; val v=(y+.5)*h/b.h-.5-t.ty
                val ax=((t.a*u+t.b*v)/t.scaleSquared+.5)*a.w/w-.5
                val ay=((-t.b*u+t.a*v)/t.scaleSquared+.5)*a.h/h-.5
                val sx=ax.roundToInt()-rect.x; val sy=ay.roundToInt()-rect.y
                if (sx in 0 until rect.w && sy in 0 until rect.h)
                    secondMask[y*b.w+x]=result.second[sy*rect.w+sx]
            }
        }
        return Geometry(firstMask,secondMask,overlap,sceneRegistered=true)
    }

    internal fun compare(first: IntArray, aw: Int, ah: Int, second: IntArray, bw: Int, bh: Int,
                         check: () -> Unit = {}): Geometry? {
        require(aw in 8..768 && ah in 8..768 && bw in 8..768 && bh in 8..768)
        require(first.size == aw*ah && second.size == bw*bh)
        val a=Raster(first,aw,ah); val originalB=Raster(second,bw,bh)
        compareScene(a,originalB,check)?.let { return it }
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
