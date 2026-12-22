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
    val reindex = date.copy(temporaryMtimeMs = null)
    expect(reindex, original, unchanged)
    expect(reindex, restored, intended)
    expect(reindex, restored, unknown, true)
    expect(reindex, touched, unknown)
    expect(reindex, restored.copy(generation = 13), unknown)
    expect(reindex, restored.copy(sha256 = "b".repeat(64)), unknown)
    expect(reindex, restored.copy(modifiedMs = touched.modifiedMs), unknown)
    expect(reindex, restored.copy(captureMs = expected + 1), unknown)
    expect(reindex, restored.copy(inode = 106563), unknown)
    expect(reindex, restored.copy(name = target), unknown)
    expect(reindex.copy(targetCaptureMs = null), original, unknown)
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

/** Exercise the actual pure orchestration with a deterministic fake port.
 * Fail every durable/physical boundary and reject stale/changed inventory. */
internal suspend fun repairExecutionChecks(checkEqual: (Any?, Any?) -> Unit) {
    val original = RepairFileEvidence("content://media/external_primary/images/media/24", 24,
        "external_primary", "Pictures/Fixture/", "20200701_223000_001.jpg",
        "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
        "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
        921, 43, 106562, 1797092526032, "a".repeat(64))
    val target = "20200701_223000_001_saved_2.jpg"
    val date = RepairRecoveryPlan(original, 1593642600125, 1797092524032)
    val burst = RepairRecoveryPlan(original, targetName = target)
    val inventory = RepairInventory(setOf(original.name, "neighbor.jpg"),
        mapOf(original.uri to original.name, "content://media/external_primary/images/media/25" to "neighbor.jpg"))
    val initial = RepairSnapshot(original, inventory)
    val reindex = date.copy(temporaryMtimeMs = null)
    // Exact, order-independent and bounded equality evidence; not permission.
    val metadata = (1..15).associate { "key$it" to if (it == 1) null else "value$it" }
    fun fingerprint(plan: RepairRecoveryPlan = reindex, observed: RepairInventory = inventory,
        fields: Map<String, String?> = metadata) = reindexEvidenceFingerprint(plan, observed, fields)
    val digest = requireNotNull(fingerprint())
    checkEqual(true, validReindexEvidenceFingerprint(digest))
    checkEqual(digest, fingerprint(observed = inventory.copy(
        diskNames = inventory.diskNames.reversed().toSet(),
        indexedNames = inventory.indexedNames.entries.reversed().associate { it.toPair() }),
        fields = metadata.entries.reversed().associate { it.toPair() }))
    for (key in metadata.keys) checkEqual(false, digest == fingerprint(fields = metadata + (key to "changed")))
    checkEqual(false, digest == fingerprint(fields = metadata + ("key1" to "")))
    checkEqual(false, fingerprint(fields = metadata + ("key1" to "a:b")) ==
        fingerprint(fields = metadata + ("key1" to "a\u0000b")))
    checkEqual(false, fingerprint(fields = metadata + ("key1" to "\uD800")) ==
        fingerprint(fields = metadata + ("key1" to "\uFFFD")))
    checkEqual(false, digest == fingerprint(plan = reindex.copy(targetCaptureMs = 1593642600126)))
    checkEqual(false, digest == fingerprint(plan = reindex.copy(before = original.copy(generation = 15))))
    checkEqual(false, digest == fingerprint(observed = inventory.copy(diskNames = inventory.diskNames + "other.jpg")))
    checkEqual(false, digest == fingerprint(observed = inventory.copy(indexedNames = mapOf(original.uri to original.name))))
    checkEqual(null, fingerprint(plan = date))
    checkEqual(null, fingerprint(plan = burst))
    checkEqual(null, fingerprint(fields = metadata - "key1"))
    checkEqual(null, fingerprint(fields = metadata + ("key1" to "x".repeat(4097))))
    checkEqual(null, fingerprint(observed = inventory.copy(diskNames = inventory.diskNames + "x".repeat(1025))))
    checkEqual(false, validReindexEvidenceFingerprint(null))
    checkEqual(false, validReindexEvidenceFingerprint("v2:" + digest.substring(3)))
    checkEqual(false, validReindexEvidenceFingerprint("v1:" + "g".repeat(64)))
    // Deterministic time/witness tests inside the existing exact test identity.
    // Only the allowed ctime witness may change; a missing/invalid identity
    // terminates the observation, and no late success crosses the budget.
    suspend fun quiet(samples: List<Pair<Long, String?>>): Boolean {
        var index = 0
        return awaitReindexQuietWitness(nowMs = { samples[index].first },
            pause = { index++ }, observe = { samples[index].second })
    }
    checkEqual(true, quiet(listOf(0L to "a", 750L to "a", 1_500L to "a")))
    checkEqual(true, quiet(listOf(0L to "a", 1_000L to "b", 2_000L to "b", 2_500L to "b")))
    checkEqual(false, quiet(listOf(0L to "a", 1_000L to null)))
    checkEqual(false, quiet(listOf(0L to null)))
    checkEqual(false, quiet(listOf(0L to "a", 5_001L to "a")))
    checkEqual(false, quiet(listOf(0L to "a", 1_000L to "b", 2_000L to "c",
        3_000L to "d", 4_000L to "e", 5_000L to "f", 5_250L to "f")))
    checkEqual(false, quiet(listOf(100L to "a", 99L to "a")))
    checkEqual(false, quiet(List(21) { it * 100L to if (it % 2 == 0) "a" else "b" }))
    val returned = initial.copy(file = original.copy(captureMs = reindex.targetCaptureMs, generation = 15))
    fun matches(plan: RepairRecoveryPlan = reindex, hash: String? = digest, generation: Long? = 15,
        observation: RepairSnapshot? = returned, fields: Map<String, String?>? = metadata,
        outstanding: Boolean = false) =
        matchesReturnedReindex(plan, hash, generation, observation, fields, outstanding)
    checkEqual(true, matches())
    checkEqual(false, matches(outstanding = true))
    checkEqual(false, matches(plan = date))
    checkEqual(false, matches(plan = burst))
    checkEqual(false, matches(hash = null))
    checkEqual(false, matches(hash = "v1:" + "b".repeat(64)))
    checkEqual(false, matches(generation = null))
    checkEqual(false, matches(generation = 14))
    checkEqual(false, matches(generation = 16))
    checkEqual(false, matches(observation = null))
    checkEqual(false, matches(fields = null))
    val returnedFile = returned.file
    for (changed in listOf(returnedFile.copy(captureMs = original.captureMs),
        returnedFile.copy(captureMs = null), returnedFile.copy(captureMs = reindex.targetCaptureMs!! + 1),
        returnedFile.copy(generation = 16), returnedFile.copy(generation = 14),
        returnedFile.copy(sha256 = "b".repeat(64)), returnedFile.copy(mtimeMs = original.mtimeMs + 1),
        returnedFile.copy(modifiedMs = original.modifiedMs + 1000), returnedFile.copy(size = original.size + 1),
        returnedFile.copy(inode = original.inode + 1), returnedFile.copy(device = original.device + 1),
        returnedFile.copy(addedGeneration = original.addedGeneration + 1),
        returnedFile.copy(addedMs = original.addedMs + 1), returnedFile.copy(version = "other"),
        returnedFile.copy(name = target), returnedFile.copy(absolutePath = original.absolutePath + ".jpg"),
        returnedFile.copy(uri = original.uri + "?alias=1"))) {
        checkEqual(false, matches(observation = returned.copy(file = changed)))
    }
    for (key in metadata.keys) checkEqual(false, matches(fields = metadata + (key to "changed")))
    checkEqual(false, matches(observation = returned.copy(inventory = inventory.copy(diskNames = inventory.diskNames + "other.jpg"))))
    checkEqual(false, matches(observation = returned.copy(inventory = inventory.copy(indexedNames = mapOf(original.uri to original.name)))))
    for (plan in listOf(date, burst, reindex)) {
        class Port(private val fail: String?, private val corrupt: Boolean = false,
            private val expireAt: String? = null, private val expireAfterWrite: Boolean = false) : RepairExecutionPort {
            var current = initial
            var stage = ""
            val actions = mutableListOf<String>()
            override suspend fun authorized() = fail != "authorization"
            override suspend fun initialReviewCurrent() = (expireAt == null || stage != expireAt) &&
                (!expireAfterWrite || actions.isEmpty())
            override suspend fun snapshot() = current
            override suspend fun prepare(): Boolean {
                if (fail == "PREPARED") return false
                stage = "PREPARED"
                return true
            }
            override suspend fun advance(from: String, to: String): Boolean {
                check(stage == from)
                if (fail == to) return false
                stage = to
                return true
            }
            override suspend fun setMtime(expected: RepairFileEvidence, millis: Long): Boolean {
                check(current.file == expected)
                check(stage == "TOUCH_INTENT" || stage == "RESTORE_INTENT")
                actions += stage
                if (fail == "write-" + stage) return false
                current = current.copy(file = expected.copy(mtimeMs = millis))
                return true
            }
            override suspend fun rename(expected: RepairFileEvidence, name: String): Boolean {
                check(stage == "RENAME_INTENT" && current.file == expected)
                actions += stage
                if (fail == "write-" + stage) return false
                current = RepairSnapshot(expected.copy(name = name,
                    absolutePath = expected.absolutePath.substringBeforeLast('/') + "/" + name,
                    generation = expected.generation + 1), requireNotNull(inventory.expectedAfter(plan)))
                if (corrupt) current = current.copy(inventory = current.inventory.copy(diskNames = setOf(name)))
                return true
            }
            override suspend fun reindex(expected: RepairFileEvidence): Boolean {
                check(plan.providerReindex && current.file == expected && stage == "REINDEX_INTENT")
                actions += stage
                if (fail == "write-" + stage) return false
                current = current.copy(file = expected.copy(captureMs = plan.targetCaptureMs,
                    generation = expected.generation + 1))
                if (corrupt) current = current.copy(file = current.file.copy(mtimeMs = expected.mtimeMs + 1))
                return true
            }
            override suspend fun scan(expected: RepairFileEvidence): Boolean {
                check(current.file == expected)
                check(stage == "FIRST_SCAN_INTENT" || stage == "RESTORE_SCAN_INTENT")
                actions += stage
                if (fail == "write-" + stage) return false
                current = current.copy(file = expected.copy(captureMs = plan.targetCaptureMs,
                    modifiedMs = expected.mtimeMs / 1000 * 1000, generation = expected.generation + 1))
                if (corrupt) current = current.copy(file = current.file.copy(sha256 = "b".repeat(64)))
                return true
            }
        }
        val success = Port(null)
        checkEqual(RepairExecutionResult.VERIFIED, executeRepairPlan(plan, initial, success))
        checkEqual("VERIFIED", success.stage)
        if (plan.providerReindex) checkEqual(listOf("REINDEX_INTENT"), success.actions)
        val boundaries = if (plan.targetName != null) listOf("RENAME_INTENT", "write-RENAME_INTENT", "RENAME_RETURNED", "VERIFIED")
            else if (plan.providerReindex) listOf("REINDEX_INTENT", "write-REINDEX_INTENT", "REINDEX_RETURNED", "VERIFIED")
            else listOf("TOUCH_INTENT", "write-TOUCH_INTENT", "FIRST_SCAN_INTENT", "write-FIRST_SCAN_INTENT",
                "FIRST_SCAN_RETURNED", "RESTORE_INTENT", "write-RESTORE_INTENT", "RESTORE_SCAN_INTENT",
                "write-RESTORE_SCAN_INTENT", "RESTORE_SCAN_RETURNED", "VERIFIED")
        for (fail in boundaries) {
            val port = Port(fail)
            checkEqual(RepairExecutionResult.UNRESOLVED, executeRepairPlan(plan, initial, port))
            checkEqual(false, port.stage == "VERIFIED")
            if (plan.targetName != null && fail == "VERIFIED") {
                checkEqual("RENAME_RETURNED", port.stage)
                checkEqual(listOf("RENAME_INTENT"), port.actions)
            }
        }
        for (fail in listOf("authorization", "PREPARED")) {
            val port = Port(fail)
            checkEqual(RepairExecutionResult.REFUSED, executeRepairPlan(plan, initial, port))
            checkEqual(emptyList<String>(), port.actions)
        }
        val firstIntent = when {
            plan.targetName != null -> "RENAME_INTENT"
            plan.providerReindex -> "REINDEX_INTENT"
            else -> "TOUCH_INTENT"
        }
        val expiredBeforePrepare = Port(null, expireAt = "")
        checkEqual(RepairExecutionResult.REFUSED, executeRepairPlan(plan, initial, expiredBeforePrepare))
        checkEqual("", expiredBeforePrepare.stage)
        checkEqual(emptyList<String>(), expiredBeforePrepare.actions)
        val expiredPrepared = Port(null, expireAt = "PREPARED")
        checkEqual(RepairExecutionResult.UNCHANGED, executeRepairPlan(plan, initial, expiredPrepared))
        checkEqual("UNCHANGED", expiredPrepared.stage)
        checkEqual(emptyList<String>(), expiredPrepared.actions)
        val expiredIntent = Port(null, expireAt = firstIntent)
        checkEqual(RepairExecutionResult.UNRESOLVED, executeRepairPlan(plan, initial, expiredIntent))
        checkEqual(firstIntent, expiredIntent.stage)
        checkEqual(emptyList<String>(), expiredIntent.actions)
        // Once a mutation starts, finish verification/restoration using live
        // URI authorization, not the original UI selection which may change.
        val finishing = Port(null, expireAfterWrite = true)
        checkEqual(RepairExecutionResult.VERIFIED, executeRepairPlan(plan, initial, finishing))
        checkEqual("VERIFIED", finishing.stage)
        checkEqual(success.actions, finishing.actions)
        val corrupt = Port(null, true)
        checkEqual(RepairExecutionResult.UNRESOLVED, executeRepairPlan(plan, initial, corrupt))
        checkEqual(false, corrupt.stage == "VERIFIED")
        val stale = Port(null).also { it.current = initial.copy(file = original.copy(generation = 15)) }
        checkEqual(RepairExecutionResult.REFUSED, executeRepairPlan(plan, initial, stale))
        checkEqual(emptyList<String>(), stale.actions)
    }
    checkEqual(null, inventory.copy(diskNames = inventory.diskNames + target.uppercase()).expectedAfter(burst))
    checkEqual(null, inventory.copy(indexedNames = inventory.indexedNames + ("alias" to original.name)).expectedAfter(burst))
    checkEqual(null, inventory.copy(diskNames = setOf(original.name)).expectedAfter(date))
    // Prior saved sibling frames remain protected even after they no longer
    // parse as originals. Name resemblance alone never proves a real burst.
    val savedSibling = "20200701_223000_003_saved_100.jpg"
    val sameBurst = "20200701_223000_002.jpg"
    val collision = "20200701_223000_001_saved_extra.JPG"
    val unrelated = "20200701_223001_002_saved.jpg"
    for (name in listOf(sameBurst, savedSibling, savedSibling.uppercase(), collision,
        "20200701_223000_004_saved.jpg", "20200701_223000_004_saved_2.jpg",
        "20200701_223000_004_saved_99.jpg"))
        checkEqual(true, BurstNames.protectedPeerName(original.name, name))
    for (name in listOf(unrelated, "20200701_223000_004_saved_01.jpg",
        "20200701_223000_004_saved_1.jpg", "20200701_223000_004_saved_101.jpg",
        "20200701_223000_004_saved.heic", "other.jpg"))
        checkEqual(false, BurstNames.protectedPeerName(original.name, name))
    checkEqual(false, BurstNames.protectedPeerName("other.jpg", sameBurst))
    checkEqual(null, BurstNames.parse(savedSibling))
    fun peerEvidence(id: Long, name: String) = original.copy(
        uri = "content://media/external_primary/images/media/$id", rowId = id,
        name = name, absolutePath = original.absolutePath.substringBeforeLast('/') + "/" + name,
        inode = original.inode + id)
    val protectedEvidence = listOf(peerEvidence(25, sameBurst), peerEvidence(26, savedSibling),
        peerEvidence(27, collision))
    val otherEvidence = peerEvidence(28, unrelated)
    val allEvidence = listOf(original) + protectedEvidence + otherEvidence
    val protectedInventory = RepairInventory(allEvidence.map { it.name }.toSet(),
        allEvidence.associate { it.uri to it.name }, protectedEvidence.associateBy { it.uri })
    val expectedRename = requireNotNull(protectedInventory.expectedAfter(burst))
    checkEqual(protectedInventory.protectedPeers, expectedRename.protectedPeers)
    checkEqual(protectedInventory.diskNames - original.name + target, expectedRename.diskNames)
    checkEqual(protectedInventory.indexedNames + (original.uri to target), expectedRename.indexedNames)
    for (peer in protectedEvidence) {
        checkEqual(null, protectedInventory.copy(protectedPeers =
            protectedInventory.protectedPeers - peer.uri).expectedAfter(burst))
        checkEqual(null, protectedInventory.copy(indexedNames = protectedInventory.indexedNames - peer.uri,
            protectedPeers = protectedInventory.protectedPeers - peer.uri).expectedAfter(burst))
    }
    checkEqual(null, protectedInventory.copy(protectedPeers = protectedInventory.protectedPeers +
        (otherEvidence.uri to otherEvidence)).expectedAfter(burst))
    checkEqual(null, protectedInventory.copy(diskNames = protectedInventory.diskNames +
        "20200701_223000_007_saved_2.jpg").expectedAfter(burst))
    checkEqual(null, protectedInventory.copy(diskNames = protectedInventory.diskNames +
        target.uppercase()).expectedAfter(burst))
    checkEqual(protectedInventory, protectedInventory.expectedAfter(date))
    repairBurstBatchChecks(checkEqual)
    repairInventoryIdentityChecks(checkEqual)
}

private fun repairBurstBatchChecks(checkEqual: (Any?, Any?) -> Unit) {
    fun frame(id: Long, name: String, folder: String = "Pictures/Fixture/") =
        RepairFileEvidence("content://media/external_primary/images/media/$id", id,
            "external_primary", folder, name, "/storage/emulated/0/$folder$name", "image/jpeg",
            "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
            921, 43, 106562 + id, 1797092526032, "a".repeat(64))
    val one = frame(24, "20200701_223000_001.jpg")
    val two = frame(25, "20200701_223000_002.jpg")
    val three = frame(26, "20200701_223000_003.jpg")
    val prior = frame(27, "20200701_223000_004_saved_2.jpg")
    val collision = frame(28, "20200701_223000_001_saved.jpg")
    val other = frame(29, "20200701_223001_001.jpg")
    val files = listOf(one, two, three, prior, collision, other)
    fun step(source: RepairFileEvidence, all: List<RepairFileEvidence> = files): RepairBurstStep {
        val disk = all.map { it.name }.toSet()
        val indexed = all.associate { it.uri to it.name }
        val peers = all.filter { it.uri != source.uri &&
            BurstNames.protectedPeerName(source.name, it.name) }.associateBy { it.uri }
        val inventory = RepairInventory(disk, indexed, peers)
        val plan = RepairRecoveryPlan(source,
            targetName = requireNotNull(RepairMutationPolicy.ungroupName(source.name, disk)))
        return RepairBurstStep(plan, RepairSnapshot(source, inventory))
    }
    fun returned(step: RepairBurstStep): RepairSnapshot {
        val b = step.plan.before
        val target = requireNotNull(step.plan.targetName)
        return RepairSnapshot(b.copy(name = target,
            absolutePath = b.absolutePath.substringBeforeLast('/') + "/" + target,
            generation = b.generation + 1), requireNotNull(step.reviewed.inventory.expectedAfter(step.plan)))
    }
    val first = step(one)
    val second = step(two)
    val third = step(three)
    checkEqual("20200701_223000_001_saved_2.jpg", first.plan.targetName)
    val all = requireNotNull(RepairBurstBatch.create(listOf(first, second, third)))
    val initial = requireNotNull(all.stateAfter(emptyList()))
    checkEqual(first, initial.next)
    checkEqual(setOf(one.uri, two.uri, three.uri, prior.uri, collision.uri), initial.trackedFiles.keys)
    val afterFirst = returned(first)
    val next = requireNotNull(requireNotNull(all.stateAfter(listOf(afterFirst))).next)
    checkEqual(second.plan, next.plan)
    checkEqual(afterFirst.file, next.reviewed.inventory.protectedPeers[one.uri])
    checkEqual(prior, next.reviewed.inventory.protectedPeers[prior.uri])
    val afterSecond = returned(next)
    val last = requireNotNull(requireNotNull(all.stateAfter(listOf(afterFirst, afterSecond))).next)
    checkEqual(third.plan, last.plan)
    checkEqual(afterFirst.file, last.reviewed.inventory.protectedPeers[one.uri])
    checkEqual(afterSecond.file, last.reviewed.inventory.protectedPeers[two.uri])
    checkEqual(false, last.reviewed.inventory.protectedPeers.values.any { BurstNames.parse(it.name) != null })
    val afterThird = returned(last)
    val done = requireNotNull(all.stateAfter(listOf(afterFirst, afterSecond, afterThird)))
    checkEqual(null, done.next)
    checkEqual(files.size, done.indexedNames.size)
    checkEqual(files.size, done.diskNames.size)
    checkEqual(prior, done.trackedFiles[prior.uri])
    checkEqual(collision, done.trackedFiles[collision.uri])
    checkEqual(other.name, done.indexedNames[other.uri])
    checkEqual(null, all.stateAfter(listOf(afterSecond)))
    checkEqual(null, all.stateAfter(listOf(afterFirst, afterSecond, afterThird, afterThird)))
    for (changed in listOf(afterFirst.file.copy(sha256 = "b".repeat(64)),
        afterFirst.file.copy(mtimeMs = one.mtimeMs + 1),
        afterFirst.file.copy(captureMs = one.captureMs!! + 1),
        afterFirst.file.copy(inode = one.inode + 1),
        afterFirst.file.copy(generation = one.generation - 1))) {
        checkEqual(null, all.stateAfter(listOf(afterFirst.copy(file = changed))))
    }
    checkEqual(null, all.stateAfter(listOf(afterFirst.copy(inventory = afterFirst.inventory.copy(
        protectedPeers = afterFirst.inventory.protectedPeers - two.uri)))))
    checkEqual(null, all.stateAfter(listOf(afterFirst.copy(inventory = afterFirst.inventory.copy(
        diskNames = afterFirst.inventory.diskNames + "unexpected.jpg")))))
    val subset = requireNotNull(RepairBurstBatch.create(listOf(first, third)))
    val subsetLast = requireNotNull(requireNotNull(subset.stateAfter(listOf(afterFirst))).next)
    checkEqual(third.plan, subsetLast.plan)
    checkEqual(two, subsetLast.reviewed.inventory.protectedPeers[two.uri])
    val subsetDone = requireNotNull(subset.stateAfter(listOf(afterFirst, returned(subsetLast))))
    checkEqual(null, subsetDone.next)
    checkEqual(two, subsetDone.trackedFiles[two.uri])
    checkEqual(two.name, subsetDone.indexedNames[two.uri])
    val single = requireNotNull(RepairBurstBatch.create(listOf(first)))
    checkEqual(null, requireNotNull(single.stateAfter(listOf(afterFirst))).next)
    checkEqual(null, RepairBurstBatch.create(emptyList()))
    checkEqual(null, RepairBurstBatch.create(listOf(first, first)))
    checkEqual(null, RepairBurstBatch.create(listOf(first, step(other))))
    checkEqual(null, RepairBurstBatch.create(listOf(first, second.copy(reviewed =
        second.reviewed.copy(inventory = second.reviewed.inventory.copy(diskNames =
            second.reviewed.inventory.diskNames + "unexpected.jpg"))))))
    checkEqual(null, RepairBurstBatch.create(listOf(first, second.copy(reviewed =
        second.reviewed.copy(inventory = second.reviewed.inventory.copy(protectedPeers =
            second.reviewed.inventory.protectedPeers + (one.uri to one.copy(sha256 = "b".repeat(64)))))))))
    checkEqual(null, RepairBurstBatch.create(listOf(first.copy(plan =
        first.plan.copy(targetName = "20200701_223000_001_saved_3.jpg")))))
    val onlyLast = listOf(three, prior, collision, other)
    checkEqual(null, RepairBurstBatch.create(listOf(step(three, onlyLast))))
    val duplicate = frame(30, "20200701_223000_002.JPG")
    checkEqual(null, RepairBurstBatch.create(listOf(step(one, files + duplicate))))
    val differentFolder = frame(30, "20200701_223000_005.jpg", "Pictures/Other/")
    checkEqual(null, RepairBurstBatch.create(listOf(step(one, files + differentFolder))))
}
