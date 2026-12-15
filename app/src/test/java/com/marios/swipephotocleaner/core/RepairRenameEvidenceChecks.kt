package com.marios.swipephotocleaner.core

internal fun repairRenameEvidenceChecks(checkEqual: (Any?, Any?) -> Unit) {
    val source = RepairFileEvidence("content://media/external_primary/images/media/24", 24,
        "external_primary", "Pictures/Fixture/", "20200701_223000_001.jpg",
        "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
        "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
        921, 43, 106562, 1797092526032, "a".repeat(64))
    fun sibling(id: Long, name: String) = source.copy(
        uri = "content://media/external_primary/images/media/$id", rowId = id,
        name = name, absolutePath = source.absolutePath.substringBeforeLast('/') + "/" + name,
        inode = source.inode + id)
    val related = sibling(25, "20200701_223000_002.jpg")
    val outside = sibling(26, "20200701_223000_002_saved_extra.jpg")
    val target = "20200701_223000_001_saved.jpg"
    val plan = RepairRecoveryPlan(source, targetName = target)
    val renamed = source.copy(name = target,
        absolutePath = source.absolutePath.substringBeforeLast('/') + "/" + target, generation = 15)
    val all = listOf(renamed, related, outside)
    val inventory = RepairInventory(all.map { it.name }.toSet(), all.associate { it.uri to it.name },
        mapOf(related.uri to related))
    val snapshot = RepairSnapshot(renamed, inventory)
    val peers = mapOf(related.uri to related, outside.uri to outside)
    val metadata = all.associate { e -> e.uri to (1..15).associate { "key$it" to if (it == 2) null else e.name } }
    fun receipt(observed: RepairSnapshot = snapshot, files: Map<String, RepairFileEvidence> = peers,
        rows: Map<String, Map<String, String?>> = metadata) = renameReturnedReceipt(plan, observed, files, rows)
    val initial = RepairSnapshot(source, inventory.copy(diskNames = inventory.diskNames - target + source.name,
        indexedNames = inventory.indexedNames + (source.uri to source.name)))
    checkEqual(true, renameReceiptFits(plan, initial, peers, metadata))
    checkEqual(false, renameReceiptFits(plan, initial, peers - related.uri, metadata - related.uri))
    checkEqual(false, renameReceiptFits(plan, initial.copy(inventory = initial.inventory.copy(
        diskNames = initial.inventory.diskNames + target)), peers, metadata))
    checkEqual(false, renameReceiptFits(plan, initial, peers, metadata + (source.uri to
        (metadata.getValue(source.uri) + ("key2" to "x".repeat(4097))))))
    val proof = requireNotNull(receipt())
    checkEqual(peers.keys, renameReceiptPeerUris(plan, proof))
    checkEqual(proof, receipt(snapshot.copy(inventory = inventory.copy(
        diskNames = inventory.diskNames.reversed().toSet(), indexedNames = inventory.indexedNames.toList().reversed().toMap())),
        peers.toList().reversed().toMap(), metadata.toList().reversed().toMap()))
    fun different(value: String?) = checkEqual(false, value == proof)
    for (changed in listOf(renamed.copy(generation = 16), renamed.copy(device = 44),
        renamed.copy(inode = 1), renamed.copy(sha256 = "b".repeat(64)), renamed.copy(mtimeMs = renamed.mtimeMs + 1),
        renamed.copy(captureMs = renamed.captureMs!! + 1))) different(receipt(snapshot.copy(file = changed)))
    different(receipt(snapshot.copy(inventory = inventory.copy(diskNames = inventory.diskNames + "new.txt"))))
    different(receipt(files = peers + (outside.uri to outside.copy(sha256 = "c".repeat(64)))))
    different(receipt(rows = metadata + (outside.uri to (metadata.getValue(outside.uri) + ("key2" to "")))))
    checkEqual(null, receipt(files = peers - related.uri, rows = metadata - related.uri))
    checkEqual(null, receipt(snapshot.copy(inventory = inventory.copy(protectedPeers = emptyMap()))))
    checkEqual(null, receipt(files = peers + (outside.uri to outside.copy(inode = related.inode))))
    checkEqual(null, receipt(rows = metadata - outside.uri))
    checkEqual(null, receipt(snapshot.copy(inventory = inventory.copy(diskNames = inventory.diskNames + source.name))))
    checkEqual(null, receipt(snapshot.copy(file = source)))
    val prefix = proof.substringBeforeLast(':') + ':'
    for (bad in listOf(null, "", "bad", prefix, prefix + "24,25", prefix + "25,25", prefix + "26,25",
        prefix + "025,26", prefix + "25,9223372036854775808", prefix + "25,-1", prefix + "25,",
        prefix + (100L..227L).joinToString(","), proof.replace("rename-v1", "rename-v2")))
        checkEqual(null, renameReceiptPeerUris(plan, bad))
    checkEqual(null, renameReceiptPeerUris(RepairRecoveryPlan(source, targetCaptureMs = 1593642600125), proof))
}
