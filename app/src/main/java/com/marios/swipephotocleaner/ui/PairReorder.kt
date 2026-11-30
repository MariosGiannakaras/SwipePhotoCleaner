package com.marios.swipephotocleaner.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.FolderPair
import kotlin.math.abs

@Composable
internal fun rememberPairReorder(
    pairs: List<FolderPair>,
    list: LazyListState,
    onReorder: (List<Long>, (Boolean) -> Unit) -> Unit
): PairReorderState {
    val state = remember(list) { PairReorderState(list, pairs, onReorder) }
    SideEffect { state.update(pairs, onReorder) }
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 18.dp.toPx() }
    LaunchedEffect(state.dragId) {
        var lastFrame = 0L
        while (state.dragId != null) {
            val frame = withFrameNanos { it }
            val factor = if (lastFrame == 0L) 1f else
                ((frame - lastFrame) / 16_666_667f).coerceIn(0.25f, 2f)
            lastFrame = frame
            state.advanceFrame(edge, maxStep * factor)
        }
    }
    val settlement = state.settlement
    LaunchedEffect(settlement) {
        if (settlement != null) state.settle(settlement)
    }
    return state
}

/**
 * A single, fixed viewport owns the gesture. Insertion/recycling of keyed
 * cards cannot cancel the input coroutine or change pointer coordinates.
 * The dedicated handle claims a drag after touch slop; the title also
 * supports the original long press without interfering with ordinary scroll.
 */
@Composable
internal fun Modifier.pairReorderGestures(state: PairReorderState): Modifier {
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    return onGloballyPositioned(state::setViewport).pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val handle = state.hit(down.position, handle = true)
            val id = handle ?: state.hit(down.position, handle = false) ?: return@awaitEachGesture
            if (!state.canStart()) return@awaitEachGesture
            var started = false
            var completed = false
            try {
                if (handle != null) {
                    // Only the handle owns touch from the start, never Edit/Start
                    // or destination rows. A short tap does not reorder.
                    down.consume()
                    state.press(id)
                    var position: Offset? = null
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed || event.changes.count { it.pressed } > 1) break
                        val delta = change.position - down.position
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) {
                            position = change.position
                            break
                        }
                        if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                    }
                    if (position == null || !state.start(id, down.position.y)) return@awaitEachGesture
                    started = true
                    state.dragTo(id, position.y)
                } else {
                    // The title's legacy deliberate hold yields to ordinary
                    // scrolling and other consumers until the timeout wins.
                    val releasedOrMoved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || change.isConsumed ||
                                event.changes.count { it.pressed } > 1 ||
                                (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if (final.changes.any { it.id == down.id && it.isConsumed }) break
                        }
                        true
                    } ?: false
                    if (releasedOrMoved || !state.start(id, down.position.y)) return@awaitEachGesture
                    started = true
                }
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                while (state.dragId == id) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.any { it.id != down.id && it.pressed }) break
                    // A cancellation marks the change consumed without a
                    // normal up; do not persist its draft.
                    if (change.isConsumed) break
                    change.consume()
                    state.dragTo(id, change.position.y)
                    if (!change.pressed) {
                        state.finish(id)
                        completed = true
                        break
                    }
                }
            } finally {
                state.releasePress(id)
                if (started && !completed) state.cancel(id)
            }
        }
    }
}

internal class PairReorderState(
    private val list: LazyListState,
    initial: List<FolderPair>,
    private var save: (List<Long>, (Boolean) -> Unit) -> Unit
) {
    private var pairs by mutableStateOf(initial)
    private var draft by mutableStateOf<List<Long>?>(null)
    private var baseline: List<Long>? = null
    var dragId by mutableStateOf<Long?>(null)
        private set
    var pressedId by mutableStateOf<Long?>(null)
        private set
    private var pointerY by mutableFloatStateOf(0f)
    private var anchor = 0f
    private var firstPairLayoutIndex = 0
    private var finishing = false
    private var finishFrames = 0
    private var request = 0L
    private var viewport: LayoutCoordinates? = null
    private val handles = mutableMapOf<Long, LayoutCoordinates>()
    private val titles = mutableMapOf<Long, LayoutCoordinates>()

    internal data class Settlement(val id: Long, val centerY: Float, val generation: Long)
    var settlement by mutableStateOf<Settlement?>(null)
        private set
    private var settlementFraction by mutableFloatStateOf(0f)
    private var generation = 0L

    val visiblePairs: List<FolderPair>
        get() {
            val order = draft ?: return pairs
            val byId = pairs.associateBy { it.id }
            return order.mapNotNull(byId::get)
        }

    fun setViewport(coordinates: LayoutCoordinates) { viewport = coordinates }
    fun setHandle(id: Long, coordinates: LayoutCoordinates) { handles[id] = coordinates }
    fun setTitle(id: Long, coordinates: LayoutCoordinates) { titles[id] = coordinates }
    fun hit(point: Offset, handle: Boolean): Long? {
        val parent = viewport?.takeIf { it.isAttached } ?: return null
        val coordinates = if (handle) handles else titles
        coordinates.entries.removeAll { !it.value.isAttached }
        val visible = list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long }.toSet()
        return coordinates.entries.firstOrNull { (id, child) ->
            id in visible && parent.localBoundingBoxOf(child, clipBounds = true).contains(point)
        }?.key
    }

    fun update(latest: List<FolderPair>, onReorder: (List<Long>, (Boolean) -> Unit) -> Unit) {
        pairs = latest
        save = onReorder
        val current = latest.map { it.id }
        handles.entries.removeAll { it.key !in current || !it.value.isAttached }
        titles.entries.removeAll { it.key !in current || !it.value.isAttached }
        val requested = draft ?: return
        if (dragId != null && current != baseline) {
            // An external reorder or membership change invalidates the gesture.
            clearDraft()
        } else if (dragId == null && (current == requested || current != baseline)) {
            clearDraft()
        }
    }

    fun canStart(): Boolean = draft == null && dragId == null
    fun press(id: Long) { pressedId = id }
    fun releasePress(id: Long) { if (pressedId == id) pressedId = null }

    fun start(id: Long, initialY: Float): Boolean {
        if (!canStart()) return false
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return false
        val order = pairs.map { it.id }
        firstPairLayoutIndex = pairLayoutOffset(item.index, order, id) ?: return false
        val previousTranslation = translation(id)
        settlement = null
        settlementFraction = 0f
        baseline = order
        draft = order
        pointerY = initialY
        anchor = item.offset + item.size / 2f + previousTranslation - layout.viewportStartOffset - initialY
        finishing = false
        dragId = id
        return true
    }

    fun dragTo(id: Long, y: Float) {
        if (dragId != id || finishing || !y.isFinite()) return
        pointerY = y
        retarget()
    }

    private fun retarget(): Boolean {
        val id = dragId ?: return false
        val order = draft ?: return false
        val layout = list.layoutInfo
        val slots = layout.visibleItemsInfo.mapNotNull { item ->
            val key = item.key as? Long ?: return@mapNotNull null
            if (key !in order) null else PairSlot(key, item.index, item.offset + item.size / 2f)
        }
        val desired = pairCenterFromPointer(pointerY, anchor, layout.viewportStartOffset)
        val result = retargetPairs(order, id, firstPairLayoutIndex, desired, slots)
        if (result.order != order) draft = result.order
        return result.currentLayout && result.order == order
    }

    fun translation(id: Long): Float {
        val activeCenter = when {
            dragId == id -> pointerY + anchor
            settlement?.id == id -> settlement?.centerY ?: return 0f
            else -> return 0f
        }
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return 0f
        val delta = activeCenter + layout.viewportStartOffset - (item.offset + item.size / 2f)
        return if (dragId == id) delta else delta * settlementFraction
    }

    suspend fun advanceFrame(edge: Float, maxStep: Float) {
        val id = dragId ?: return
        val aligned = retarget()
        if (finishing) {
            // A quick finger-up may immediately follow a swap; give the keyed
            // layout a few frames to reconcile before the one persisted drop.
            if (aligned || ++finishFrames >= 4) completeDrop(id)
            return
        }
        val layout = list.layoutInfo
        val height = (layout.viewportEndOffset - layout.viewportStartOffset).toFloat()
        val amount = pairEdgeScroll(pointerY, height, edge, maxStep)
        if (amount != 0f && list.scrollBy(amount) != 0f) retarget()
    }

    fun finish(id: Long) {
        if (dragId != id) return
        finishing = true
        finishFrames = 0
        if (retarget()) completeDrop(id)
    }

    private fun beginSettlement(id: Long) {
        settlementFraction = 1f
        settlement = Settlement(id, pointerY + anchor, ++generation)
    }

    suspend fun settle(target: Settlement) {
        Animatable(1f).animateTo(0f, tween(180, easing = OrganizerMotion.exit)) {
            if (settlement == target) settlementFraction = value
        }
        if (settlement == target) {
            settlementFraction = 0f
            settlement = null
        }
    }

    private fun completeDrop(id: Long) {
        if (dragId != id) return
        beginSettlement(id)
        dragId = null
        finishing = false
        submit()
    }

    fun cancel(id: Long) {
        if (dragId != id) return
        beginSettlement(id)
        clearDraft()
    }

    private fun clearDraft() {
        draft = null
        baseline = null
        dragId = null
        pressedId = null
        finishing = false
        request++
    }

    fun moveBy(id: Long, delta: Int): Boolean {
        if (!canStart()) return false
        val current = pairs.map { it.id }
        val target = movedPair(current, id, current.indexOf(id) + delta)
        if (current == target) return false
        baseline = current
        draft = target
        submit()
        return true
    }

    private fun submit() {
        val order = draft ?: return
        if (order == pairs.map { it.id }) {
            clearDraft()
            return
        }
        val token = ++request
        // Retain the optimistic order until Room emits it; a stale callback
        // cannot undo a subsequent gesture or an external update.
        save(order) { saved ->
            if (!saved && request == token && draft == order) clearDraft()
        }
    }
}
