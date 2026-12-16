package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.operationLocked

/** A missing or inaccessible source is not proof of deletion. Never discard
 * a journal or infer absence while the relevant gallery snapshot is loading. */
internal enum class ReviewAvailability { READY, UNAVAILABLE, UNCHECKED, LOCKED }

internal enum class ReviewUnavailableReason(val label: String, val guidance: String, val manageAccess: Boolean = false) {
    INVALID("Invalid saved decision", "Remove this local entry, then review the media again if available."),
    ACCESS("Media access required", "Restore the required photo or video access, then refresh.", true),
    LIMITED("Outside selected access", "The file may be outside the selected media. Manage access and refresh.", true),
    CHANGED("Source changed or identity unverified", "Refresh first. If still changed, remove the old decision and review the current media again."),
    NOT_OBSERVED("Source not found", "Refresh first. Absence from the gallery is not proof of deletion; remove the local entry only if intended.")
}

internal data class ReviewAssessment(val availability: ReviewAvailability, val reason: ReviewUnavailableReason? = null)

internal fun assessReview(row: PendingDecision, permission: MediaAccess,
    galleryReady: Boolean, kindFailed: Boolean, exactSource: Boolean,
    observedSource: Boolean = false, knownKind: Boolean = true): ReviewAssessment {
    fun unavailable(reason: ReviewUnavailableReason) = ReviewAssessment(ReviewAvailability.UNAVAILABLE, reason)
    return when {
        row.operationLocked -> ReviewAssessment(ReviewAvailability.LOCKED)
        !knownKind || row.target !in setOf("trash", "folder") ||
            row.target == "folder" && row.destinationPath.isNullOrBlank() ||
            row.target == "trash" && row.destinationPath != null -> unavailable(ReviewUnavailableReason.INVALID)
        permission == MediaAccess.DENIED || row.target == "folder" && permission != MediaAccess.FULL ->
            unavailable(ReviewUnavailableReason.ACCESS)
        !galleryReady || kindFailed -> ReviewAssessment(ReviewAvailability.UNCHECKED)
        !exactSource && permission == MediaAccess.LIMITED -> unavailable(ReviewUnavailableReason.LIMITED)
        !exactSource && observedSource -> unavailable(ReviewUnavailableReason.CHANGED)
        !exactSource -> unavailable(ReviewUnavailableReason.NOT_OBSERVED)
        else -> ReviewAssessment(ReviewAvailability.READY)
    }
}

internal fun reviewAvailability(row: PendingDecision, permission: MediaAccess,
    galleryReady: Boolean, kindFailed: Boolean, exactSource: Boolean): ReviewAvailability =
    assessReview(row, permission, galleryReady, kindFailed, exactSource).availability

internal data class ReviewCounts(val total: Int, val matching: Int, val ready: Int,
    val visible: Int, val unavailable: Int, val checking: Int, val locked: Int)

internal fun reviewCounts(total: Int, statuses: Collection<ReviewAvailability>, visible: Int) = ReviewCounts(
    total, statuses.size, statuses.count { it == ReviewAvailability.READY }, visible,
    statuses.count { it == ReviewAvailability.UNAVAILABLE }, statuses.count { it == ReviewAvailability.UNCHECKED },
    statuses.count { it == ReviewAvailability.LOCKED })

/** The already-open confirmation must use the same verified subset as Review.
 * Retained selection keys during refresh are not an execution authorization. */
internal fun reviewConfirmationReady(uris: Set<String>, availability: Map<String, ReviewAvailability>): Boolean =
    uris.isNotEmpty() && uris.all { availability[it] == ReviewAvailability.READY }
