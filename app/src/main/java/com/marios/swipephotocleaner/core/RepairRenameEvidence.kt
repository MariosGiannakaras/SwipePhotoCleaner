package com.marios.swipephotocleaner.core

import java.security.MessageDigest

/** Durable read-only proof of a successful synchronous rename return. The
 * exact tracked union includes collision candidates outside this frame's peer
 * set. Persist canonical row IDs and a digest, not a grant or a write request.
 * Device/inode stay in the digest: a changed mount is never inferred safe. */
internal fun renameReceiptPeerUris(plan: RepairRecoveryPlan, receipt: String?): Set<String>? {
    if (plan.targetName == null || !plan.valid() || receipt == null || receipt.length > 2700) return null
    val parts = receipt.split(':', limit = 3)
    if (parts.size != 3 || parts[0] != "rename-v1" || !parts[1].matches(Regex("[0-9a-f]{64}"))) return null
    val ids = if (parts[2].isEmpty()) emptyList() else parts[2].split(',').map {
        it.toLongOrNull()?.takeIf { id -> id > 0 && id.toString() == it } ?: return null
    }
    if (ids.size !in 1..127 || ids != ids.distinct().sorted() || plan.before.rowId in ids) return null
    return ids.mapTo(linkedSetOf()) { "content://media/${plan.before.volume}/images/media/$it" }
}

private fun renameReceiptFields(e: RepairFileEvidence) = listOf(e.uri, e.rowId.toString(), e.volume, e.folder, e.name,
    e.absolutePath, e.mime, e.version, e.addedGeneration.toString(), e.generation.toString(),
    e.addedMs.toString(), e.captureMs?.toString(), e.modifiedMs.toString(), e.size.toString(),
    e.device.toString(), e.inode.toString(), e.mtimeMs.toString(), e.sha256)

private fun renameReceiptInputsValid(plan: RepairRecoveryPlan, observed: RepairSnapshot,
    peers: Map<String, RepairFileEvidence>, metadata: Map<String, Map<String, String?>>): Boolean {
    val file = observed.file
    val inventory = observed.inventory
    if (!plan.valid() || plan.targetName == null || !inventory.validFor(file) || peers.size !in 1..127 || file.uri in peers ||
        inventory.protectedPeers.any { (uri, evidence) -> peers[uri] != evidence } ||
        !distinctRepairFileIdentities(peers.values + file)) return false
    val related = inventory.indexedNames.filter { (uri, name) ->
        uri != file.uri && BurstNames.protectedPeerName(plan.before.name, name)
    }
    if (related.keys != inventory.protectedPeers.keys || related.values.toSet() !=
        inventory.diskNames.filter { it != file.name && BurstNames.protectedPeerName(plan.before.name, it) }.toSet()) return false
    val parent = file.absolutePath.substringBeforeLast('/')
    if (peers.any { (uri, peer) -> uri != peer.uri || !peer.valid() ||
            peer.volume != file.volume || peer.version != file.version ||
            peer.absolutePath.substringBeforeLast('/') != parent || peer.folder != file.folder ||
            inventory.indexedNames[uri] != peer.name }) return false
    val files = peers + (file.uri to file)
    if (metadata.keys != files.keys || metadata.values.any { it.size != 15 }) return false
    if ((files.values + plan.before).any { renameReceiptFields(it).any { v -> v != null && v.length > 4096 } } ||
        inventory.diskNames.any { it.length > 1024 } ||
        inventory.indexedNames.any { (uri, name) -> uri.length > 256 || name.length > 1024 } ||
        metadata.values.any { row -> row.any { (key, value) -> key.length > 256 || (value?.length ?: 0) > 4096 } }) return false
    return true
}

/** Before any write, refuse input that cannot be recorded by the receipt.
 * This is only a bounds/shape check; no projected state is persisted. */
internal fun renameReceiptFits(plan: RepairRecoveryPlan, reviewed: RepairSnapshot,
    peers: Map<String, RepairFileEvidence>, metadata: Map<String, Map<String, String?>>): Boolean =
    reviewed.file == plan.before && reviewed.inventory.expectedAfter(plan) != null &&
        plan.targetName?.let { plan.before.absolutePath.substringBeforeLast('/').length + 1 + it.length <= 4096 } == true &&
        renameReceiptInputsValid(plan, reviewed, peers, metadata)

internal fun renameReturnedReceipt(plan: RepairRecoveryPlan, observed: RepairSnapshot,
    peers: Map<String, RepairFileEvidence>, metadata: Map<String, Map<String, String?>>): String? {
    val file = observed.file
    val inventory = observed.inventory
    if (observeRepair(plan, file, false) != RepairObservation.INTENDED_STATE_OBSERVED ||
        plan.before.name in inventory.diskNames || !renameReceiptInputsValid(plan, observed, peers, metadata)) return null
    val files = peers + (file.uri to file)
    val ids = peers.values.map { it.rowId }.sorted().joinToString(",")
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
    field("SwipePhotoCleaner/rename-returned/v1")
    renameReceiptFields(plan.before).forEach(::field)
    field(plan.targetName)
    number(inventory.diskNames.size)
    inventory.diskNames.sorted().forEach(::field)
    number(inventory.indexedNames.size)
    inventory.indexedNames.toSortedMap().forEach { (uri, name) -> field(uri); field(name) }
    number(inventory.protectedPeers.size)
    inventory.protectedPeers.keys.sorted().forEach(::field)
    number(files.size)
    files.toSortedMap().forEach { (uri, evidence) ->
        field(uri)
        renameReceiptFields(evidence).forEach(::field)
        val row = metadata.getValue(uri)
        number(row.size)
        row.toSortedMap().forEach { (key, value) -> field(key); field(value) }
    }
    return "rename-v1:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) } + ":" + ids
}
