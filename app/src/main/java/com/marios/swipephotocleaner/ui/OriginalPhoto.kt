package com.marios.swipephotocleaner.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.PhotoDecodeGeometry
import com.marios.swipephotocleaner.core.PhotoDecodeRegion
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.isSvgMedia
import com.marios.swipephotocleaner.data.isSvgName
import com.marios.swipephotocleaner.data.readSvg
import kotlinx.coroutines.currentCoroutineContext
import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.mediaReadAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class OriginalFrame(
    val bitmap: Bitmap, val region: PhotoDecodeRegion,
    val sourceWidth: Int, val sourceHeight: Int
)
internal data class OriginalState(val frame: OriginalFrame? = null, val failed: Boolean = false)

// Limit active decodes across sorting, preview and both A/B images. Native decode
// may not be interruptible; cancellation prevents a stale frame being published
// and no queued job starts after cancelling its composition.
private val decodeSlots = Semaphore(2)

internal suspend fun decodeOriginal(
    resolver: ContentResolver, photo: GalleryPhoto, viewport: IntSize,
    zoom: Float, pan: Offset, detail: Boolean
): OriginalFrame? = withContext(Dispatchers.IO) {
    decodeSlots.withPermit {
        ensureActive()
        try {
            val check = currentCoroutineContext()
            fun vectorFrame(): OriginalFrame? {
                val doc = readSvg(resolver, photo.uri) { check.ensureActive() }
                val (sourceWidth, sourceHeight) = doc.logicalSize
                val request = PhotoDecodeGeometry.region(sourceWidth, sourceHeight,
                    viewport.width, viewport.height, zoom, pan.x, pan.y, detail) ?: return null
                val bitmap = doc.render(request.targetWidth, request.targetHeight, request)
                try {
                    check.ensureActive()
                    return OriginalFrame(bitmap, request, sourceWidth, sourceHeight)
                } catch (cancelled: CancellationException) {
                    bitmap.recycle()
                    throw cancelled
                }
            }
            if (isSvgName(photo.name)) return@withPermit vectorFrame()
            var region: PhotoDecodeRegion? = null
            var sourceWidth = 0
            var sourceHeight = 0
            val bitmap = try { ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo.uri)) { decoder, info, _ ->
                // ImageDecoder applies encoded orientation; geometry follows the oriented size.
                sourceWidth = info.size.width
                sourceHeight = info.size.height
                val request = requireNotNull(PhotoDecodeGeometry.region(sourceWidth, sourceHeight,
                    viewport.width, viewport.height, zoom, pan.x, pan.y, detail))
                region = request
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(request.targetWidth, request.targetHeight)
                decoder.setCrop(Rect(request.left, request.top, request.right, request.bottom))
            } } catch (failure: Exception) {
                if (failure is CancellationException || failure is SecurityException ||
                    !isSvgMedia(resolver, photo.uri, photo.name)) throw failure
                return@withPermit vectorFrame()
            }
            val request = requireNotNull(region)
            if (bitmap.width != request.width || bitmap.height != request.height ||
                bitmap.width.toLong() * bitmap.height > PhotoDecodeGeometry.MAX_OUTPUT_PIXELS) {
                bitmap.recycle()
                null
            } else {
                try {
                    ensureActive()
                    OriginalFrame(bitmap, request, sourceWidth, sourceHeight)
                } catch (cancelled: CancellationException) {
                    bitmap.recycle()
                    throw cancelled
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        catch (_: OutOfMemoryError) { null }
        catch (_: StackOverflowError) { null }
    }
}

@Composable
internal fun rememberOriginalFrame(
    photo: GalleryPhoto?,
    viewport: IntSize,
    zoom: Float = 1f,
    pan: Offset = Offset.Zero,
    detail: Boolean = false,
    retry: Int = 0
): OriginalState {
    val context = LocalContext.current
    return key(context, photo, viewport, detail, retry) {
        // Clear old data on a different media identity/viewport. In-gesture
        // requests can preserve the last aligned crop while the new one loads.
        val state by produceState(OriginalState(), zoom, pan) {
            if (photo == null || photo.kind != MediaKind.PHOTO || viewport.width <= 0 ||
                viewport.height <= 0 || (detail && zoom <= 1f)) {
                value = OriginalState()
                return@produceState
            }
            if (detail) delay(125)
            if (mediaReadAccess(context, photo.kind) == MediaAccess.DENIED) {
                value = OriginalState(failed = true)
                return@produceState
            }
            val frame = decodeOriginal(context.contentResolver, photo, viewport, zoom, pan, detail)
            value = if (mediaReadAccess(context, photo.kind) == MediaAccess.DENIED)
                OriginalState(failed = true) else OriginalState(frame, frame == null)
        }
        state
    }
}

/** Align the actual source region to the same viewport transform as the fit
 * image. Neither drawing nor holding B triggers file writes. */
@Composable
internal fun OriginalDetailOverlay(frame: OriginalFrame?, zoom: Float, pan: Offset, modifier: Modifier = Modifier) {
    if (frame == null || zoom <= 1f) return
    val image = remember(frame.bitmap) { frame.bitmap.asImageBitmap() }
    Canvas(modifier) {
        val fit = minOf(size.width / frame.sourceWidth, size.height / frame.sourceHeight) * zoom
        val w = frame.sourceWidth * fit
        val h = frame.sourceHeight * fit
        val x = (size.width - w) / 2f + pan.x
        val y = (size.height - h) / 2f + pan.y
        val r = frame.region
        val l = (x + w * r.left / r.targetWidth).roundToInt()
        val t = (y + h * r.top / r.targetHeight).roundToInt()
        val right = (x + w * r.right / r.targetWidth).roundToInt()
        val bottom = (y + h * r.bottom / r.targetHeight).roundToInt()
        if (right > l && bottom > t) drawImage(image, dstOffset = IntOffset(l, t),
            dstSize = IntSize(right - l, bottom - t), filterQuality = FilterQuality.Medium)
    }
}

@Composable
internal fun OriginalDecodeRetry(failed: Boolean, retry: () -> Unit, modifier: Modifier = Modifier) {
    // A thumbnail/base image may still be visible when the original/detail
    // fails. Keep the existing recovery action legible independently of it.
    if (failed) Row(modifier.background(Color(0xFF202124), RoundedCornerShape(6.dp))
        .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Original unavailable", color = Color.White)
        TextButton(onClick = retry) { Text("Retry", color = Color.White) }
    }
}
