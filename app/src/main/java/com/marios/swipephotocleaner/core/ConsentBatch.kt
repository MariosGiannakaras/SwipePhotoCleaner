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

    /** Bind consent to complete decision snapshots, not only URI/destination. */
    fun sameSnapshots(approved: Map<String, String>, current: Map<String, String>): Boolean =
        isWithinLimit(approved.size) && approved == current && approved.values.all { it.length == 64 }

    fun isUnchanged(
        approvedUris: Set<String>,
        forTrash: Boolean,
        approvedDestination: String?,
        current: List<ConsentRow>
    ): Boolean {
        if (!isWithinLimit(approvedUris.size) || current.size != approvedUris.size) return false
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
