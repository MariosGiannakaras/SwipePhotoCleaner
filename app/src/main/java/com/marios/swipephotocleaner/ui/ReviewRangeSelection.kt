package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Keep the established phone grid; use more stable-sized cells on large windows. */
internal fun reviewGridColumnCount(widthDp: Int): Int =
    if (widthDp < 600) 3 else (widthDp / 145).coerceIn(4, 8)

/** Drag rebases on the selection at hold start, so reversing never toggles twice. */
internal fun reviewRangeSelection(
    order: List<String>,
    eligible: Set<String>,
    initial: Set<String>,
    anchor: Int,
    target: Int,
    selecting: Boolean
): Set<String> {
    if (anchor !in order.indices || target !in order.indices) return initial.intersect(eligible)
    val range = order.subList(minOf(anchor, target), maxOf(anchor, target) + 1).filter { it in eligible }
    return (if (selecting) initial + range else initial - range.toSet()).intersect(eligible)
}

private fun LazyGridState.indexAt(point: Offset, nearest: Boolean): Int? {
    val items = layoutInfo.visibleItemsInfo
    val hit = items.firstOrNull {
        point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
            point.y >= it.offset.y && point.y < it.offset.y + it.size.height
    }
    if (hit != null) return hit.index
    if (!nearest) return null
    return items.minByOrNull {
        val x = point.x - (it.offset.x + it.size.width / 2f)
        val y = point.y - (it.offset.y + it.size.height / 2f)
        x * x + y * y
    }?.index
}

/**
 * Own tap and long-press range on the fixed grid viewport. Until a hold wins,
 * never consume a scrolling gesture; after it wins, consume drag events at
 * Initial pass before LazyGrid can scroll. Accessibility actions are on tiles.
 */
@Composable
internal fun Modifier.reviewGridGestures(
    grid: LazyGridState,
    order: List<String>,
    eligible: Set<String>,
    selected: Set<String>,
    onTap: (String) -> Unit,
    onIneligible: (String) -> Unit,
    onSelection: (Set<String>) -> Unit,
    onPressed: (String?) -> Unit = {}
): Modifier {
    val latestSelected by rememberUpdatedState(selected)
    val latestTap by rememberUpdatedState(onTap)
    val latestIneligible by rememberUpdatedState(onIneligible)
    val latestSelection by rememberUpdatedState(onSelection)
    val latestPressed by rememberUpdatedState(onPressed)
    val haptics = LocalHapticFeedback.current
    var active by remember(order, eligible) { mutableStateOf(false) }
    var anchor by remember(order, eligible) { mutableIntStateOf(-1) }
    var initial by remember(order, eligible) { mutableStateOf(emptySet<String>()) }
    var selecting by remember(order, eligible) { mutableStateOf(true) }
    var point by remember(order, eligible) { mutableStateOf(Offset.Zero) }
    var applied by remember(order, eligible) { mutableStateOf<Set<String>?>(null) }

    fun applyAt(position: Offset) {
        val index = grid.indexAt(position, nearest = true) ?: return
        val next = reviewRangeSelection(order, eligible, initial, anchor, index, selecting)
        if (next != applied) {
            applied = next
            latestSelection(next)
        }
    }
    val edge = with(LocalDensity.current) { 52.dp.toPx() }
    LaunchedEffect(active, order, eligible) {
        while (active) {
            delay(16)
            val layout = grid.layoutInfo
            val top = layout.viewportStartOffset + edge
            val bottom = layout.viewportEndOffset - edge
            val delta = when {
                point.y < top -> -((top - point.y) / edge * 16f).coerceAtMost(28f)
                point.y > bottom -> ((point.y - bottom) / edge * 16f).coerceAtMost(28f)
                else -> 0f
            }
            if (delta != 0f && grid.scrollBy(delta) != 0f) applyAt(point)
        }
    }

    return pointerInput(grid, order, eligible) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val start = grid.indexAt(down.position, nearest = false) ?: return@awaitEachGesture
            if (start !in order.indices) return@awaitEachGesture
            val uri = order[start]
            latestPressed(uri)
            try {
                var tap = false
                // AwaitPointerEventScope timeout uses pointer-event time and keeps
                // the gesture cancellable by a normal vertical scroll.
                val completed = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.count { it.pressed } > 1 || change.isConsumed ||
                            (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        if (!change.pressed) {
                            tap = true
                            change.consume()
                            break
                        }
                        val final = awaitPointerEvent(PointerEventPass.Final)
                        if (final.changes.any { it.id == down.id && it.isConsumed }) break
                    }
                    true
                } ?: false
                if (completed) {
                    if (tap) latestTap(uri)
                    return@awaitEachGesture
                }
                latestPressed(null)
                if (uri !in eligible) {
                    latestIneligible(uri)
                    return@awaitEachGesture
                }
                anchor = start
                initial = latestSelected.intersect(eligible)
                selecting = uri !in initial
                point = down.position
                applied = null
                active = true
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                // Select the held tile immediately, independent of the grid's
                // layout adjustment when the selection toolbar becomes visible.
                val held = reviewRangeSelection(order, eligible, initial, anchor, anchor, selecting)
                applied = held
                latestSelection(held)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed || event.changes.count { it.pressed } > 1) break
                        if (change.position != change.previousPosition) {
                            point = change.position
                            applyAt(point)
                        }
                    }
                } finally {
                    active = false
                    anchor = -1
                    applied = null
                }
            } finally { latestPressed(null) }
        }
    }
}
