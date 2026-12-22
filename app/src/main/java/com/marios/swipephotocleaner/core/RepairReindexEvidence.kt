package com.marios.swipephotocleaner.core

import java.security.MessageDigest

/** Versioned equality evidence, not authorization or proof of provider quiescence.
 * Only provider-only reindex has unchanged directory and publication metadata.
 * Canonical length-prefixed UTF-16 code units distinguish null, empty, delimiters
 * and arbitrary Unicode; sorted collections make observation order irrelevant.
 * Persist only the digest alongside the exact original plan, never the consent. */
internal fun reindexEvidenceFingerprint(plan: RepairRecoveryPlan, inventory: RepairInventory,
    metadata: Map<String, String?>): String? {
    if (!plan.providerReindex || !plan.valid() || !inventory.validFor(plan.before) ||
        inventory.protectedPeers.isNotEmpty() || metadata.size != 15) return null
    val b = plan.before
    val fields = listOf(b.uri, b.rowId.toString(), b.volume, b.folder, b.name, b.absolutePath,
        b.mime, b.version, b.addedGeneration.toString(), b.generation.toString(), b.addedMs.toString(),
        b.captureMs?.toString(), b.modifiedMs.toString(), b.size.toString(), b.device.toString(),
        b.inode.toString(), b.mtimeMs.toString(), b.sha256, plan.targetCaptureMs?.toString())
    if (fields.any { it != null && it.length > 4096 } || inventory.diskNames.any { it.length > 1024 } ||
        inventory.indexedNames.any { (uri, name) -> uri.length > 256 || name.length > 1024 } ||
        metadata.any { (key, value) -> key.length > 256 || (value?.length ?: 0) > 4096 }) return null
    val digest = MessageDigest.getInstance("SHA-256")
    fun number(value: Int) {
        for (shift in 24 downTo 0 step 8) digest.update((value ushr shift).toByte())
    }
    fun field(value: String?) {
        number(value?.length ?: -1)
        value?.forEach { char ->
            digest.update((char.code ushr 8).toByte())
            digest.update(char.code.toByte())
        }
    }
    field("SwipePhotoCleaner/reindex-evidence/v1")
    number(fields.size)
    fields.forEach(::field)
    number(inventory.diskNames.size)
    inventory.diskNames.sorted().forEach(::field)
    number(inventory.indexedNames.size)
    inventory.indexedNames.toSortedMap().forEach { (uri, name) -> field(uri); field(name) }
    number(metadata.size)
    metadata.toSortedMap().forEach { (key, value) -> field(key); field(value) }
    return "v1:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun validReindexEvidenceFingerprint(value: String?): Boolean =
    value?.matches(Regex("v1:[0-9a-f]{64}")) == true

/** Readback must match the exact generation captured after the synchronous
 * provider return. A later reindex or unrelated row change is not the same
 * completed operation, even if the capture date happens to match. */
internal fun matchesReturnedReindex(plan: RepairRecoveryPlan, fingerprint: String?,
    returnedGeneration: Long?, observed: RepairSnapshot?, metadata: Map<String, String?>?,
    scannerMayBeOutstanding: Boolean): Boolean {
    if (!plan.providerReindex || !validReindexEvidenceFingerprint(fingerprint) ||
        returnedGeneration == null || returnedGeneration < plan.before.generation ||
        observed == null || metadata == null || observed.file.generation != returnedGeneration ||
        observeRepair(plan, observed.file, scannerMayBeOutstanding) != RepairObservation.INTENDED_STATE_OBSERVED)
        return false
    return reindexEvidenceFingerprint(plan, observed.inventory, metadata) == fingerprint
}

/** Bounded, read-only observation of the post-return filesystem witness.
 * Null is a failed identity/access/row observation, never a retry. Only
 * change of the explicitly permitted witness resets the quiet interval.
 * A quiet interval is not hash evidence or authorization for any write. */
internal suspend fun <T : Any> awaitReindexQuietWitness(nowMs: () -> Long,
    pause: suspend () -> Unit, observe: suspend () -> T?): Boolean {
    val started = nowMs()
    var witness = observe() ?: return false
    var last = nowMs()
    if (last < started || last - started >= 5_000L) return false
    var stableSince = last
    repeat(20) {
        pause()
        val current = observe() ?: return false
        val now = nowMs()
        if (now < last || now - started > 5_000L) return false
        if (current != witness) {
            witness = current
            stableSince = now
        }
        if (now - stableSince >= 1_500L) return true
        last = now
    }
    return false
}
