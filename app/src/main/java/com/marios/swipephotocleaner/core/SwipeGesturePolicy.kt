package com.marios.swipephotocleaner.core

import kotlin.math.abs

enum class SwipeRelease { LEFT, RIGHT, NEXT, PREVIOUS, CANCEL }

/** Pure, pixel-based release classification; browsing never creates a decision. */
object SwipeGesturePolicy {
    fun classify(x: Float, y: Float, width: Float, height: Float): SwipeRelease {
        if (!x.isFinite() || !y.isFinite() || !width.isFinite() || !height.isFinite() ||
            width <= 0f || height <= 0f) return SwipeRelease.CANCEL
        return when {
            abs(x) > width * 0.22f && abs(x) > abs(y) ->
                if (x > 0f) SwipeRelease.RIGHT else SwipeRelease.LEFT
            abs(y) > height * 0.12f ->
                if (y < 0f) SwipeRelease.NEXT else SwipeRelease.PREVIOUS
            else -> SwipeRelease.CANCEL
        }
    }
}
