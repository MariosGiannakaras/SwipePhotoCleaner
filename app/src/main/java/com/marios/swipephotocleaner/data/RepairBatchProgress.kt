package com.marios.swipephotocleaner.data

/** Main-thread presentation of one approved repair attempt. A stop request
 * is only a boundary flag, never cancellation, consent, or a provider call. */
internal enum class RepairBatchKind { DATE, BURST }

internal data class RepairBatchProgress(
    val attemptId: String, val kind: RepairBatchKind, val total: Int,
    val verified: Int = 0, val stopRequested: Boolean = false
) {
    init { require(attemptId.isNotBlank() && total > 0 && verified in 0..total) }
    val canStop: Boolean get() = !stopRequested && verified < total

    fun requestStop(expectedId: String): RepairBatchProgress =
        if (expectedId == attemptId && canStop) copy(stopRequested = true) else this

    fun recordVerified(expectedId: String): RepairBatchProgress =
        if (expectedId == attemptId && verified < total) copy(verified = verified + 1) else this
}
