package com.marios.swipephotocleaner.core

/**
 * Fail-closed source metadata guard before MediaStore receives a write request.
 * Dates are MediaStore DATE_MODIFIED values normalized to milliseconds.
 * This check does not replace byte-integrity verification after the move.
 */
data class QueuedMediaSource(
    val volume: String,
    val path: String,
    val name: String,
    val modifiedMs: Long?,
    val size: Long? = null,
    val generation: Long? = null
)

data class ObservedMediaSource(
    val volume: String,
    val path: String,
    val name: String,
    val modifiedMs: Long?,
    val trashed: Boolean,
    val size: Long? = null,
    val pending: Boolean = false,
    val generation: Long? = null
)

object MediaSafety {
    /** Trash executes inside the OS dialog; incomplete evidence must not authorize it. */
    fun rejectTrash(queued: QueuedMediaSource, observed: ObservedMediaSource): String? = when {
        observed.pending -> "Photo is still pending publication or editing."
        observed.trashed -> "Photo is already in system trash."
        observed.volume != queued.volume -> "Photo volume changed."
        observed.path != queued.path -> "Photo was moved externally."
        observed.name != queued.name -> "Photo was renamed since it was queued."
        queued.generation != null && queued.generation != observed.generation ->
            "Photo generation changed since it was queued. Remove and requeue before trashing."
        queued.modifiedMs == null || queued.modifiedMs <= 0L ||
            observed.modifiedMs == null || observed.modifiedMs <= 0L ||
            queued.size == null || queued.size <= 0L ||
            observed.size == null || observed.size <= 0L -> "Photo metadata is incomplete."
        queued.modifiedMs != observed.modifiedMs -> "Photo was modified since it was queued."
        queued.size != observed.size -> "Photo size changed since it was queued."
        else -> null
    }

    fun rejectMove(
        queued: QueuedMediaSource,
        observed: ObservedMediaSource,
        destination: String
    ): String? = when {
        observed.pending -> "Photo is still pending publication or editing."
        observed.trashed -> "Photo is already in system trash."
        observed.volume != queued.volume -> "Photo volume changed."
        observed.path != queued.path -> "Photo was moved externally; review its location."
        observed.name != queued.name -> "Photo was renamed since it was queued; review the selection."
        observed.path == destination -> "Photo already belongs to the destination."
        queued.generation != null && queued.generation != observed.generation ->
            "Photo generation changed since it was queued. Remove and requeue before moving."
        // A current row incarnation is not proof of unchanged content.
        // Match the complete source metadata required when queuing a move.
        queued.modifiedMs == null || queued.modifiedMs <= 0L ||
            observed.modifiedMs == null || observed.modifiedMs <= 0L ||
            queued.size == null || queued.size <= 0L ||
            observed.size == null || observed.size <= 0L -> "Photo metadata is incomplete."
        queued.modifiedMs != observed.modifiedMs ->
            "Photo was modified since it was queued. Remove and requeue before moving."
        queued.size != observed.size ->
            "Photo size changed since it was queued. Remove and requeue before moving."
        else -> null
    }
}
