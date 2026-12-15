package com.marios.swipephotocleaner.core

/** Exact directory observation. File names include nonmedia entries; indexed
 * names are keyed by canonical row URI, not display name. No authorization. */
internal data class RepairInventory(
    val diskNames: Set<String>,
    val indexedNames: Map<String, String>,
    val protectedPeers: Map<String, RepairFileEvidence> = emptyMap()
) {
    fun validFor(source: RepairFileEvidence): Boolean =
        diskNames.size in 1..4096 && indexedNames.size in 1..4096 &&
            source.name in diskNames && indexedNames[source.uri] == source.name &&
            indexedNames.values.all { it in diskNames } &&
            indexedNames.values.toSet().size == indexedNames.size &&
            protectedPeers.size <= 64 && protectedPeers.all { (uri, evidence) ->
                uri != source.uri && uri == evidence.uri && evidence.valid() &&
                    evidence.folder == source.folder && evidence.volume == source.volume &&
                    indexedNames[uri] == evidence.name
            } && repairInventoryIdentitiesMatch(source, indexedNames, protectedPeers)

    fun expectedAfter(plan: RepairRecoveryPlan): RepairInventory? {
        if (!plan.valid() || !validFor(plan.before)) return null
        val target = plan.targetName ?: return this
        val source = plan.before
        val peerRows = indexedNames.filter { (uri, name) ->
            uri != source.uri && BurstNames.protectedPeerName(source.name, name)
        }
        val peerNames = diskNames.filter { it != source.name &&
            BurstNames.protectedPeerName(source.name, it) }.toSet()
        if (peerRows.values.toSet() != peerNames || protectedPeers.keys != peerRows.keys) return null
        if ((diskNames + indexedNames.values).any { it.equals(target, ignoreCase = true) }) return null
        return RepairInventory(diskNames - plan.before.name + target,
            indexedNames + (plan.before.uri to target), protectedPeers)
    }
}

/** A fresh observation includes independent original-stream identity and
 * the complete visible directory inventory. Neither is permission to write. */
internal data class RepairSnapshot(val file: RepairFileEvidence, val inventory: RepairInventory)

internal enum class RepairExecutionResult { REFUSED, UNCHANGED, VERIFIED, UNRESOLVED }

/** Host or Android adapter. Persist stages before each external side effect;
 * no method is an authorization by itself. A false/throw stops the attempt.
 * Scanner return must prove the exact callback path and URI. */
internal interface RepairExecutionPort {
    suspend fun authorized(): Boolean
    // Separate the live user selection from authorization to finish an already
    // started attempt (especially restoring a temporary timestamp).
    suspend fun initialReviewCurrent(): Boolean = true
    suspend fun snapshot(): RepairSnapshot?
    suspend fun prepare(): Boolean
    suspend fun advance(from: String, to: String): Boolean
    suspend fun setMtime(expected: RepairFileEvidence, millis: Long): Boolean
    suspend fun rename(expected: RepairFileEvidence, name: String): Boolean
    suspend fun scan(expected: RepairFileEvidence): Boolean
    // Default refusal keeps existing adapters incapable of the new route
    // unless they explicitly implement its provider and metadata proof.
    suspend fun reindex(expected: RepairFileEvidence): Boolean = false
}

/** One attempt, never replay a persisted intent. Caller owns the global
 * operation reservation, exact native consent and fresh review. Every
 * failure after a possible mutation retains the last durable stage.
 * No catch-and-retry, inferred scanner completion or automatic rollback. */
internal suspend fun executeRepairPlan(plan: RepairRecoveryPlan, reviewed: RepairSnapshot,
    port: RepairExecutionPort): RepairExecutionResult {
    val refused = RepairExecutionResult.REFUSED
    val unresolved = RepairExecutionResult.UNRESOLVED
    val verified = RepairExecutionResult.VERIFIED
    if (!plan.valid() || reviewed.file != plan.before) return refused
    val finalInventory = reviewed.inventory.expectedAfter(plan) ?: return refused
    if (!port.initialReviewCurrent() || !port.authorized() || port.snapshot() != reviewed ||
        !port.initialReviewCurrent() || !port.authorized() || !port.prepare()) return refused
    // A prepared journal is not a write intent. Only this stage can be closed
    // as unchanged without asserting completion of a prior external request.
    suspend fun beforeFirstIntent(): RepairExecutionResult? {
        if (port.initialReviewCurrent() && port.authorized() && port.snapshot() == reviewed &&
            port.initialReviewCurrent() && port.authorized()) return null
        return if (port.snapshot() == reviewed && port.advance("PREPARED", "UNCHANGED"))
            RepairExecutionResult.UNCHANGED else unresolved
    }
    suspend fun fresh(expected: RepairSnapshot): Boolean =
        port.authorized() && port.snapshot() == expected && port.authorized()
    suspend fun transition(from: String, to: String): Boolean =
        port.authorized() && port.advance(from, to)
    suspend fun observed(inventory: RepairInventory, state: RepairObservation): RepairSnapshot? =
        port.snapshot()?.takeIf { it.inventory == inventory &&
            observeRepair(plan, it.file, scannerMayBeOutstanding = false) == state }
    beforeFirstIntent()?.let { return it }
    val name = plan.targetName
    if (name != null) {
        if (!transition("PREPARED", "RENAME_INTENT") || !fresh(reviewed) ||
            !port.initialReviewCurrent() ||
            !port.rename(plan.before, name)) return unresolved
        if (!transition("RENAME_INTENT", "RENAME_RETURNED")) return unresolved
        val after = observed(finalInventory, RepairObservation.INTENDED_STATE_OBSERVED) ?: return unresolved
        return if (fresh(after) && transition("RENAME_RETURNED", "VERIFIED")) verified else unresolved
    }
    if (plan.providerReindex) {
        if (!transition("PREPARED", "REINDEX_INTENT") || !fresh(reviewed) ||
            !port.initialReviewCurrent() ||
            !port.reindex(plan.before)) return unresolved
        if (!transition("REINDEX_INTENT", "REINDEX_RETURNED")) return unresolved
        val after = observed(finalInventory, RepairObservation.INTENDED_STATE_OBSERVED) ?: return unresolved
        return if (fresh(after) && transition("REINDEX_RETURNED", "VERIFIED")) verified else unresolved
    }
    val temporary = requireNotNull(plan.temporaryMtimeMs)
    if (!transition("PREPARED", "TOUCH_INTENT") || !fresh(reviewed) ||
            !port.initialReviewCurrent() ||
        !port.setMtime(plan.before, temporary)) return unresolved
    val touched = observed(reviewed.inventory, RepairObservation.TEMPORARY_MTIME_OBSERVED) ?: return unresolved
    if (!transition("TOUCH_INTENT", "FIRST_SCAN_INTENT") || !fresh(touched) ||
        !port.scan(touched.file)) return unresolved
    if (!transition("FIRST_SCAN_INTENT", "FIRST_SCAN_RETURNED")) return unresolved
    val scanned = observed(reviewed.inventory, RepairObservation.TEMPORARY_MTIME_OBSERVED) ?: return unresolved
    if (!transition("FIRST_SCAN_RETURNED", "RESTORE_INTENT") || !fresh(scanned) ||
        !port.setMtime(scanned.file, plan.before.mtimeMs)) return unresolved
    // Before the restoration scan the indexed modified field may still be
    // stale. Prove the same bytes/incarnation and exact restored physical time.
    val restored = port.snapshot()?.takeIf {
        it.inventory == reviewed.inventory && it.file.valid() &&
            plan.before.sameIncarnation(it.file) && it.file.name == plan.before.name &&
            it.file.absolutePath == plan.before.absolutePath && it.file.mtimeMs == plan.before.mtimeMs &&
            it.file.captureMs == scanned.file.captureMs &&
            it.file.modifiedMs in setOf(plan.before.modifiedMs, scanned.file.modifiedMs)
    } ?: return unresolved
    if (!transition("RESTORE_INTENT", "RESTORE_SCAN_INTENT") || !fresh(restored) ||
        !port.scan(restored.file)) return unresolved
    if (!transition("RESTORE_SCAN_INTENT", "RESTORE_SCAN_RETURNED")) return unresolved
    val after = observed(finalInventory, RepairObservation.INTENDED_STATE_OBSERVED) ?: return unresolved
    return if (fresh(after) && transition("RESTORE_SCAN_RETURNED", "VERIFIED")) verified else unresolved
}
