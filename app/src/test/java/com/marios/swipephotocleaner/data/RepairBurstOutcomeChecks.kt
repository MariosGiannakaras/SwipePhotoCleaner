package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.RepairExecutionResult
import kotlinx.coroutines.CancellationException

/** Exhaust the outcome state combinations for up to three selected frames.
 * These are notification/receipt policy checks, not Android media writes. */
internal suspend fun repairBurstOutcomeChecks(): Int {
    val states = listOf(null) + RepairExecutionResult.entries
    var cases = 0
    fun exercise(seq: List<RepairExecutionResult?>) {
        for (stop in RepairBurstStop.entries) {
            val result = RepairBurstBatchResult(seq.mapIndexed { i, state ->
                RepairBurstReceipt("synthetic:$i", state)
            }, stop)
            val verified = seq.count { it == RepairExecutionResult.VERIFIED }
            val unresolved = seq.count { it == RepairExecutionResult.UNRESOLVED }
            val notStarted = seq.count {
                it == null || it == RepairExecutionResult.REFUSED || it == RepairExecutionResult.UNCHANGED
            }
            val success = stop == RepairBurstStop.COMPLETE && seq.isNotEmpty() && verified == seq.size
            check(result.allVerified == success)
            val expected = if (success) "Selected burst frames verified in Android MediaStore: $verified of ${seq.size}."
                else "Burst ungroup stopped. Verified $verified of ${seq.size}; unresolved $unresolved, not started $notStarted."
            check(result.completionMessage() == expected)
            cases++
        }
        if (seq.size < 3) for (state in states) exercise(seq + state)
    }
    exercise(emptyList())
    for (state in states.filter { it != RepairExecutionResult.UNRESOLVED }) {
        var invoked = false
        val receipt = RepairBurstReceipt("synthetic:invalid", state)
        check(runCatching { receipt.verifyTerminal { invoked = true; true } }.exceptionOrNull() is IllegalStateException)
        check(!invoked && receipt.result == state)
        cases++
    }
    val uncertain = RepairBurstReceipt("synthetic:pending", RepairExecutionResult.UNRESOLVED)
    check(uncertain.verifyTerminal { false } == uncertain)
    cases++
    check(uncertain.verifyTerminal { true } == uncertain.copy(result = RepairExecutionResult.VERIFIED))
    cases++
    val failure = IllegalStateException("synthetic proof failure")
    check(runCatching { uncertain.verifyTerminal { throw failure } }.exceptionOrNull() === failure)
    check(uncertain.result == RepairExecutionResult.UNRESOLVED)
    cases++
    val cancellation = CancellationException("synthetic interrupted proof")
    check(runCatching { uncertain.verifyTerminal { throw cancellation } }.exceptionOrNull() === cancellation)
    check(uncertain.result == RepairExecutionResult.UNRESOLVED)
    cases++
    return cases
}
