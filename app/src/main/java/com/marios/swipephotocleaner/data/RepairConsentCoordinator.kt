package com.marios.swipephotocleaner.data

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.BurstNames
import com.marios.swipephotocleaner.core.DateRepairScope
import com.marios.swipephotocleaner.core.RepairExecutionResult
import com.marios.swipephotocleaner.core.RepairFileEvidence
import com.marios.swipephotocleaner.core.RepairMutationPolicy
import com.marios.swipephotocleaner.core.RepairRecoveryPlan
import com.marios.swipephotocleaner.core.RepairSnapshot
import com.marios.swipephotocleaner.core.executeRepairPlan
import com.marios.swipephotocleaner.core.indexRefreshTarget
import com.marios.swipephotocleaner.core.reindexEvidenceFingerprint
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

/** Immutable exact single-frame review. A review is not consent or a
 * persistent grant. Missing original time or unsupported peers fail closed. */
internal data class RepairReview(
    val photo: GalleryPhoto, val snapshot: RepairSnapshot,
    val plan: RepairRecoveryPlan, val dateZone: ZoneId? = null,
    val reindexMetadata: RepairReindexMetadata? = null
) {
    fun valid(): Boolean = plan.valid() && plan.before == snapshot.file &&
        snapshot.file.matchesReviewed(photo) && snapshot.inventory.expectedAfter(plan) != null &&
        ((plan.targetName == null) == (dateZone != null)) &&
        (if (plan.providerReindex) reindexMetadata?.let {
            it.uri == plan.before.uri && it.valid() &&
                reindexEvidenceFingerprint(plan, snapshot.inventory, it.values) != null
        } == true else reindexMetadata == null)
}

internal class RepairConsentRequest internal constructor(
    val intent: PendingIntent, internal val owner: String, internal val review: RepairReview
)

/** Single in-memory review/consent lifecycle, shared with physical Move/Trash
 * reservation. Never persist or replay a request after Activity/process loss.
 * The visible Activity must deliver its actual result and keep its grant
 * alive until completion. UI integration and production date writer remain
 * gated pending actual foreign-UID diagnostic evidence. */
internal class RepairConsentCoordinator(
    private val context: Context,
    private val dao: OrganizerDao,
    private val providerReindexEnabled: Boolean = false,
    private val timestampWriter: (suspend (RepairFileEvidence, Long) -> Boolean)? = null
) {
    private val reader = RepairInventoryReader(context)
    private var pending: RepairConsentRequest? = null

    suspend fun previewDate(row: DateRepairRow, zone: ZoneId): RepairReview? {
        val expected = indexRefreshTarget(row.assessment, row.xmpIncomplete) ?: return null
        if (row.indexProtected || row.status != DateMetadataStatus.READ ||
            zone != ZoneId.systemDefault()) return null
        val snapshot = reader.snapshot(row.photo.uri) ?: return null
        val file = snapshot.file
        val reindexMetadata = if (providerReindexEnabled) {
            RepairReindexMetadata.read(context, row.photo.uri) ?: return null
        } else null
        val mtime = if (providerReindexEnabled) null else {
            RepairMutationPolicy.temporaryScanMtime(file.mtimeMs, file.modifiedMs,
                System.currentTimeMillis()) ?: return null
        }
        val review = RepairReview(row.photo, snapshot,
            RepairRecoveryPlan(file, targetCaptureMs = expected, temporaryMtimeMs = mtime), zone, reindexMetadata)
        return review.takeIf { it.valid() && freshReview(it) }
    }

    suspend fun previewBurst(photo: GalleryPhoto): RepairReview? {
        val sequence = BurstNames.parse(photo.name)?.takeIf { it.sequence.startsWith("samsung:") }
            ?: return null
        val snapshot = reader.snapshot(photo.uri, protectBurstPeers = true) ?: return null
        val peers = snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
            .filter { it.sequence == sequence.sequence }
        if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1)
            return null
        val target = RepairMutationPolicy.ungroupName(photo.name,
            snapshot.inventory.diskNames + snapshot.inventory.indexedNames.values) ?: return null
        val review = RepairReview(photo, snapshot, RepairRecoveryPlan(snapshot.file, targetName = target))
        return review.takeIf { it.valid() && freshReview(it) }
    }

    private suspend fun freshReview(review: RepairReview): Boolean {
        if (!review.valid() || dao.hasUnresolvedRepairJournal() ||
            dao.hasDateRefreshConflict(review.plan.before.uri, review.plan.before.rowId, review.plan.before.volume))
            return false
        if (review.dateZone != null) {
            if (review.dateZone != ZoneId.systemDefault()) return false
            val row = DateRepairReader(context).scan(listOf(review.photo), DateRepairScope(),
                review.dateZone, includeHistory = false) { _, _ -> }.rows.singleOrNull() ?: return false
            if (row.status != DateMetadataStatus.READ ||
                indexRefreshTarget(row.assessment, row.xmpIncomplete) != review.plan.targetCaptureMs) return false
        } else {
            // Validate independently of a possibly forged or stale review.
            val sequence = BurstNames.parse(review.photo.name) ?: return false
            val peers = review.snapshot.inventory.protectedPeers.values.mapNotNull { BurstNames.parse(it.name) }
                .filter { it.sequence == sequence.sequence }
            if (peers.isEmpty() || (peers.map { it.ordinal } + sequence.ordinal).distinct().size != peers.size + 1 ||
                RepairMutationPolicy.ungroupName(review.photo.name, review.snapshot.inventory.diskNames +
                    review.snapshot.inventory.indexedNames.values) != review.plan.targetName) return false
        }
        if (review.plan.providerReindex && (!providerReindexEnabled ||
            RepairReindexMetadata.read(context, review.photo.uri) != review.reindexMetadata)) return false
        return reader.snapshot(review.photo.uri, review.plan.before,
            protectBurstPeers = review.plan.targetName != null) == review.snapshot &&
            (!review.plan.providerReindex ||
                RepairReindexMetadata.read(context, review.photo.uri) == review.reindexMetadata)
    }

    /** Caller must have explicitly confirmed this exact review. Reserve before
     * returning the OS request, never authorize from the request itself. */
    suspend fun request(review: RepairReview, stillReviewed: () -> Boolean): RepairConsentRequest? =
        MediaBatchRuntime.queueLock.withLock {
            if (pending != null || (review.plan.providerReindex && !providerReindexEnabled) ||
                (review.dateZone != null && !review.plan.providerReindex && timestampWriter == null) ||
                !stillReviewed()) return@withLock null
            val owner = MediaBatchRuntime.reserveIndexRefresh() ?: return@withLock null
            try {
                if (!MediaBatchRuntime.ownsIndexReservation(owner) ||
                    !freshReview(review) || !stillReviewed()) return@withLock null
                val intent = MediaStore.createWriteRequest(context.contentResolver, listOf(review.photo.uri))
                RepairConsentRequest(intent, owner, review).also { pending = it }
            } finally {
                if (pending?.owner != owner)
                    MediaBatchRuntime.finish(owner, "Photo repair was not requested. Review again.")
            }
        }

    private fun hasWriteGrant(review: RepairReview): Boolean =
        context.checkUriPermission(review.photo.uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Call from the actual Activity result while the exact granting Activity
     * remains alive. Cancellation consumes the token. A stale/duplicate result
     * cannot release another request or authorize any provider operation. */
    suspend fun complete(request: RepairConsentRequest, resultCode: Int,
        stillReviewed: () -> Boolean): RepairExecutionResult =
        MediaBatchRuntime.queueLock.withLock {
            if (pending !== request) return@withLock RepairExecutionResult.REFUSED
            pending = null
            val review = request.review
            var result = RepairExecutionResult.REFUSED
            try {
                if (resultCode != Activity.RESULT_OK || !stillReviewed() ||
                    !MediaBatchRuntime.ownsIndexReservation(request.owner) ||
                    !hasWriteGrant(review) || !freshReview(review) ||
                    !stillReviewed() || !hasWriteGrant(review)) return@withLock result
                val port = RepairAndroidPort(context, dao, request.owner, review.plan,
                    consentLive = { hasWriteGrant(review) }, reviewStillCurrent = stillReviewed,
                    writeMtime = timestampWriter,
                    reindexMetadata = review.reindexMetadata.takeIf { providerReindexEnabled },
                    reindexReviewed = review.snapshot.takeIf { review.plan.providerReindex },
                    renameReviewed = review.snapshot.takeIf { review.plan.targetName != null })
                result = executeRepairPlan(review.plan, review.snapshot, port)
                result
            } catch (cancelled: CancellationException) {
                result = RepairExecutionResult.UNRESOLVED
                throw cancelled
            } catch (_: Exception) {
                result = RepairExecutionResult.UNRESOLVED
                result
            } finally {
                val message = when (result) {
                    RepairExecutionResult.REFUSED -> "Photo repair was not started. Review again."
                    RepairExecutionResult.UNCHANGED -> "Photo repair was not started. File unchanged."
                    RepairExecutionResult.VERIFIED -> "Selected photo repair verified in Android MediaStore."
                    RepairExecutionResult.UNRESOLVED -> "Photo repair could not be verified. Photo changes are paused if recovery is required."
                }
                MediaBatchRuntime.finish(request.owner, message, result == RepairExecutionResult.VERIFIED)
            }
        }

    suspend fun cancel(request: RepairConsentRequest) {
        MediaBatchRuntime.queueLock.withLock {
            if (pending !== request) return@withLock
            pending = null
            MediaBatchRuntime.finish(request.owner, "Photo repair cancelled. No write requested.")
        }
    }
}
