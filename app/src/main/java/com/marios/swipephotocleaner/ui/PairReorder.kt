package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.marios.swipephotocleaner.data.FolderPair
import kotlinx.coroutines.delay

/** Move an existing stable identifier without changing pair identity or destinations. */
internal fun movedPair(ids: List<Long>, id: Long, to: Int): List<Long> {
    val from = ids.indexOf(id)
    if (from < 0 || to !in ids.indices || from == to) return ids
    return ids.toMutableList().apply { removeAt(from); add(to, id) }
}

/** Offset of the first reorderable card in the actual lazy list layout. */
internal fun pairLayoutOffset(layoutIndex: Int, ids: List<Long>, id: Long): Int? {
    val pairIndex = ids.indexOf(id)
    return if (pairIndex >= 0 && layoutIndex >= pairIndex) layoutIndex - pairIndex else null
}

@Composable
internal fun rememberPairReorder(
    pairs: List<FolderPair>,
    list: LazyListState,
    onReorder: (List<Long>, (Boolean) -> Unit) -> Unit
): PairReorderState {
    val state = remember(list) { PairReorderState(list, pairs, onReorder) }
    SideEffect { state.update(pairs, onReorder) }
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(state.dragId) {
        while (state.dragId != null) {
            delay(16)
            state.scrollNearEdge(edge)
        }
    }
    return state
}

internal class PairReorderState(
    private val list: LazyListState,
    initial: List<FolderPair>,
    private var save: (List<Long>, (Boolean) -> Unit) -> Unit
) {
    private var pairs by mutableStateOf(initial)
    private var draft by mutableStateOf<List<Long>?>(null)
    var dragId by mutableStateOf<Long?>(null)
        private set
    private var dragCenter by mutableFloatStateOf(0f)
    private var firstPairLayoutIndex = 0

    val visiblePairs: List<FolderPair>
        get() {
            val order = draft ?: return pairs
            val byId = pairs.associateBy { it.id }
            return order.mapNotNull(byId::get)
        }

    fun update(latest: List<FolderPair>, onReorder: (List<Long>, (Boolean) -> Unit) -> Unit) {
        pairs = latest
        save = onReorder
        val current = latest.map { it.id }
        val requested = draft ?: return
        if (current.toSet() != requested.toSet() || (dragId == null && current == requested)) {
            draft = null
            dragId = null
        }
    }

    fun start(id: Long): Boolean {
        if (draft != null || dragId != null) return false
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return false
        val order = pairs.map { it.id }
        // The list may include storage/header items before the reorderable cards.
        // Derive the actual offset from the keyed item, not a fixed header count.
        firstPairLayoutIndex = pairLayoutOffset(item.index, order, id) ?: return false
        draft = order
        dragCenter = item.offset + item.size / 2f
        dragId = id
        return true
    }

    fun dragBy(id: Long, dy: Float) {
        if (dragId != id) return
        dragCenter += dy
        retarget()
    }

    private fun retarget() {
        val id = dragId ?: return
        val order = draft ?: return
        val index = order.indexOf(id)
        val items = list.layoutInfo.visibleItemsInfo
        val dragged = items.firstOrNull { it.key == id } ?: return
        // Wait until the keyed LazyColumn has applied the previous reorder,
        // avoiding oscillation from stale layout positions.
        if (dragged.index != index + firstPairLayoutIndex) return
        val currentCenter = dragged.offset + dragged.size / 2f
        val otherPairs = items.filter { (it.key as? Long)?.let { key -> key != id && key in order } == true }
        val target = if (dragCenter > currentCenter) {
            otherPairs.lastOrNull { it.offset + it.size / 2f in currentCenter..dragCenter }
        } else {
            otherPairs.firstOrNull { it.offset + it.size / 2f in dragCenter..currentCenter }
        }
        if (target != null) draft = movedPair(order, id, order.indexOf(target.key as Long))
    }

    fun translation(id: Long): Float {
        if (dragId != id) return 0f
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return 0f
        return dragCenter - (item.offset + item.size / 2f)
    }

    suspend fun scrollNearEdge(edge: Float) {
        if (dragId == null) return
        val layout = list.layoutInfo
        val top = layout.viewportStartOffset + edge
        val bottom = layout.viewportEndOffset - edge
        val amount = when {
            dragCenter < top -> -((top - dragCenter) / edge * 18f).coerceAtMost(28f)
            dragCenter > bottom -> ((dragCenter - bottom) / edge * 18f).coerceAtMost(28f)
            else -> 0f
        }
        if (amount != 0f && list.scrollBy(amount) != 0f) retarget()
    }

    fun finish(id: Long) {
        if (dragId != id) return
        retarget()
        dragId = null
        submit()
    }

    fun cancel(id: Long) {
        if (dragId != id) return
        dragId = null
        draft = null
    }

    fun moveBy(id: Long, delta: Int): Boolean {
        if (draft != null || dragId != null) return false
        val current = pairs.map { it.id }
        val target = movedPair(current, id, current.indexOf(id) + delta)
        if (current == target) return false
        draft = target
        submit()
        return true
    }

    private fun submit() {
        val order = draft ?: return
        if (order == pairs.map { it.id }) {
            draft = null
            return
        }
        // Retain the optimistic order until Room emits it; on failure reset.
        save(order) { saved ->
            if (!saved && draft == order) draft = null
        }
    }
}
