package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

enum class SwipeRelease { LEFT, RIGHT, NEXT, PREVIOUS, CANCEL }
enum class SwipeAxis { HORIZONTAL, VERTICAL }

/** Classify in a stationary viewport. Ambiguous or changed-axis gestures never queue a decision. */
object SwipeGesturePolicy {
    fun axis(x: Float, y: Float, width: Float, height: Float): SwipeAxis? {
        if (!valid(x, y, width, height)) return null
        val dx = abs(x)
        val dy = abs(y)
        if (maxOf(dx, dy) < min(width, height) * 0.035f) return null
        return when {
            dx > dy * 1.15f -> SwipeAxis.HORIZONTAL
            dy > dx * 1.15f -> SwipeAxis.VERTICAL
            else -> null
        }
    }

    fun classify(
        x: Float, y: Float, width: Float, height: Float,
        lockedAxis: SwipeAxis? = axis(x, y, width, height)
    ): SwipeRelease {
        if (!valid(x, y, width, height)) return SwipeRelease.CANCEL
        // Require the release to agree with the gesture's original axis.
        if (lockedAxis == null || lockedAxis != axis(x, y, width, height)) return SwipeRelease.CANCEL
        return when (lockedAxis) {
            SwipeAxis.HORIZONTAL -> if (abs(x) > width * 0.22f) {
                if (x > 0f) SwipeRelease.RIGHT else SwipeRelease.LEFT
            } else SwipeRelease.CANCEL
            // Bound the vertical distance by width on tall, narrow phones.
            SwipeAxis.VERTICAL -> if (abs(y) > min(height * 0.12f, width * 0.18f)) {
                if (y < 0f) SwipeRelease.NEXT else SwipeRelease.PREVIOUS
            } else SwipeRelease.CANCEL
        }
    }

    private fun valid(x: Float, y: Float, width: Float, height: Float) =
        x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() &&
            width > 0f && height > 0f
}

/** Visual-only reveal and neutral return; the accepted card carries its label offscreen.
 * Never use this value as a classification threshold. */
fun swipeChoiceOpacity(offsetX: Float, width: Float): Float {
    if (!offsetX.isFinite() || !width.isFinite() || width <= 0f) return 0f
    val distance = abs(offsetX)
    val neutral = maxOf(12f, width * .035f)
    return ((distance - neutral) / (width * .10f).coerceAtLeast(1f)).coerceIn(0f, 1f)
}

const val SWIPE_CARD_MAX_TILT_DEGREES = 11f

/** With center-pivot rotation, even the furthest rotated corner must leave the
 * stationary viewport before replacing the outgoing card. */
fun swipeCardExitDistance(width: Float, height: Float): Float {
    if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return 0f
    val overhang = height * 0.5f * sin(SWIPE_CARD_MAX_TILT_DEGREES * Math.PI / 180.0).toFloat()
    return width + overhang + 1f
}

/** Presentation only: fade the whole accepted card together with its travel;
 * the uncommitted drag always retains full opacity. */
internal const val SWIPE_RELEASE_MS = 300

// Keep release travel continuous and monotonic. A held drag starts promptly;
// a same-direction flick carries bounded momentum without changing classification.
internal fun swipeReleaseSlope(start: Float, end: Float, velocityPxPerSecond: Float): Float {
    val distance = end - start
    if (!distance.isFinite() || abs(distance) < 1f || !velocityPxPerSecond.isFinite()) return .8f
    val aligned = velocityPxPerSecond / distance * (SWIPE_RELEASE_MS / 1000f)
    return aligned.coerceIn(.8f, 1.35f)
}

internal fun swipeReleaseTravel(progress: Float, initialSlope: Float = .8f): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val slope = if (initialSlope.isFinite()) initialSlope.coerceIn(.8f, 1.35f) else .8f
    return p * (1f + (slope - 1f) * (1f - p))
}

internal fun swipeDepartureOpacity(progress: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    // Keep the image legible rather than revealing a second image too early.
    return (1f - p * (.55f + .45f * p)).coerceIn(0f, 1f)
}

/** A static low-resolution decorative blur over the exact sharp neighbor.
 * Animate only its alpha, not the radius or allocation on each drag frame. */
internal const val SWIPE_NEXT_BLUR_DP = 6f
internal const val SWIPE_NEXT_DEFOCUS_MAX_ALPHA = .52f

/** Physical fitted image bounds, matching the centered ContentScale.Fit canvas.
 * Letterbox pixels are neutral and never part of the directional gradient. */
internal data class SwipeImageBounds(val left: Float, val top: Float, val width: Float, val height: Float)
internal fun swipeImageBounds(viewWidth: Float, viewHeight: Float, imageWidth: Int, imageHeight: Int): SwipeImageBounds? {
    if (!viewWidth.isFinite() || !viewHeight.isFinite() || viewWidth <= 0f || viewHeight <= 0f ||
        imageWidth <= 0 || imageHeight <= 0) return null
    val fit = min(viewWidth / imageWidth, viewHeight / imageHeight)
    val width = imageWidth * fit
    val height = imageHeight * fit
    return SwipeImageBounds((viewWidth - width) / 2f, (viewHeight - height) / 2f, width, height)
}

// Bound the decorative effect's raster by the physical blur radius. At
// small radii retain finer sampling; at a fully accepted swipe the radius
// safely allows a quarter-size plane (1/16 pixels). The exact sharp image
// is always drawn separately. Rounded-up extents keep tiny/odd sizes valid.
internal fun swipeDefocusRasterExtent(extent: Int, radiusPx: Float): Int {
    if (extent <= 0) return 0
    val divisor = when {
        !radiusPx.isFinite() || radiusPx < 3f -> 1
        radiusPx < 6f -> 2
        else -> 4
    }
    return extent / divisor + if (extent % divisor == 0) 0 else 1
}

internal fun swipeDefocusRasterRadius(radius: Float, extent: Int): Float =
    if (!radius.isFinite() || radius <= 0f || extent <= 0) 0f
    else radius * swipeDefocusRasterExtent(extent, radius).toFloat() / extent
internal fun swipeNeighborDefocus(offsetX: Float, width: Float): Float =
    if (!offsetX.isFinite() || !width.isFinite() || width <= 0f) 0f
    else SWIPE_NEXT_DEFOCUS_MAX_ALPHA * swipeChoiceOpacity(offsetX, width)

/** Blend a single bounded defocused layer back onto the sharp decoded image.
 * The release must not rebuild its GPU blur effect on every frame. */
internal fun swipeReleaseDefocusOpacity(progress: Float): Float =
    if (!progress.isFinite()) 0f else 1f - progress.coerceIn(0f, 1f)
