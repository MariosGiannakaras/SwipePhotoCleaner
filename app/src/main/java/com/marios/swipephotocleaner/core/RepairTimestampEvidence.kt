package com.marios.swipephotocleaner.core

/** Evidence for the live timestamp strategy only. A successful writer or
 * scanner callback is necessary but does not prove what the provider now
 * indexes. Bind every forward stage to the exact preceding observation. */
internal fun timestampTransitionMatches(plan: RepairRecoveryPlan, reviewed: RepairSnapshot,
    previous: RepairSnapshot, observed: RepairSnapshot, from: String, to: String): Boolean {
    if (!plan.valid() || plan.temporaryMtimeMs == null || reviewed.file != plan.before ||
        !reviewed.inventory.validFor(plan.before) || previous.inventory != reviewed.inventory ||
        observed.inventory != reviewed.inventory) return false
    val original = plan.before
    val p = previous.file
    val o = observed.file
    fun sameFile(file: RepairFileEvidence): Boolean = file.valid() && original.sameIncarnation(file) &&
        file.name == original.name && file.absolutePath == original.absolutePath
    if (!sameFile(p) || !sameFile(o) || !p.sameIncarnation(o)) return false
    fun temporary(file: RepairFileEvidence) =
        observeRepair(plan, file, scannerMayBeOutstanding = false) == RepairObservation.TEMPORARY_MTIME_OBSERVED
    fun restored(file: RepairFileEvidence) = file.mtimeMs == original.mtimeMs &&
        file.captureMs in setOf(original.captureMs, plan.targetCaptureMs) &&
        file.modifiedMs in setOf(original.modifiedMs, plan.temporaryMtimeMs / 1000L * 1000L)
    fun intended(file: RepairFileEvidence) =
        observeRepair(plan, file, scannerMayBeOutstanding = false) == RepairObservation.INTENDED_STATE_OBSERVED
    return when (from to to) {
        "PREPARED" to "TOUCH_INTENT" -> previous == reviewed && observed == reviewed
        "TOUCH_INTENT" to "FIRST_SCAN_INTENT" -> previous == reviewed && temporary(o)
        "FIRST_SCAN_INTENT" to "FIRST_SCAN_RETURNED" -> temporary(p) && temporary(o) &&
            (p.captureMs != plan.targetCaptureMs || o.captureMs == p.captureMs)
        "FIRST_SCAN_RETURNED" to "RESTORE_INTENT" -> temporary(p) && observed == previous
        "RESTORE_INTENT" to "RESTORE_SCAN_INTENT" -> temporary(p) && restored(o) &&
            o.captureMs == p.captureMs && o.modifiedMs in setOf(original.modifiedMs, p.modifiedMs)
        "RESTORE_SCAN_INTENT" to "RESTORE_SCAN_RETURNED" -> restored(p) && intended(o)
        "RESTORE_SCAN_RETURNED" to "VERIFIED" -> intended(p) && observed == previous
        else -> false
    }
}
