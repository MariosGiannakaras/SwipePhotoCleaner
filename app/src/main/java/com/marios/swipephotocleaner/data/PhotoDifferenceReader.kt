package com.marios.swipephotocleaner.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.marios.swipephotocleaner.core.PhotoDifference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class DifferenceRaster(val width: Int, val height: Int, val pixels: IntArray)
internal data class PairDifferences(val first: Bitmap, val second: Bitmap, val overlap: Double)

/** Read original, orientation-correct sRGB pixels at a bounded resolution. */
internal fun differenceRaster(context: Context, photo: GalleryPhoto, maxSide: Int): DifferenceRaster {
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri)) { decoder, info, _ ->
        val w = info.size.width; val h = info.size.height
        require(w > 0 && h > 0)
        val ratio = minOf(1.0, maxSide.toDouble() / maxOf(w,h))
        decoder.setTargetSize((w*ratio).roundToInt().coerceAtLeast(1), (h*ratio).roundToInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    return try {
        val w=image.width; val h=image.height
        require(w in 8..maxSide && h in 8..maxSide)
        DifferenceRaster(w,h,IntArray(w*h).also { image.getPixels(it,0,w,0,0,w,h) })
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

internal suspend fun readPairDifferences(context: Context, a: GalleryPhoto, b: GalleryPhoto,
                                         maxSide: Int): PairDifferences? = withContext(Dispatchers.IO) {
    val job=currentCoroutineContext()
    val catalog=MediaCatalog(context)
    if (!catalog.matchesCurrent(a) || !catalog.matchesCurrent(b)) return@withContext null
    val first=differenceRaster(context,a,maxSide)
    job.ensureActive()
    val second=differenceRaster(context,b,maxSide)
    val result=compareRasters(first,second,{ job.ensureActive() },true) ?: return@withContext null
    if (!catalog.matchesCurrent(a) || !catalog.matchesCurrent(b)) return@withContext null
    job.ensureActive()
    val secondMask = Bitmap.createBitmap(result.second,first.width,first.height,Bitmap.Config.ARGB_8888)
    val projected = Bitmap.createScaledBitmap(secondMask,second.width,second.height,false)
    if (projected !== secondMask) secondMask.recycle()
    PairDifferences(Bitmap.createBitmap(result.first,first.width,first.height,Bitmap.Config.ARGB_8888),
        projected,result.overlap)
}
