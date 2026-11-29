package com.marios.swipephotocleaner.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/** A bounded output crop in the oriented, scaled source coordinate system.
 * Target dimensions describe the original's geometry, not a full bitmap allocation.
 * Never enlarge the source merely to meet a viewport request. */
data class PhotoDecodeRegion(
    val targetWidth: Int, val targetHeight: Int,
    val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    val width get() = right - left
    val height get() = bottom - top
}

object PhotoDecodeGeometry {
    const val MAX_OUTPUT_PIXELS = 4_194_304L
    private const val MAX_TARGET_SIDE = 16_384
    private const val MAX_TARGET_PIXELS = 64_000_000.0

    /** pan is measured in viewport pixels, relative to its center.
     * A small overscan reduces re-decodes during adjacent detail panning. */
    fun region(
        sourceWidth: Int, sourceHeight: Int, viewportWidth: Int, viewportHeight: Int,
        zoom: Float, panX: Float, panY: Float, detail: Boolean
    ): PhotoDecodeRegion? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0 ||
            !zoom.isFinite() || zoom !in 1f..5f || !panX.isFinite() || !panY.isFinite()) return null
        val sw = sourceWidth.toDouble()
        val sh = sourceHeight.toDouble()
        val vw = viewportWidth.toDouble()
        val vh = viewportHeight.toDouble()
        val fit = min(vw / sw, vh / sh)
        val displayScale = fit * zoom
        var scale = minOf(1.0, if (detail) displayScale else fit,
            MAX_TARGET_SIDE / maxOf(sw, sh), sqrt(MAX_TARGET_PIXELS / (sw * sh)))
        if (!detail) scale = min(scale, sqrt(MAX_OUTPUT_PIXELS / (sw * sh)))
        val displayWidth = sw * displayScale
        val displayHeight = sh * displayScale
        val originX = (vw - displayWidth) / 2 + panX
        val originY = (vh - displayHeight) / 2 + panY
        val margin = if (detail) min(vw, vh) * .12 else 0.0
        val x0 = if (detail) ((-margin - originX) / displayWidth).coerceIn(0.0, 1.0) else 0.0
        val x1 = if (detail) ((vw + margin - originX) / displayWidth).coerceIn(0.0, 1.0) else 1.0
        val y0 = if (detail) ((-margin - originY) / displayHeight).coerceIn(0.0, 1.0) else 0.0
        val y1 = if (detail) ((vh + margin - originY) / displayHeight).coerceIn(0.0, 1.0) else 1.0
        if (x1 <= x0 || y1 <= y0) return null
        if (detail) scale = min(scale, sqrt((MAX_OUTPUT_PIXELS - 16384) / (sw * sh * (x1 - x0) * (y1 - y0))))
        // A second bound after integer rounding handles very narrow panoramas.
        repeat(6) {
            val w = floor(sw * scale).toInt().coerceAtLeast(1)
            val h = floor(sh * scale).toInt().coerceAtLeast(1)
            val l = floor(x0 * w).toInt().coerceIn(0, w - 1)
            val t = floor(y0 * h).toInt().coerceIn(0, h - 1)
            val r = ceil(x1 * w).toInt().coerceIn(l + 1, w)
            val b = ceil(y1 * h).toInt().coerceIn(t + 1, h)
            val pixels = (r - l).toLong() * (b - t)
            if (pixels <= MAX_OUTPUT_PIXELS) return PhotoDecodeRegion(w, h, l, t, r, b)
            scale *= sqrt(MAX_OUTPUT_PIXELS.toDouble() / pixels) * .98
        }
        return null
    }
}
