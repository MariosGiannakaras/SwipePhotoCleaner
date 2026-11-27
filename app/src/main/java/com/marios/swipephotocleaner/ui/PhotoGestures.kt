package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope

private enum class PhotoGesture { CANCEL, TAP, SWIPE, TRANSFORM, DELEGATE }

/** Keep pinch/pan/hold/taps and sorting in a single gesture arbitration path.
 * Once two fingers or zoom own the gesture it can never become classification.
 * Preview delegates fit-scale single-finger drags without consuming them. */
internal suspend fun PointerInputScope.detectPhotoGestures(
    canStart: () -> Boolean,
    isZoomed: () -> Boolean,
    delegateFitDrag: Boolean,
    onSwipeStart: () -> Unit = {},
    onSwipeMotion: (Offset) -> Unit = {},
    onSwipeRelease: () -> Unit = {},
    onSwipeCancel: () -> Unit = {},
    onSwipeInterrupted: () -> Unit = {},
    onTransform: (Offset, Float, Offset) -> Unit,
    onDoubleTap: (Offset) -> Unit,
    onHold: () -> Unit
) {
    var lastTapTime = Long.MIN_VALUE
    var lastTapPosition = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!canStart()) return@awaitEachGesture
        var action = PhotoGesture.CANCEL
        var first: PointerEvent? = null
        var completedTapTime = 0L
        var tapPosition = down.position
        val completed = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!canStart() || change.isConsumed) break
                if (event.changes.count { it.pressed } > 1) {
                    action = PhotoGesture.TRANSFORM
                    first = event
                    break
                }
                if (!change.pressed) {
                    if ((change.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                        action = PhotoGesture.TAP
                        completedTapTime = change.uptimeMillis
                        tapPosition = change.position
                        change.consume()
                    }
                    break
                }
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    action = when {
                        isZoomed() -> PhotoGesture.TRANSFORM
                        delegateFitDrag -> PhotoGesture.DELEGATE
                        else -> PhotoGesture.SWIPE
                    }
                    first = event
                    break
                }
                val final = awaitPointerEvent(PointerEventPass.Final)
                if (final.changes.any { it.id == down.id && it.isConsumed }) break
            }
            true
        } ?: false
        if (!completed) {
            lastTapTime = Long.MIN_VALUE
            if (canStart()) {
                onHold()
                // No classification/paging can follow a hold before all fingers lift.
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
            }
            return@awaitEachGesture
        }
        if (action == PhotoGesture.TAP) {
            val timeSince = if (lastTapTime == Long.MIN_VALUE) Long.MAX_VALUE else completedTapTime - lastTapTime
            if (timeSince in 40L..viewConfiguration.doubleTapTimeoutMillis &&
                (tapPosition - lastTapPosition).getDistance() <= 4f * viewConfiguration.touchSlop) {
                onDoubleTap(tapPosition)
                lastTapTime = Long.MIN_VALUE
            } else {
                lastTapTime = completedTapTime
                lastTapPosition = tapPosition
            }
            return@awaitEachGesture
        }
        lastTapTime = Long.MIN_VALUE
        if (action == PhotoGesture.CANCEL || action == PhotoGesture.DELEGATE) return@awaitEachGesture
        var event = first ?: return@awaitEachGesture
        var swipeActive = action == PhotoGesture.SWIPE
        var firstSwipeDelta = swipeActive
        var released = false
        if (swipeActive) onSwipeStart()
        try {
            while (canStart()) {
                if (event.changes.any { it.isConsumed }) break
                val pressed = event.changes.count { it.pressed }
                // Consume the event that completes this gesture too.
                if (pressed == 0) {
                    event.changes.forEach { it.consume() }
                    if (swipeActive) {
                        released = true
                        onSwipeRelease()
                    }
                    break
                }
                if (pressed > 1 && swipeActive) {
                    // Do not animate a swipe departure or decide when a second
                    // finger arrives. The entire remainder is transform-only.
                    swipeActive = false
                    onSwipeInterrupted()
                }
                if (swipeActive) {
                    val change = event.changes.firstOrNull { it.id == down.id && it.pressed }
                        ?: break
                    val delta = if (firstSwipeDelta) {
                        firstSwipeDelta = false
                        val total = change.position - down.position
                        val distance = total.getDistance()
                        if (distance > 0f) total * ((distance - viewConfiguration.touchSlop).coerceAtLeast(0f) / distance)
                        else Offset.Zero
                    } else change.position - change.previousPosition
                    onSwipeMotion(delta)
                } else {
                    val center = event.calculateCentroid(useCurrent = false)
                    if (center != Offset.Unspecified) onTransform(center, event.calculateZoom(), event.calculatePan())
                }
                event.changes.forEach { it.consume() }
                event = awaitPointerEvent(PointerEventPass.Initial)
            }
        } finally {
            if (swipeActive && !released) onSwipeCancel()
        }
    }
}

internal fun boundedPhotoPan(
    candidate: Offset, scale: Float, imageWidth: Int, imageHeight: Int,
    viewportWidth: Float, viewportHeight: Float
): Offset {
    if (scale <= 1f || imageWidth <= 0 || imageHeight <= 0 ||
        viewportWidth <= 0f || viewportHeight <= 0f) return Offset.Zero
    val fit = minOf(viewportWidth / imageWidth, viewportHeight / imageHeight)
    val x = ((imageWidth * fit * scale - viewportWidth) / 2f).coerceAtLeast(0f)
    val y = ((imageHeight * fit * scale - viewportHeight) / 2f).coerceAtLeast(0f)
    return Offset(candidate.x.coerceIn(-x, x), candidate.y.coerceIn(-y, y))
}

/** Scale around the gesture's focal point instead of jumping to image center. */
internal fun focalPan(previous: Offset, centroid: Offset, viewportCenter: Offset,
    ratio: Float, movement: Offset): Offset =
    previous * ratio + (centroid - viewportCenter) * (1f - ratio) + movement
