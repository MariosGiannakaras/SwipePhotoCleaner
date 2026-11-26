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
