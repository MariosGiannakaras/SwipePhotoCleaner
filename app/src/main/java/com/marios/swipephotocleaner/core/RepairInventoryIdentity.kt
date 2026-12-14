package com.marios.swipephotocleaner.core

/** A directory observation may contain other image types, but every indexed
 * key must identify a canonical image row on the selected volume. A protected
 * peer must belong to the same actual directory and database incarnation.
 * Distinct rows/names alone do not prove distinct physical files. */
internal fun repairInventoryIdentitiesMatch(source: RepairFileEvidence,
    indexedNames: Map<String, String>, protectedPeers: Map<String, RepairFileEvidence>): Boolean {
    if (!source.valid()) return false
    val prefix = "content://media/${source.volume}/images/media/"
    if (indexedNames.keys.any { key ->
            !key.startsWith(prefix) || key.removePrefix(prefix).let { id ->
                id.toLongOrNull()?.let { it <= 0L || it.toString() != id } != false
            }
        }) return false
    val parent = source.absolutePath.substringBeforeLast('/')
    return protectedPeers.values.all {
        it.version == source.version && it.absolutePath.substringBeforeLast('/') == parent
    } && distinctRepairFileIdentities(protectedPeers.values + source)
}

/** A batch can include distinct collision sets; check their complete union. */
internal fun distinctRepairFileIdentities(files: Collection<RepairFileEvidence>): Boolean {
    val identities = HashSet<Pair<Long, Long>>()
    return files.all { identities.add(it.device to it.inode) }
}
