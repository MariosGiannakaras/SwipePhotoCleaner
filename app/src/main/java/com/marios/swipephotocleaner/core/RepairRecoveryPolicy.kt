package com.marios.swipephotocleaner.core

/** Evidence from independent, stable original-stream and direct-file reads.
 * Neither this value nor a persisted plan is an Android write authorization. */
internal data class RepairFileEvidence(
    val uri: String, val rowId: Long, val volume: String, val folder: String,
    val name: String, val absolutePath: String, val mime: String,
    val version: String, val addedGeneration: Long, val generation: Long,
    val addedMs: Long, val captureMs: Long?, val modifiedMs: Long,
    val size: Long, val device: Long, val inode: Long, val mtimeMs: Long,
    val sha256: String
) {
    fun valid(): Boolean = volume == "external_primary" && rowId > 0 &&
        uri == "content://media/$volume/images/media/$rowId" && mime == "image/jpeg" &&
        name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg") &&
        name.isNotBlank() && name.none { it == '/' || it == '\\' || it.isISOControl() } &&
        folder.isNotBlank() && !folder.startsWith('/') && folder.endsWith('/') &&
        folder.dropLast(1).split('/').all { it.isNotBlank() && it != "." && it != ".." && '\\' !in it && it.none(Char::isISOControl) } &&
        absolutePath.startsWith('/') && absolutePath.endsWith("/$folder$name") &&
        absolutePath.drop(1).split('/').all { it.isNotBlank() && it != "." && it != ".." } &&
        version.isNotBlank() && addedGeneration > 0 && generation >= addedGeneration &&
        addedMs > 0 && modifiedMs > 0 && modifiedMs % 1000L == 0L &&
        (captureMs == null || captureMs > 0) && size > 0 && device >= 0 && inode > 0 &&
        mtimeMs > 0 && sha256.matches(Regex("[0-9a-f]{64}"))

    /** Ignore changing indexed generation and the expected mutable fields only.
     * Device refers to the direct path, never the transient provider mount. */
    fun sameIncarnation(other: RepairFileEvidence): Boolean =
        uri == other.uri && rowId == other.rowId && volume == other.volume &&
            folder == other.folder && mime == other.mime && version == other.version &&
            addedGeneration == other.addedGeneration && addedMs == other.addedMs &&
            size == other.size && device == other.device && inode == other.inode && sha256 == other.sha256 &&
            generation <= other.generation
}

/** Immutable plan written before the first possible provider mutation. */
internal data class RepairRecoveryPlan(
    val before: RepairFileEvidence, val targetCaptureMs: Long? = null,
    val temporaryMtimeMs: Long? = null, val targetName: String? = null
) {
    // Null temporary time with a capture target denotes provider-only reindex.
    // Existing timestamp plans and persisted journal rows retain their meaning.
    val providerReindex: Boolean get() = targetCaptureMs != null && temporaryMtimeMs == null && targetName == null

    fun valid(): Boolean {
        if (!before.valid()) return false
        if (targetName != null) {
            // Exactly a recognized Samsung-style JPEG name and policy-generated suffix.
            // Directory occupancy must independently be verified immediately before a write.
            if (targetCaptureMs != null || temporaryMtimeMs != null || before.captureMs == null ||
                BurstNames.parse(before.name)?.sequence?.startsWith("samsung:") != true) return false
            val stem = before.name.substringBeforeLast('.')
            val ext = before.name.substringAfterLast('.')
            return (1..100).any { index ->
                targetName == stem + (if (index == 1) "_saved" else "_saved_$index") + ".$ext"
            } && targetName.toByteArray(Charsets.UTF_8).size <= 255 && BurstNames.parse(targetName) == null
        }
        val expected = targetCaptureMs ?: return false
        if (expected <= 0 || expected == before.captureMs || expected > before.mtimeMs) return false
        if (providerReindex) return true
        val temporary = temporaryMtimeMs ?: return false
        return temporary == RepairMutationPolicy.temporaryScanMtime(before.mtimeMs, before.modifiedMs, before.mtimeMs)
    }
}

internal enum class RepairObservation {
    UNRESOLVED, ORIGINAL_OBSERVED, TEMPORARY_MTIME_OBSERVED, INTENDED_STATE_OBSERVED
}

/** Observation only, never automatic retry/rollback, grant or proof of external Gallery.
 * The caller must additionally verify the exact inventory, current permissions,
 * no outstanding scanner, durable phase, and reconcile local state. */
internal fun observeRepair(plan: RepairRecoveryPlan, observed: RepairFileEvidence?,
    scannerMayBeOutstanding: Boolean): RepairObservation {
    if (scannerMayBeOutstanding || !plan.valid() || observed == null || !observed.valid() ||
        !plan.before.sameIncarnation(observed)) return RepairObservation.UNRESOLVED
    val before = plan.before
    if (observed == before) return RepairObservation.ORIGINAL_OBSERVED
    val targetName = plan.targetName
    if (targetName != null) {
        val targetPath = before.absolutePath.substringBeforeLast('/') + "/" + targetName
        return if (observed.name == targetName && observed.absolutePath == targetPath &&
            observed.captureMs == before.captureMs && observed.modifiedMs == before.modifiedMs &&
            observed.mtimeMs == before.mtimeMs) RepairObservation.INTENDED_STATE_OBSERVED
        else RepairObservation.UNRESOLVED
    }
    if (observed.name != before.name || observed.absolutePath != before.absolutePath) return RepairObservation.UNRESOLVED
    if (plan.providerReindex) return if (observed.mtimeMs == before.mtimeMs &&
        observed.modifiedMs == before.modifiedMs && observed.captureMs == plan.targetCaptureMs)
        RepairObservation.INTENDED_STATE_OBSERVED else RepairObservation.UNRESOLVED
    val temporary = requireNotNull(plan.temporaryMtimeMs)
    if (observed.mtimeMs == temporary &&
        (observed.captureMs == before.captureMs || observed.captureMs == plan.targetCaptureMs) &&
        (observed.modifiedMs == before.modifiedMs || observed.modifiedMs == temporary / 1000L * 1000L))
        return RepairObservation.TEMPORARY_MTIME_OBSERVED
    if (observed.mtimeMs == before.mtimeMs && observed.modifiedMs == before.modifiedMs &&
        observed.captureMs == plan.targetCaptureMs) return RepairObservation.INTENDED_STATE_OBSERVED
    return RepairObservation.UNRESOLVED
}
