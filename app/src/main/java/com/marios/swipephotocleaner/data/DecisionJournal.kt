package com.marios.swipephotocleaner.data

import androidx.room.Entity
import androidx.room.Embedded
import androidx.room.Index
import androidx.room.PrimaryKey
import java.security.MessageDigest

/** A local classification event is never a receipt for a provider mutation.
 * The snapshot hash is length-framed so unusual file names cannot alias fields.
 */
@Entity(tableName = "decision_events", indices = [Index(value = ["photoUri", "state"]), Index(value = ["state", "id"]), Index(value = ["decisionBatchId"])])
data class DecisionEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val photoUri: String,
    val identity: String,
    val action: String, // keep, defer, folder, trash
    val expectedQueue: String?,
    val modeKey: String?,
    val previousCaptureMs: Long?,
    val previousId: Long?,
    val previousVolume: String?,
    val expectedCaptureMs: Long?,
    val expectedId: Long?,
    val expectedVolume: String?,
    val createdAt: Long,
    val state: String = "active", // active, undone, invalid, revisited
    // Only an automatic post-move Keep retains the original intentional order.
    val undoOrderId: Long? = null,
    val decisionBatchId: String? = null
) {
    fun expectedCursor(): SortProgress? = if (modeKey != null && expectedCaptureMs != null && expectedId != null)
        SortProgress(modeKey, expectedCaptureMs, expectedId, expectedVolume) else null
    fun previousCursor(): SortProgress? = if (modeKey != null && previousCaptureMs != null && previousId != null)
        SortProgress(modeKey, previousCaptureMs, previousId, previousVolume) else null
}

/** A confirmed local correction may restore the previous local state only.
 * A completed provider operation invalidates its active event, not a physical undo. */
@Entity(tableName = "decision_predecessors")
data class DecisionPredecessor(
    @PrimaryKey val eventId: Long,
    val priorEventId: Long?,
    val priorReviewedAt: Long?,
    @Embedded(prefix = "prior_") val priorQueue: PendingDecision?
)

fun PendingDecision.matchesSource(photo: GalleryPhoto): Boolean =
    photoUri == photo.uri.toString() && sourceVersion != null && sourceVersion == photo.databaseVersion &&
        sourceAddedGeneration != null && sourceAddedGeneration == photo.addedGeneration && sourceSize != null && photo.sizeKnown && sourceSize == photo.size &&
        (sourceGeneration == null || sourceGeneration == photo.generation) &&
        modifiedMs != null && modifiedMs == photo.modifiedMs && originalPath == photo.path &&
        originalName == photo.name && captureMs == photo.captureMs && sourceVolume == photo.volume

enum class LocalUndoResult { RESTORED, CURSOR_UNCHANGED, STALE, UNAVAILABLE }

private fun fingerprint(vararg fields: Any?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fields.forEach { field ->
        val bytes = field?.toString()?.toByteArray(Charsets.UTF_8)
        if (bytes == null) digest.update("-1:".toByteArray(Charsets.UTF_8))
        else {
            digest.update("${bytes.size}:".toByteArray(Charsets.UTF_8))
            digest.update(bytes)
        }
    }
    val chars = "0123456789abcdef"
    return buildString(64) { digest.digest().forEach { byte ->
        val value = byte.toInt() and 0xff
        append(chars[value ushr 4]); append(chars[value and 15])
    } }
}

fun GalleryPhoto.decisionIdentity(): String = fingerprint(uri, id, volume, path, name, captureMs,
    modifiedMs, size, generation, kind.name, durationMs, databaseVersion, addedGeneration)

fun GalleryPhoto.hasDecisionIdentity(): Boolean = !databaseVersion.isNullOrBlank() &&
    addedGeneration?.let { it > 0 } == true && (generation?.let { it > 0 } == true ||
        (sizeKnown && size > 0 && modifiedMs?.let { it > 0 } == true))

/** Physical decisions must be revalidatable as exact queue snapshots.
 * Keep/defer can still use a generation-backed identity with unknown size. */
fun GalleryPhoto.hasQueueIdentity(): Boolean = hasDecisionIdentity() &&
    sizeKnown && size > 0L && modifiedMs?.let { it > 0L } == true

fun PendingDecision.decisionFingerprint(): String {
    val original = arrayOf<Any?>(photoUri, destinationPath, target, originalPath, sourceVolume,
        originalName, captureMs, modifiedMs, sourceSize, expectedName,
        expectedSha256, operationState, errorMessage, queuedAt)
    // Historical events and predecessor snapshots must retain their exact v10
    // fingerprint when the migration cannot supply a generation.
    return if (sourceVersion != null || sourceAddedGeneration != null)
        fingerprint(*original, sourceGeneration, sourceVersion, sourceAddedGeneration)
    else if (sourceGeneration == null) fingerprint(*original)
    else fingerprint(*original, sourceGeneration)
}

fun DecisionEvent.matches(photo: GalleryPhoto): Boolean =
    photoUri == photo.uri.toString() && photo.hasDecisionIdentity() && identity == photo.decisionIdentity()

/** UI selection follows the immutable local decision, not a reused URI.
 * A failed retry may change its journal fields and still be the same decision;
 * execution consent always uses the stricter full decisionFingerprint. */
fun PendingDecision.selectionFingerprint(): String = copy(
    expectedName = null, expectedSha256 = null, operationState = "pending", errorMessage = null
).decisionFingerprint()

/** Unknown operation states fail closed. Quarantine is only local archival;
 * it retains the URI guard and all recovery evidence. */
val PendingDecision.operationLocked: Boolean
    get() = operationState != "pending" && operationState != "failed"
val PendingDecision.archivedUnresolved: Boolean
    get() = operationState == "quarantined"
