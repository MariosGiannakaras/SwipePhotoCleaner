package com.marios.swipephotocleaner.core

internal fun repairTimestampEvidenceChecks(checkEqual: (Any?, Any?) -> Unit) {
    val original = RepairFileEvidence("content://media/external_primary/images/media/24", 24,
        "external_primary", "Pictures/Fixture/", "20200701_223000_001.jpg",
        "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
        "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
        921, 43, 106562, 1797092526032, "a".repeat(64))
    val target = 1593642600125L
    val temporary = 1797092524032L
    val plan = RepairRecoveryPlan(original, target, temporary)
    val inventory = RepairInventory(setOf(original.name, "neighbor.jpg"),
        mapOf(original.uri to original.name, "content://media/external_primary/images/media/25" to "neighbor.jpg"))
    val reviewed = RepairSnapshot(original, inventory)
    val touched = reviewed.copy(file = original.copy(mtimeMs = temporary))
    val scanned = touched.copy(file = touched.file.copy(captureMs = target,
        modifiedMs = temporary / 1000L * 1000L, generation = 15))
    val restored = scanned.copy(file = scanned.file.copy(mtimeMs = original.mtimeMs))
    val final = reviewed.copy(file = original.copy(captureMs = target, generation = 16))
    val stages = listOf("PREPARED", "TOUCH_INTENT", "FIRST_SCAN_INTENT", "FIRST_SCAN_RETURNED",
        "RESTORE_INTENT", "RESTORE_SCAN_INTENT", "RESTORE_SCAN_RETURNED", "VERIFIED")
    val evidence = listOf(reviewed, reviewed, touched, scanned, scanned, restored, final, final)
    for (i in 0 until stages.lastIndex) {
        val previous = evidence[i]
        val observed = evidence[i + 1]
        val from = stages[i]
        val to = stages[i + 1]
        fun matches(p: RepairSnapshot = previous, o: RepairSnapshot = observed,
            r: RepairSnapshot = reviewed, candidate: RepairRecoveryPlan = plan,
            sourceStage: String = from, nextStage: String = to) =
            timestampTransitionMatches(candidate, r, p, o, sourceStage, nextStage)
        checkEqual(true, matches())
        checkEqual(false, matches(sourceStage = "REINDEX_INTENT"))
        checkEqual(false, matches(nextStage = "UNRESOLVED"))
        checkEqual(false, matches(candidate = plan.copy(temporaryMtimeMs = null)))
        checkEqual(false, matches(candidate = plan.copy(targetName = "other.jpg")))
        checkEqual(false, matches(r = reviewed.copy(file = original.copy(generation = 15))))
        val changedInventory = inventory.copy(diskNames = inventory.diskNames + "new.jpg")
        checkEqual(false, matches(p = previous.copy(inventory = changedInventory)))
        checkEqual(false, matches(o = observed.copy(inventory = changedInventory)))
        val badFiles = listOf(observed.file.copy(generation = previous.file.generation - 1),
            observed.file.copy(sha256 = "b".repeat(64)), observed.file.copy(inode = original.inode + 1),
            observed.file.copy(device = original.device + 1), observed.file.copy(version = "other"),
            observed.file.copy(addedGeneration = original.addedGeneration + 1),
            observed.file.copy(size = original.size + 1), observed.file.copy(name = "other.jpg",
                absolutePath = original.absolutePath.substringBeforeLast('/') + "/other.jpg"),
            observed.file.copy(mtimeMs = 1), observed.file.copy(modifiedMs = 1000),
            observed.file.copy(captureMs = target + 1))
        for (bad in badFiles) checkEqual(false, matches(o = observed.copy(file = bad)))
    }
    fun transition(p: RepairSnapshot, o: RepairSnapshot, from: String, to: String) =
        timestampTransitionMatches(plan, reviewed, p, o, from, to)
    val stillStale = touched.copy(file = touched.file.copy(generation = 15, modifiedMs = temporary / 1000L * 1000L))
    checkEqual(true, transition(touched, stillStale, "FIRST_SCAN_INTENT", "FIRST_SCAN_RETURNED"))
    checkEqual(false, transition(scanned, stillStale, "FIRST_SCAN_INTENT", "FIRST_SCAN_RETURNED"))
    checkEqual(false, transition(scanned, restored, "RESTORE_INTENT", "VERIFIED"))
    checkEqual(false, transition(scanned, restored.copy(file = restored.file.copy(captureMs = original.captureMs)),
        "RESTORE_INTENT", "RESTORE_SCAN_INTENT"))
    checkEqual(false, transition(scanned, scanned.copy(file = scanned.file.copy(generation = 16)),
        "FIRST_SCAN_RETURNED", "RESTORE_INTENT"))
    checkEqual(false, transition(restored, restored, "RESTORE_SCAN_INTENT", "RESTORE_SCAN_RETURNED"))
    checkEqual(false, transition(final, final.copy(file = final.file.copy(generation = 17)),
        "RESTORE_SCAN_RETURNED", "VERIFIED"))
}
