package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.RepairExecutionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val MAX_DATE_REPAIR_BATCH = 50

internal enum class RepairDateBatchStop {
    COMPLETE, REFUSED, REVIEW_CHANGED, ITEM_STOPPED, EVIDENCE_CHANGED, INTERRUPTED, USER_STOPPED
}

/** Null means not attempted; unresolved means the file may already have changed. */
internal data class RepairDateReceipt(val photoUri: String, val result: RepairExecutionResult?)

internal data class RepairDateBatchResult(val receipts: List<RepairDateReceipt>, val stop: RepairDateBatchStop) {
    val allVerified: Boolean get() = stop == RepairDateBatchStop.COMPLETE && receipts.isNotEmpty() &&
        receipts.all { it.result == RepairExecutionResult.VERIFIED }

    fun completionMessage(): String {
        val verified = receipts.count { it.result == RepairExecutionResult.VERIFIED }
        val unresolved = receipts.count { it.result == RepairExecutionResult.UNRESOLVED }
        return if (allVerified) "Selected capture dates verified in Android MediaStore: $verified of ${receipts.size}."
        else (if (stop == RepairDateBatchStop.USER_STOPPED) "Date repair stopped by request." else "Date repair stopped.") +
            " Verified $verified of ${receipts.size}; unresolved $unresolved, " +
            "not started ${receipts.size - verified - unresolved}."
    }
}

/** One ordered attempt. The caller owns consent, reservation and the actual
 * journaled port. No retry; a durable success still requires independent
 * readback. The final pass rechecks every successful item after later writes.
 * This state is not persisted authorization or proof of external Gallery. */
internal class RepairDateBatchExecution(uris: List<String>) {
    private val receipts = uris.map { RepairDateReceipt(it, null) }.toMutableList()
    private var stop = RepairDateBatchStop.REFUSED
    private var used = false

    init {
        require(uris.size in 1..MAX_DATE_REPAIR_BATCH && uris.toSet().size == uris.size &&
            uris.none { it.isBlank() })
    }

    fun outcome() = RepairDateBatchResult(receipts.toList(), stop)

    suspend fun run(preflight: suspend () -> Boolean, current: suspend (Int) -> Boolean,
        beforeItem: suspend (Int) -> Boolean, execute: suspend (Int) -> RepairExecutionResult,
        verifyTerminal: suspend (Int) -> Boolean, onVerified: suspend (RepairDateReceipt) -> Unit,
        stopBeforeNext: () -> Boolean = { false }): RepairDateBatchResult {
        check(!used)
        used = true
        var active: Int? = null
        try {
            currentCoroutineContext().ensureActive()
            if (!preflight()) return outcome()
            for (index in receipts.indices) {
                currentCoroutineContext().ensureActive()
                if (stopBeforeNext()) {
                    stop = RepairDateBatchStop.USER_STOPPED
                    return outcome()
                }
                if (!current(index)) {
                    stop = RepairDateBatchStop.REVIEW_CHANGED
                    return outcome()
                }
                if (!beforeItem(index)) {
                    stop = RepairDateBatchStop.EVIDENCE_CHANGED
                    return outcome()
                }
                if (!current(index)) {
                    stop = RepairDateBatchStop.REVIEW_CHANGED
                    return outcome()
                }
                currentCoroutineContext().ensureActive()
                // A request during read-only preflight stops before this item.
                // Once execute starts, do not consult the stop flag until the
                // next durable boundary or interrupt its final verification.
                if (stopBeforeNext()) {
                    stop = RepairDateBatchStop.USER_STOPPED
                    return outcome()
                }
                active = index
                val result = execute(index)
                receipts[index] = receipts[index].copy(result = if (result == RepairExecutionResult.VERIFIED)
                    RepairExecutionResult.UNRESOLVED else result)
                if (result != RepairExecutionResult.VERIFIED) {
                    active = null
                    stop = RepairDateBatchStop.ITEM_STOPPED
                    return outcome()
                }
                if (!verifyTerminal(index)) {
                    active = null
                    stop = RepairDateBatchStop.EVIDENCE_CHANGED
                    return outcome()
                }
                receipts[index] = receipts[index].copy(result = RepairExecutionResult.VERIFIED)
                active = null
                try {
                    onVerified(receipts[index])
                } finally {
                    // Once the last item is provisionally verified, every
                    // receipt needs fresh proof, even if progress is interrupted.
                    if (index == receipts.lastIndex) {
                        for (i in receipts.indices)
                            receipts[i] = receipts[i].copy(result = RepairExecutionResult.UNRESOLVED)
                    }
                }
            }
            // No further write or progress callback during final proof.
            // Restore only the receipts whose own exact readback returns.
            for (index in receipts.indices) {
                currentCoroutineContext().ensureActive()
                active = index
                if (!verifyTerminal(index)) {
                    active = null
                    stop = RepairDateBatchStop.EVIDENCE_CHANGED
                    return outcome()
                }
                currentCoroutineContext().ensureActive()
                receipts[index] = receipts[index].copy(result = RepairExecutionResult.VERIFIED)
                active = null
            }
            stop = RepairDateBatchStop.COMPLETE
            return outcome()
        } catch (cancelled: CancellationException) {
            active?.let { receipts[it] = receipts[it].copy(result = RepairExecutionResult.UNRESOLVED) }
            stop = RepairDateBatchStop.INTERRUPTED
            throw cancelled
        } catch (_: Exception) {
            active?.let { receipts[it] = receipts[it].copy(result = RepairExecutionResult.UNRESOLVED) }
            stop = RepairDateBatchStop.INTERRUPTED
            return outcome()
        }
    }
}
