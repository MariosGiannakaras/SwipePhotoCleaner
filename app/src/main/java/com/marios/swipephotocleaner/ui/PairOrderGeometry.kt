package com.marios.swipephotocleaner.ui

/** Move a stable identifier without changing the pair itself or its destinations. */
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

/** Centers are in lazy-list layout coordinates, not the moving item's input space. */
internal data class PairSlot(val id: Long, val layoutIndex: Int, val center: Float)

internal data class PairRetarget(val currentLayout: Boolean, val order: List<Long>)

internal fun retargetPairs(
    order: List<Long>, id: Long, firstIndex: Int, desiredCenter: Float,
    slots: List<PairSlot>
): PairRetarget {
    val from = order.indexOf(id)
    if (from < 0 || slots.isEmpty() || !desiredCenter.isFinite()) return PairRetarget(false, order)
    val indexed = slots.sortedBy { it.layoutIndex }
    // A new draft may have been issued before LazyColumn measures it. Never
    // interpret the old geometry as though it belonged to the new order.
    if (indexed.any { slot ->
            val index = slot.layoutIndex - firstIndex
            index !in order.indices || order[index] != slot.id || !slot.center.isFinite()
        }) return PairRetarget(false, order)
    val before = indexed.filter { it.layoutIndex - firstIndex < from }
    val after = indexed.filter { it.layoutIndex - firstIndex > from }
    val crossedBefore = before.firstOrNull { desiredCenter <= it.center }
    val crossedAfter = after.lastOrNull { desiredCenter >= it.center }
    val target = when {
        crossedAfter != null -> crossedAfter
        crossedBefore != null -> crossedBefore
        // Edge scrolling may move the active slot out of the composed
        // viewport. Bring its stable ID toward the nearest visible slot so
        // the fixed list gesture can continue even if the card is recycled.
        indexed.none { it.id == id } && before.isEmpty() -> after.firstOrNull()
        indexed.none { it.id == id } && after.isEmpty() -> before.lastOrNull()
        else -> null
    }
    return PairRetarget(true, target?.let { movedPair(order, id, it.layoutIndex - firstIndex) } ?: order)
}

internal fun pairCenterFromPointer(pointerY: Float, anchor: Float, viewportStart: Int): Float =
    pointerY + anchor + viewportStart

internal fun pairEdgeScroll(pointerY: Float, viewportHeight: Float, edge: Float, maxStep: Float): Float {
    if (viewportHeight <= 0f || edge <= 0f || maxStep <= 0f || !pointerY.isFinite()) return 0f
    val band = edge.coerceAtMost(viewportHeight / 3f)
    return when {
        pointerY < band -> -((band - pointerY) / band).coerceIn(0f, 1f) * maxStep
        pointerY > viewportHeight - band -> ((pointerY - viewportHeight + band) / band).coerceIn(0f, 1f) * maxStep
        else -> 0f
    }
}
