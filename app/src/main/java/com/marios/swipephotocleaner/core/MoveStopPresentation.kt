package com.marios.swipephotocleaner.core

/** A cooperative stop may leave attempted failures and rows never started.
 * Bound display counts without altering the durable receipt or journal. */
internal fun stoppedMoveSummary(total: Int, checked: Int, verified: Int): String {
    val size = total.coerceAtLeast(0)
    val processed = checked.coerceIn(0, size)
    val successful = verified.coerceIn(0, processed)
    return "$successful of $size verified · ${processed - successful} checked, not verified · ${size - processed} not started"
}
