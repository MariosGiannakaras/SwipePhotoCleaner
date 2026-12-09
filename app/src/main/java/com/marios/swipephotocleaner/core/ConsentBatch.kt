package com.marios.swipephotocleaner.core

/** The durable pending row state at the moment an Android consent result is accepted. */
data class ConsentRow(
    val photoUri: String,
    val target: String,
    val destinationPath: String?,
    val operationState: String
)

/** Never apply a system approval to a changed or partially executed queue. */
object ConsentBatch {
    const val MAX_CONSENT_ITEMS = 2000

    /** Only nonempty batches within Android's consent limit can be submitted. */
    fun isWithinLimit(count: Int): Boolean = count in 1..MAX_CONSENT_ITEMS

    // Two SHA-256 digest lists with 2,000 entries would otherwise occupy
    // 500 KiB just for UTF-16 digest characters (before URI/Bundle overhead).
    // Store exact bytes, retaining the original ordering and every digest bit.
    private const val DIGEST_BYTES = 32
    private const val HEX = "0123456789abcdef"

    fun packFingerprints(fingerprints: List<String>): ByteArray {
        require(isWithinLimit(fingerprints.size))
        val packed = ByteArray(fingerprints.size * DIGEST_BYTES)
        fingerprints.forEachIndexed { index, digest ->
            require(digest.length == DIGEST_BYTES * 2)
            for (offset in 0 until DIGEST_BYTES) {
                val high = HEX.indexOf(digest[offset * 2])
                val low = HEX.indexOf(digest[offset * 2 + 1])
                require(high >= 0 && low >= 0)
                packed[index * DIGEST_BYTES + offset] = ((high shl 4) or low).toByte()
            }
        }
        return packed
    }

    /** Reject truncated, oversized or count-mismatched restored payloads. */
    fun unpackFingerprints(packed: ByteArray, count: Int): List<String>? {
        if (!isWithinLimit(count) || packed.size != count * DIGEST_BYTES) return null
        return List(count) { index ->
            buildString(DIGEST_BYTES * 2) {
                for (offset in 0 until DIGEST_BYTES) {
                    val byte = packed[index * DIGEST_BYTES + offset].toInt() and 0xff
                    append(HEX[byte ushr 4])
                    append(HEX[byte and 15])
                }
            }
        }
    }

    /** Bind consent to complete decision snapshots, not only URI/destination. */
    fun sameSnapshots(approved: Map<String, String>, current: Map<String, String>): Boolean =
        isWithinLimit(approved.size) && approved == current &&
            approved.values.all { digest -> digest.length == DIGEST_BYTES * 2 && digest.all { it in HEX } }

    fun isUnchanged(
        approvedUris: Set<String>,
        forTrash: Boolean,
        approvedDestination: String?,
        current: List<ConsentRow>
    ): Boolean {
        if (!isWithinLimit(approvedUris.size) || current.size != approvedUris.size ||
            (forTrash != (approvedDestination == null))) return false
        if (current.any { it.photoUri !in approvedUris ||
                (it.operationState != "pending" && it.operationState != "failed") }) return false
        if (current.map { it.photoUri }.toSet() != approvedUris) return false
        return if (forTrash) {
            current.all { it.target == "trash" && it.destinationPath == null }
        } else {
            approvedDestination != null && current.all {
                it.target == "folder" && it.destinationPath == approvedDestination
            }
        }
    }
}
