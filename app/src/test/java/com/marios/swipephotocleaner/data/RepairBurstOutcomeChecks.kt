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
            val notAttempted = seq.count { it == null }
            val refused = seq.count { it == RepairExecutionResult.REFUSED }
            val unchanged = seq.count { it == RepairExecutionResult.UNCHANGED }
            check(verified + unresolved + notAttempted + refused + unchanged == seq.size)
            val success = stop == RepairBurstStop.COMPLETE && seq.isNotEmpty() && verified == seq.size
            check(result.allVerified == success)
            val reason = when (stop) {
                RepairBurstStop.CONSENT_DENIED_OR_CANCELLED -> "Burst ungroup permission denied or cancelled."
                RepairBurstStop.USER_STOPPED -> "Burst ungroup stopped by request."
                RepairBurstStop.COMPLETE -> "Burst ungroup result incomplete."
                else -> "Burst ungroup stopped."
            }
            val expected = if (success) "Selected burst frames verified in Android MediaStore: $verified of ${seq.size}."
                else "$reason $verified verified · $notAttempted not attempted" +
                    (if (refused > 0) " · $refused refused" else "") +
                    (if (unchanged > 0) " · $unchanged unchanged" else "") +
                    (if (unresolved > 0) " · $unresolved unresolved" else "") + "."
            check(result.completionMessage() == expected)
            cases++
        }
        if (seq.size < 3) for (state in states) exercise(seq + state)
    }
    exercise(emptyList())
    val mixed = RepairBurstBatchResult(states.mapIndexed { i, state ->
        RepairBurstReceipt("synthetic:mixed:$i", state)
    }, RepairBurstStop.ITEM_STOPPED)
    check(!mixed.allVerified)
    check(mixed.completionMessage() ==
        "Burst ungroup stopped. 1 verified · 1 not attempted · 1 refused · 1 unchanged · 1 unresolved.")
    cases++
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
    // The final group check must downgrade every provisional receipt before
    // entering suspendable readback, not after a possible exception.
    val provisional = listOf("a", "b").map { RepairBurstReceipt(it, RepairExecutionResult.VERIFIED) }
    val downgraded = provisional.map { it.copy(result = RepairExecutionResult.UNRESOLVED) }
    for (accept in listOf(false, true)) {
        val receipts = provisional.toMutableList()
        var calls = 0
        check(verifyCompletedBurstReceipts(receipts) {
            calls++
            check(receipts == downgraded)
            accept
        } == accept)
        check(calls == 1 && receipts == if (accept) provisional else downgraded)
        cases++
    }
    for (interruption in listOf(failure, cancellation)) {
        val receipts = provisional.toMutableList()
        check(runCatching { verifyCompletedBurstReceipts(receipts) {
            check(receipts == downgraded)
            throw interruption
        } }.exceptionOrNull() === interruption)
        check(receipts == downgraded)
        cases++
    }
    for (interruption in listOf(failure, cancellation)) {
        val receipts = provisional.toMutableList()
        var proofCalls = 0
        check(runCatching { verifyCompletedBurstReceipts(receipts, beforeProof = {
            check(receipts == provisional)
            throw interruption
        }) {
            proofCalls++
            true
        } }.exceptionOrNull() === interruption)
        check(proofCalls == 0 && receipts == downgraded)
        cases++
    }
    val finalProgress = provisional.toMutableList()
    var progressCalls = 0
    check(verifyCompletedBurstReceipts(finalProgress, beforeProof = {
        check(finalProgress == provisional)
        progressCalls++
    }) {
        check(progressCalls == 1 && finalProgress == downgraded)
        true
    })
    check(finalProgress == provisional)
    cases++
    val invalid = listOf(provisional.first(), uncertain).toMutableList()
    var called = false
    check(runCatching { verifyCompletedBurstReceipts(invalid) {
        called = true; true
    } }.exceptionOrNull() is IllegalStateException)
    check(!called && invalid == listOf(provisional.first(), uncertain))
    cases++
    return cases
}
