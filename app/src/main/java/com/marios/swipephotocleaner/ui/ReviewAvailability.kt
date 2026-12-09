package com.marios.swipephotocleaner.ui

import com.marios.swipephotocleaner.data.MediaAccess
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.operationLocked

/** A missing or inaccessible source is not proof of deletion. Never discard
 * a journal or infer absence while the relevant gallery snapshot is loading. */
internal enum class ReviewAvailability { READY, UNAVAILABLE, UNCHECKED, LOCKED }

internal fun reviewAvailability(row: PendingDecision, permission: MediaAccess,
    galleryReady: Boolean, kindFailed: Boolean, exactSource: Boolean): ReviewAvailability = when {
    row.operationLocked -> ReviewAvailability.LOCKED
    row.target !in setOf("trash", "folder") ||
        row.target == "folder" && row.destinationPath.isNullOrBlank() ||
        row.target == "trash" && row.destinationPath != null -> ReviewAvailability.UNAVAILABLE
    permission == MediaAccess.DENIED || row.target == "folder" && permission != MediaAccess.FULL ->
        ReviewAvailability.UNAVAILABLE
    !galleryReady || kindFailed -> ReviewAvailability.UNCHECKED
    !exactSource -> ReviewAvailability.UNAVAILABLE
    else -> ReviewAvailability.READY
}

/** The already-open confirmation must use the same verified subset as Review.
 * Retained selection keys during refresh are not an execution authorization. */
internal fun reviewConfirmationReady(uris: Set<String>, availability: Map<String, ReviewAvailability>): Boolean =
    uris.isNotEmpty() && uris.all { availability[it] == ReviewAvailability.READY }
