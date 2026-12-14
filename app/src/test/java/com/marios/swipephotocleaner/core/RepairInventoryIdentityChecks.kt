package com.marios.swipephotocleaner.core

/** Shared Date/Burst inventory identity negatives using exact synthetic rows. */
internal fun repairInventoryIdentityChecks(checkEqual: (Any?, Any?) -> Unit) {
    val source = RepairFileEvidence("content://media/external_primary/images/media/24", 24,
        "external_primary", "Pictures/Fixture/", "20200701_223000_001.jpg",
        "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
        "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
        921, 43, 106562, 1797092526032, "a".repeat(64))
    fun peer(id: Long, name: String) = source.copy(
        uri = "content://media/external_primary/images/media/$id", rowId = id,
        name = name, absolutePath = source.absolutePath.substringBeforeLast('/') + "/" + name,
        inode = source.inode + id)
    val sibling = peer(25, "20200701_223000_002.jpg")
    val collision = peer(26, "20200701_223000_001_saved.jpg")
    val rows = listOf(source, sibling, collision).associate { it.uri to it.name }
    val files = mapOf(sibling.uri to sibling, collision.uri to collision)
    val inventory = RepairInventory(rows.values.toSet(), rows, files)
    val burst = RepairRecoveryPlan(source, targetName = "20200701_223000_001_saved_2.jpg")
    val reindex = RepairRecoveryPlan(source, targetCaptureMs = 1593642600125)
    checkEqual(true, inventory.validFor(source))
    checkEqual(true, inventory.expectedAfter(burst) != null)
    // Equal bytes are valid for separate physical files; never equate hashes
    // with inode identity. Different versions or parents are not peers.
    for (changed in listOf(sibling.copy(version = "other"),
        sibling.copy(absolutePath = "/different/Pictures/Fixture/" + sibling.name),
        sibling.copy(device = source.device, inode = source.inode),
        sibling.copy(device = collision.device, inode = collision.inode))) {
        checkEqual(true, changed.valid())
        val bad = inventory.copy(protectedPeers = files + (sibling.uri to changed))
        checkEqual(false, bad.validFor(source))
        checkEqual(null, bad.expectedAfter(burst))
        checkEqual(null, RepairBurstBatch.create(listOf(RepairBurstStep(burst, RepairSnapshot(source, bad)))))
    }
    val unprotected = RepairInventory(setOf(source.name, "unrelated.png"),
        mapOf(source.uri to source.name, "content://media/external_primary/images/media/30" to "unrelated.png"))
    checkEqual(true, unprotected.validFor(source))
    checkEqual(unprotected, unprotected.expectedAfter(reindex))
    val metadata = (1..15).associate { "key$it" to "value$it" }
    checkEqual(true, reindexEvidenceFingerprint(reindex, unprotected, metadata) != null)
    for (key in listOf("content://media/external_primary/images/media/030",
        "content://media/external_primary/images/media/+30", "content://media/external_primary/images/media/0",
        "content://media/external_primary/images/media/-30", "content://media/external_primary/images/media/9223372036854775808",
        "content://media/external_primary/images/media/30?alias=1", "content://media/external_primary/images/media/30/",
        "content://media/external/images/media/30", "content://media/external_primary/video/media/30", "alias")) {
        val bad = unprotected.copy(indexedNames = mapOf(source.uri to source.name, key to "unrelated.png"))
        checkEqual(false, bad.validFor(source))
        checkEqual(null, bad.expectedAfter(reindex))
        checkEqual(null, reindexEvidenceFingerprint(reindex, bad, metadata))
    }
    checkEqual(false, inventory.validFor(source.copy(version = "")))
    checkEqual(false, distinctRepairFileIdentities(listOf(source, sibling, collision.copy(inode = sibling.inode))))
    checkEqual(true, distinctRepairFileIdentities(listOf(source, sibling, collision)))
    // Each selected frame may have its own additional collision candidate.
    // Individually valid reviews must not hide a physical alias in the union.
    val extraOne = peer(27, "20200701_223000_001_saved_extra.jpg")
    val extraTwo = peer(28, "20200701_223000_002_saved_extra.jpg")
    fun steps(extra: RepairFileEvidence): List<RepairBurstStep> {
        val all = listOf(source, sibling, collision, extraOne, extra)
        val names = all.associate { it.uri to it.name }
        return listOf(source, sibling).map { selected ->
            val peers = all.filter { it.uri != selected.uri &&
                BurstNames.protectedPeerName(selected.name, it.name) }.associateBy { it.uri }
            val scope = RepairInventory(names.values.toSet(), names, peers)
            val plan = RepairRecoveryPlan(selected, targetName =
                requireNotNull(RepairMutationPolicy.ungroupName(selected.name, scope.diskNames)))
            RepairBurstStep(plan, RepairSnapshot(selected, scope))
        }
    }
    val distinct = steps(extraTwo)
    checkEqual(true, RepairBurstBatch.create(distinct) != null)
    val aliased = steps(extraTwo.copy(inode = extraOne.inode))
    for (step in aliased) checkEqual(true, step.reviewed.inventory.expectedAfter(step.plan) != null)
    checkEqual(null, RepairBurstBatch.create(aliased))
}
