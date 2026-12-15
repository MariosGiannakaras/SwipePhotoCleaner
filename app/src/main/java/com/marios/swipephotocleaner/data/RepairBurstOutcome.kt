package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.RepairExecutionResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class RepairBurstStop {
    COMPLETE, REFUSED, REVIEW_CHANGED, ITEM_STOPPED, EVIDENCE_CHANGED, INTERRUPTED, USER_STOPPED
}

/** A null result means NOT_RUN, never success or an inferred rollback. */
internal data class RepairBurstReceipt(val photoUri: String, val result: RepairExecutionResult?) {
    /** A terminal journal is necessary but not sufficient for a batch receipt.
     * Remain unresolved until independent post-item proof succeeds. */
    suspend fun verifyTerminal(proof: suspend () -> Boolean): RepairBurstReceipt {
        check(result == RepairExecutionResult.UNRESOLVED)
        return if (proof()) copy(result = RepairExecutionResult.VERIFIED) else this
    }
}

/** A final group-wide readback is indivisible: if it fails or is interrupted,
 * none of the provisional receipts can certify the final tracked state.
 * The durable per-item journals remain historical, never replayed or edited. */
internal suspend fun verifyCompletedBurstReceipts(receipts: MutableList<RepairBurstReceipt>,
    beforeProof: suspend () -> Unit = {}, proof: suspend () -> Boolean): Boolean {
    check(receipts.isNotEmpty() && receipts.all { it.result == RepairExecutionResult.VERIFIED })
    try {
        beforeProof()
    } finally {
        // The last progress report is also suspendable. Do not retain
        // provisional group success if it fails before readback begins.
        for (index in receipts.indices)
            receipts[index] = receipts[index].copy(result = RepairExecutionResult.UNRESOLVED)
    }
    currentCoroutineContext().ensureActive()
    if (!proof()) return false
    currentCoroutineContext().ensureActive()
    for (index in receipts.indices)
        receipts[index] = receipts[index].copy(result = RepairExecutionResult.VERIFIED)
    return true
}

internal data class RepairBurstBatchResult(val receipts: List<RepairBurstReceipt>, val stop: RepairBurstStop) {
    val allVerified: Boolean get() = stop == RepairBurstStop.COMPLETE && receipts.isNotEmpty() &&
        receipts.all { it.result == RepairExecutionResult.VERIFIED }

    /** A partial or interrupted batch is not a successful operation.
     * An unresolved frame may already have changed; never report it as
     * untouched or eligible for an automatic retry. */
    fun completionMessage(): String {
        val verified = receipts.count { it.result == RepairExecutionResult.VERIFIED }
        val unresolved = receipts.count { it.result == RepairExecutionResult.UNRESOLVED }
        val notStarted = receipts.size - verified - unresolved
        return if (allVerified)
            "Selected burst frames verified in Android MediaStore: $verified of ${receipts.size}."
        else (if (stop == RepairBurstStop.USER_STOPPED) "Burst ungroup stopped by request." else "Burst ungroup stopped.") +
            " Verified $verified of ${receipts.size}; " +
            "unresolved $unresolved, not started $notStarted."
    }
}
