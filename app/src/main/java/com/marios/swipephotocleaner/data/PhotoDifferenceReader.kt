package com.marios.swipephotocleaner.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.marios.swipephotocleaner.core.PhotoDifference
import com.marios.swipephotocleaner.core.PhotoRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class DifferenceRaster(val width: Int, val height: Int, val pixels: IntArray,
                                     val sourceWidth: Int = width, val sourceHeight: Int = height)
internal data class PairDifferences(val first: Bitmap, val second: Bitmap, val overlap: Double)

/** Read original, orientation-correct sRGB pixels at a bounded resolution. */
internal fun differenceRaster(context: Context, photo: GalleryPhoto, maxSide: Int): DifferenceRaster {
    var sourceWidth=0; var sourceHeight=0
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri)) { decoder, info, _ ->
        val w = info.size.width; val h = info.size.height
        require(w > 0 && h > 0)
        sourceWidth=w; sourceHeight=h
        val ratio = minOf(1.0, maxSide.toDouble() / maxOf(w,h))
        decoder.setTargetSize((w*ratio).roundToInt().coerceAtLeast(1), (h*ratio).roundToInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    return try {
        val w=image.width; val h=image.height
        require(w in 8..maxSide && h in 8..maxSide)
        DifferenceRaster(w,h,IntArray(w*h).also { image.getPixels(it,0,w,0,0,w,h) },sourceWidth,sourceHeight)
    } finally { image.recycle() }
}

/** Only nearly identical orientations/aspects are comparable in this first
 * conservative registration path. No stretching heterogeneous crops. */
internal fun compareRasters(a: DifferenceRaster, b: DifferenceRaster, check: () -> Unit,
                            registration: Boolean): PhotoDifference.Result? {
    if (abs(a.width.toDouble()/a.height / (b.width.toDouble()/b.height)-1) > 0.015) return null
    val second = if (a.width == b.width && a.height == b.height) b.pixels else {
        val src=Bitmap.createBitmap(b.pixels,b.width,b.height,Bitmap.Config.ARGB_8888)
        val scaled=Bitmap.createScaledBitmap(src,a.width,a.height,true)
        try { IntArray(a.width*a.height).also { scaled.getPixels(it,0,a.width,0,0,a.width,a.height) } }
        finally { if (scaled !== src) scaled.recycle(); src.recycle() }
    }
    return PhotoDifference.compare(a.pixels,second,a.width,a.height,check,registration)
}

/** A lower-resolution verification path is only eligible for materially
 * resized copies, never for equal-resolution localized edits or screenshots. */
internal fun verifyVisualCopy(a: DifferenceRaster, b: DifferenceRaster, check: () -> Unit): Boolean {
    if (compareRasters(a,b,check,false)?.visuallyEquivalent == true) return true
    val sourceA=maxOf(a.sourceWidth,a.sourceHeight)
    val sourceB=maxOf(b.sourceWidth,b.sourceHeight)
    if (maxOf(sourceA,sourceB).toDouble()/minOf(sourceA,sourceB) < 1.25) return false
    fun coarse(r: DifferenceRaster): DifferenceRaster {
        val ratio=minOf(1.0,96.0/maxOf(r.width,r.height))
        val w=(r.width*ratio).roundToInt().coerceAtLeast(8)
        val h=(r.height*ratio).roundToInt().coerceAtLeast(8)
        val src=Bitmap.createBitmap(r.pixels,r.width,r.height,Bitmap.Config.ARGB_8888)
        val scaled=Bitmap.createScaledBitmap(src,w,h,true)
        return try { DifferenceRaster(w,h,IntArray(w*h).also { scaled.getPixels(it,0,w,0,0,w,h) }) }
        finally { if (scaled !== src) scaled.recycle(); src.recycle() }
    }
    return compareRasters(coarse(a),coarse(b),check,false)?.resizedCopyEquivalent == true
}

internal suspend fun readPairDifferences(context: Context, a: GalleryPhoto, b: GalleryPhoto,
                                         maxSide: Int): PairDifferences? = withContext(Dispatchers.IO) {
    val job=currentCoroutineContext()
    val catalog=MediaCatalog(context)
    if (!catalog.matchesCurrent(a) || !catalog.matchesCurrent(b)) return@withContext null
    val first=differenceRaster(context,a,maxSide)
    job.ensureActive()
    val second=differenceRaster(context,b,maxSide)
    val direct=compareRasters(first,second,{ job.ensureActive() },true)
    val geometry=if (direct == null)
        PhotoRegistration.compare(first.pixels,first.width,first.height,
            second.pixels,second.width,second.height) { job.ensureActive() }
    else null
    if (direct == null && geometry == null) return@withContext null
    if (!catalog.matchesCurrent(a) || !catalog.matchesCurrent(b)) return@withContext null
    job.ensureActive()
    if (geometry != null) {
        PairDifferences(Bitmap.createBitmap(geometry.first,first.width,first.height,Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(geometry.second,second.width,second.height,Bitmap.Config.ARGB_8888),
            geometry.overlap)
    } else {
        val result=requireNotNull(direct)
        val secondMask = Bitmap.createBitmap(result.second,first.width,first.height,Bitmap.Config.ARGB_8888)
        val projected = Bitmap.createScaledBitmap(secondMask,second.width,second.height,false)
        if (projected !== secondMask) secondMask.recycle()
        PairDifferences(Bitmap.createBitmap(result.first,first.width,first.height,Bitmap.Config.ARGB_8888),
            projected,result.overlap)
    }
}
