package com.marios.swipephotocleaner.core

import kotlin.math.abs
import kotlin.math.min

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

/** Visual-only progress. A held drag stays legible even near the viewport edge;
 * the accepted outgoing card fades the indicator toward the end of its exit.
 * Never use this value as a classification threshold. */
fun swipeChoiceOpacity(offsetX: Float, width: Float, departing: Boolean): Float {
    if (!offsetX.isFinite() || !width.isFinite() || width <= 0f) return 0f
    val distance = abs(offsetX)
    val neutral = maxOf(12f, width * .035f)
    val reveal = ((distance - neutral) / (width * .10f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val exit = if (departing) ((1f - distance / width) / .24f).coerceIn(0f, 1f) else 1f
    return reveal * exit
}
