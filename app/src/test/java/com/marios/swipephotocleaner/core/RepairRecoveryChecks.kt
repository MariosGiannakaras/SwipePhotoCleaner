package com.marios.swipephotocleaner.core

internal fun recoveryObservationChecks(checkEqual: (RepairObservation, RepairObservation) -> Unit) {
    val original = RepairFileEvidence("content://media/external_primary/images/media/24", 24,
        "external_primary", "Pictures/Fixture/", "20200701_223000_001.jpg",
        "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
        "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
        921, 43, 106562, 1797092526032, "a".repeat(64))
    val expected = 1593642600125L
    val temporary = 1797092524032L
    val date = RepairRecoveryPlan(original, expected, temporary)
    val target = "20200701_223000_001_saved_2.jpg"
    val burst = RepairRecoveryPlan(original, targetName = target)
    fun expect(plan: RepairRecoveryPlan, observed: RepairFileEvidence?, result: RepairObservation,
        scannerOutstanding: Boolean = false) = checkEqual(result, observeRepair(plan, observed, scannerOutstanding))
    val unknown = RepairObservation.UNRESOLVED
    val unchanged = RepairObservation.ORIGINAL_OBSERVED
    val partial = RepairObservation.TEMPORARY_MTIME_OBSERVED
    val intended = RepairObservation.INTENDED_STATE_OBSERVED
    expect(date, original, unchanged)
    expect(date, original, unknown, true)
    expect(date, null, unknown)
    expect(date, original.copy(mtimeMs = temporary), partial)
    val touched = original.copy(mtimeMs = temporary, modifiedMs = temporary / 1000 * 1000,
        captureMs = expected, generation = 15)
    expect(date, touched, partial)
    expect(date, touched, unknown, true)
    val restored = original.copy(captureMs = expected, generation = 16)
    expect(date, restored, intended)
    expect(date, restored, unknown, true)
    expect(date, restored.copy(modifiedMs = touched.modifiedMs), unknown)
    expect(date, restored.copy(captureMs = expected + 1), unknown)
    expect(date, restored.copy(mtimeMs = temporary + 1), unknown)
    expect(date, restored.copy(generation = 13), unknown)
    expect(date, restored.copy(sha256 = "b".repeat(64)), unknown)
    expect(date, restored.copy(inode = 106563), unknown)
    expect(date, restored.copy(device = 44), unknown)
    expect(date, restored.copy(addedGeneration = 13), unknown)
    expect(date, restored.copy(addedMs = original.addedMs + 1000), unknown)
    expect(date, restored.copy(version = "changed"), unknown)
    expect(date, restored.copy(size = 922), unknown)
    expect(date, original.copy(generation = 16), unknown)
    expect(date.copy(temporaryMtimeMs = temporary - 1), restored, unknown)
    expect(date.copy(targetCaptureMs = original.captureMs), original, unknown)
    expect(date.copy(targetName = target), original, unknown)
    expect(burst, original, unchanged)
    val renamed = original.copy(name = target,
        absolutePath = original.absolutePath.substringBeforeLast('/') + "/" + target, generation = 15)
    expect(burst, renamed, intended)
    expect(burst, renamed.copy(absolutePath = original.absolutePath), unknown)
    expect(burst, renamed.copy(captureMs = expected), unknown)
    expect(burst, renamed.copy(modifiedMs = original.modifiedMs - 1000), unknown)
    expect(burst, renamed.copy(mtimeMs = temporary), unknown)
    expect(burst, renamed.copy(sha256 = "b".repeat(64)), unknown)
    expect(burst.copy(targetName = "other.jpg"), renamed, unknown)
    expect(burst.copy(targetName = "20200701_223000_001_saved_101.jpg"), renamed, unknown)
    expect(burst.copy(before = original.copy(captureMs = null)), renamed, unknown)
    expect(burst.copy(before = original.copy(mime = "image/heic")), renamed, unknown)
    expect(burst.copy(before = original.copy(volume = "other")), renamed, unknown)
    expect(burst.copy(before = original.copy(folder = "Pictures/../Fixture/")), renamed, unknown)
    expect(burst.copy(before = original.copy(uri = original.uri + "?alias=1")), renamed, unknown)
}
