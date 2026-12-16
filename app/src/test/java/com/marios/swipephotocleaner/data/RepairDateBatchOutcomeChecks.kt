package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.RepairExecutionResult
import kotlinx.coroutines.CancellationException

/** Pure order, stop and reporting checks. These callbacks are not Android I/O. */
internal suspend fun repairDateBatchOutcomeChecks(): Int {
    val verified = RepairExecutionResult.VERIFIED
    val unresolved = RepairExecutionResult.UNRESOLVED
    val refused = RepairExecutionResult.REFUSED
    val unchanged = RepairExecutionResult.UNCHANGED
    val uris = listOf("a", "b", "c")
    var cases = 0
    for (invalid in listOf(emptyList(), listOf("a", "a"), listOf(""),
        List(MAX_DATE_REPAIR_BATCH + 1) { it.toString() })) {
        check(runCatching { RepairDateBatchExecution(invalid) }.exceptionOrNull() is IllegalArgumentException)
        cases++
    }
    check(RepairDateBatchExecution(List(MAX_DATE_REPAIR_BATCH) { it.toString() }).outcome().receipts.size == MAX_DATE_REPAIR_BATCH)
    cases++
    suspend fun scenario(stop: RepairDateBatchStop, states: List<RepairExecutionResult?>,
        writes: List<Int>, proofs: List<Int>, reports: List<Int>, allow: Boolean = true,
        current: suspend (Int) -> Boolean = { true }, before: suspend (Int) -> Boolean = { true },
        mutate: suspend (Int) -> RepairExecutionResult = { verified },
        proof: suspend (Int, Int) -> Boolean = { _, _ -> true },
        report: suspend (Int) -> Unit = {}, stopBeforeNext: () -> Boolean = { false }) {
        val batch = RepairDateBatchExecution(uris)
        val observedWrites = mutableListOf<Int>()
        val observedProofs = mutableListOf<Int>()
        val observedReports = mutableListOf<Int>()
        val result = batch.run({ allow }, current, before, {
            observedWrites += it
            mutate(it)
        }, {
            observedProofs += it
            proof(it, observedProofs.size)
        }, {
            val index = uris.indexOf(it.photoUri)
            check(it.result == verified)
            observedReports += index
            report(index)
        }, stopBeforeNext = stopBeforeNext)
        check(result == batch.outcome())
        check(result.stop == stop && result.receipts.map { it.result } == states)
        check(result.allVerified == (stop == RepairDateBatchStop.COMPLETE && states.all { it == verified }))
        check(observedWrites == writes && observedProofs == proofs && observedReports == reports)
        check(runCatching { batch.run({ true }, { true }, { true }, { error("replay") },
            { error("replay") }, { error("replay") }) }.exceptionOrNull() is IllegalStateException)
        cases++
    }
    scenario(RepairDateBatchStop.REFUSED, listOf(null, null, null), emptyList(), emptyList(), emptyList(), allow = false)
    scenario(RepairDateBatchStop.COMPLETE, listOf(verified, verified, verified), listOf(0, 1, 2),
        listOf(0, 1, 2, 0, 1, 2), listOf(0, 1, 2))
    scenario(RepairDateBatchStop.REVIEW_CHANGED, listOf(verified, null, null), listOf(0), listOf(0), listOf(0),
        current = { it == 0 })
    // User Stop is distinct from access/scope loss and must never cancel
    // the current item or suppress its durable proof.
    scenario(RepairDateBatchStop.USER_STOPPED, listOf(null, null, null), emptyList(), emptyList(), emptyList(),
        stopBeforeNext = { true })
    var stopRequested = false
    scenario(RepairDateBatchStop.USER_STOPPED, listOf(verified, null, null), listOf(0), listOf(0), listOf(0),
        report = { stopRequested = true }, stopBeforeNext = { stopRequested })
    stopRequested = false
    scenario(RepairDateBatchStop.USER_STOPPED, listOf(null, null, null), emptyList(), emptyList(), emptyList(),
        before = { stopRequested = true; true }, stopBeforeNext = { stopRequested })
    stopRequested = false
    scenario(RepairDateBatchStop.COMPLETE, listOf(verified, verified, verified), listOf(0, 1, 2),
        listOf(0, 1, 2, 0, 1, 2), listOf(0, 1, 2),
        mutate = { if (it == 2) stopRequested = true; verified }, stopBeforeNext = { stopRequested })
    val progress = RepairBatchProgress("a", RepairBatchKind.DATE, 2)
    check(progress.requestStop("old") === progress)
    val stopped = progress.requestStop("a")
    check(stopped.stopRequested && !stopped.canStop && stopped.verified == 0)
    check(stopped.requestStop("a") === stopped && stopped.recordVerified("old") === stopped)
    val verifiedProgress = stopped.recordVerified("a")
    check(verifiedProgress.verified == 1 && verifiedProgress.stopRequested)
    val done = progress.recordVerified("a").recordVerified("a")
    check(!done.canStop && done.requestStop("a") === done && done.recordVerified("a") === done)
    cases++
    var currentCalls = 0
    scenario(RepairDateBatchStop.REVIEW_CHANGED, listOf(null, null, null), emptyList(), emptyList(), emptyList(),
        current = { ++currentCalls == 1 })
    scenario(RepairDateBatchStop.EVIDENCE_CHANGED, listOf(verified, null, null), listOf(0), listOf(0), listOf(0),
        before = { it == 0 })
    for (failure in listOf(refused, unchanged, unresolved)) {
        scenario(RepairDateBatchStop.ITEM_STOPPED, listOf(verified, failure, null), listOf(0, 1), listOf(0), listOf(0),
            mutate = { if (it == 0) verified else failure })
    }
    scenario(RepairDateBatchStop.EVIDENCE_CHANGED, listOf(unresolved, null, null), listOf(0), listOf(0), emptyList(),
        proof = { _, _ -> false })
    // Failure at any final proof leaves only independently rechecked
    // earlier receipts verified; later provisional results remain unresolved.
    for (failedIndex in uris.indices) {
        val finalStates = uris.indices.map { if (it < failedIndex) verified else unresolved }
        val proofs = listOf(0, 1, 2) + (0..failedIndex).toList()
        scenario(RepairDateBatchStop.EVIDENCE_CHANGED, finalStates, listOf(0, 1, 2),
            proofs, listOf(0, 1, 2), proof = { _, call -> call != 4 + failedIndex })
        scenario(RepairDateBatchStop.INTERRUPTED, finalStates, listOf(0, 1, 2),
            proofs, listOf(0, 1, 2), proof = { _, call ->
                if (call == 4 + failedIndex) error("synthetic final readback failure")
                true
            })
    }
    scenario(RepairDateBatchStop.INTERRUPTED, List(3) { unresolved }, listOf(0, 1, 2),
        listOf(0, 1, 2), listOf(0, 1, 2), report = {
            if (it == 2) error("synthetic final progress failure")
        })
    scenario(RepairDateBatchStop.INTERRUPTED, listOf(unresolved, null, null), listOf(0), emptyList(), emptyList(),
        mutate = { error("synthetic provider failure") })
    scenario(RepairDateBatchStop.INTERRUPTED, listOf(unresolved, null, null), listOf(0), listOf(0), emptyList(),
        proof = { _, _ -> error("synthetic readback failure") })
    scenario(RepairDateBatchStop.INTERRUPTED, listOf(verified, null, null), listOf(0), listOf(0), listOf(0),
        report = { error("synthetic callback failure") })
    val interrupted = RepairDateBatchExecution(uris)
    val cancellation = CancellationException("synthetic cancellation")
    check(runCatching { interrupted.run({ true }, { true }, { true }, { throw cancellation },
        { error("not reached") }, { error("not reached") }) }.exceptionOrNull() === cancellation)
    check(interrupted.outcome().stop == RepairDateBatchStop.INTERRUPTED &&
        interrupted.outcome().receipts.map { it.result } == listOf(unresolved, null, null))
    cases++
    // Cancellation during the last callback or any final proof must not
    // turn the still-unchecked suffix into verified final receipts.
    for (failedIndex in -1..2) {
        val batch = RepairDateBatchExecution(uris)
        var calls = 0
        check(runCatching { batch.run({ true }, { true }, { true }, { verified }, {
            calls++
            if (failedIndex >= 0 && calls == 4 + failedIndex) throw cancellation
            true
        }, {
            if (failedIndex == -1 && it.photoUri == uris.last()) throw cancellation
        }) }.exceptionOrNull() === cancellation)
        check(batch.outcome().stop == RepairDateBatchStop.INTERRUPTED &&
            batch.outcome().receipts.map { it.result } ==
            uris.indices.map { if (it < failedIndex) verified else unresolved })
        cases++
    }
    check(RepairDateBatchResult(listOf(RepairDateReceipt("a", verified)), RepairDateBatchStop.COMPLETE)
        .completionMessage() == "Selected capture dates verified in Android MediaStore: 1 of 1.")
    check(RepairDateBatchResult(listOf(RepairDateReceipt("a", verified), RepairDateReceipt("b", unresolved),
        RepairDateReceipt("c", null)), RepairDateBatchStop.EVIDENCE_CHANGED).completionMessage() ==
        "Date repair stopped: evidence changed or could not be verified. 1 verified · 1 not attempted · 1 unverified.")
    val mixed = listOf(verified, refused, unchanged, unresolved, null)
    val counts = RepairDateBatchCounts.from(mixed)
    check(counts.total == mixed.size && counts.verified == 1 && counts.notAttempted == 1 &&
        counts.refused == 1 && counts.unchanged == 1 && counts.unresolved == 1)
    check(counts.summary == "1 verified · 1 not attempted · 1 refused · 1 unchanged · 1 unverified")
    for (reason in RepairDateBatchStop.entries) {
        val result = RepairDateBatchResult(mixed.mapIndexed { i, state -> RepairDateReceipt(i.toString(), state) }, reason)
        check(result.counts == counts && !result.allVerified)
        check(result.completionMessage().contains(counts.summary))
        check(result.completionMessage().startsWith(if (reason == RepairDateBatchStop.COMPLETE)
            "Date repair result incomplete." else reason.message))
    }
    for (state in listOf(verified, refused, unchanged, unresolved, null)) {
        val partition = RepairDateBatchCounts.from(List(3) { state })
        check(partition.total == 3 && partition.notAttempted == if (state == null) 3 else 0)
    }
    val denied = RepairDateBatchExecution(uris, RepairDateBatchStop.CONSENT_DENIED_OR_CANCELLED)
    val denial = denied.run({ false }, { error("not reached") }, { error("not reached") },
        { error("not reached") }, { error("not reached") }, { error("not reached") })
    check(denial.stop == RepairDateBatchStop.CONSENT_DENIED_OR_CANCELLED && denial.counts.notAttempted == 3)
    cases++
    check(RepairDateBatchResult(listOf(RepairDateReceipt("a", verified), RepairDateReceipt("b", null)),
        RepairDateBatchStop.USER_STOPPED).completionMessage() ==
        "Date repair stopped by request. 1 verified · 1 not attempted.")
    cases++
    // A single selected Date still has a progress callback between its
    // first proof and final result. Exercise that same boundary.
    for (stable in listOf(true, false)) {
        val single = RepairDateBatchExecution(listOf("only"))
        var writes = 0
        var proofs = 0
        var reports = 0
        val result = single.run({ true }, { true }, { true }, {
            writes++
            verified
        }, {
            proofs++
            proofs == 1 || stable
        }, {
            reports++
            check(it.result == verified)
        })
        check(writes == 1 && proofs == 2 && reports == 1)
        check(result.stop == if (stable) RepairDateBatchStop.COMPLETE else RepairDateBatchStop.EVIDENCE_CHANGED)
        check(result.receipts.single().result == if (stable) verified else unresolved)
        check(result.allVerified == stable)
        cases++
    }
    return cases
}
