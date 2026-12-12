package com.marios.swipephotocleaner.core

import java.util.Locale

/** Pure planning only; not permission, a provider write or proof of OEM ungrouping. */
internal object RepairMutationPolicy {
    private const val MAX_NAME_BYTES = 255
    private const val MAX_NAME_ATTEMPTS = 100

    /** Caller must inventory all file types in the exact directory and recheck collisions. */
    fun ungroupName(original: String, occupiedNames: Collection<String>): String? {
        if (BurstNames.parse(original) == null ||
            original.any { it == '/' || it == '\\' || it.isISOControl() }) return null
        val dot = original.lastIndexOf('.')
        if (dot <= 0) return null
        val stem = original.substring(0, dot)
        val extension = original.substring(dot)
        val occupied = occupiedNames.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        occupied.add(original.lowercase(Locale.ROOT))
        for (index in 1..MAX_NAME_ATTEMPTS) {
            val suffix = if (index == 1) "_saved" else "_saved_$index"
            val candidate = stem + suffix + extension
            if (candidate.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return null
            if (BurstNames.parse(candidate) == null &&
                candidate.lowercase(Locale.ROOT) !in occupied) return candidate
        }
        return null
    }

    /** Probe input only: distinct at whole-second precision, never a capture date.
     * Production callers must durably record and restore the original mtime. */
    fun temporaryScanMtime(originalMs: Long, indexedModifiedMs: Long?, nowMs: Long): Long? {
        if (originalMs <= 0 || nowMs <= 0 || originalMs > nowMs) return null
        for (seconds in 2L..5L) {
            val candidate = originalMs - seconds * 1000L
            if (candidate <= 0) continue
            if (candidate / 1000 != originalMs / 1000 &&
                (indexedModifiedMs == null || candidate / 1000 != indexedModifiedMs / 1000))
                return candidate
        }
        return null
    }
}
