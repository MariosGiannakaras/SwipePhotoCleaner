package com.marios.swipephotocleaner.core

import java.time.Instant
import java.time.ZoneId

/** Release capability, not a user preference. Keep all Date Repair operations
 * preview-only until a real supported provider correction and byte-preserving
 * native verification have been demonstrated. Eligibility alone is not consent. */
internal const val DATE_INDEX_REFRESH_ENABLED = false

/** Only an unambiguous original EXIF instant may drive an index-only refresh.
 * Manual days and other evidence are review-only. This is eligibility, not
 * authorization or a guarantee that a provider will reindex an unchanged file. */
internal fun indexRefreshTarget(assessment: DateRepairAssessment?, xmpIncomplete: Boolean): Long? {
    if (xmpIncomplete || assessment?.reason != DateRepairReason.ORIGINAL_DAY_DIFFERS ||
        assessment.original?.source != CaptureEvidenceSource.EXIF_ORIGINAL) return null
    return assessment.suggestedInstant?.toEpochMilli()?.takeIf { it > 0L }
}

/** Definite exclusions only. A matching name or even a provider MIME claim
 * is not proof of readable original JPEG bytes, identity or write capability. */
internal enum class DateRefreshCandidateBlock { UNSUPPORTED_FORMAT, UNSUPPORTED_VOLUME, UNKNOWN_SIZE }

internal fun dateRefreshJpegName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in setOf("jpg", "jpeg")

internal fun dateRefreshCandidateBlock(isPhoto: Boolean, primaryVolume: Boolean,
    name: String, sizeKnown: Boolean, size: Long, providerMime: String?): DateRefreshCandidateBlock? = when {
    !isPhoto || !dateRefreshJpegName(name) || (providerMime != null && providerMime != "image/jpeg") ->
        DateRefreshCandidateBlock.UNSUPPORTED_FORMAT
    !primaryVolume -> DateRefreshCandidateBlock.UNSUPPORTED_VOLUME
    !sizeKnown || size <= 0L -> DateRefreshCandidateBlock.UNKNOWN_SIZE
    else -> null
}

internal enum class IndexRefreshResult {
    NOT_ELIGIBLE, STALE_OR_UNAVAILABLE, REQUEST_UNVERIFIED,
    UNCHANGED, DATE_MATCHES_TIME_UNVERIFIED, DIFFERENT_DATE, VERIFIED
}

/** Call only AFTER matching the returned path/URI, current row incarnation,
 * unchanged original bytes and physical file identity. A scanner callback or
 * a matching modification fallback alone must never count as a repaired date. */
internal fun verifiedIndexRefreshResult(previousCaptureMs: Long?, observedCaptureMs: Long?,
    expectedCaptureMs: Long, zone: ZoneId): IndexRefreshResult {
    require(expectedCaptureMs > 0L)
    val observed = observedCaptureMs?.takeIf { it > 0L }
    if (observed == expectedCaptureMs) return IndexRefreshResult.VERIFIED
    if (observed == previousCaptureMs?.takeIf { it > 0L }) return IndexRefreshResult.UNCHANGED
    if (observed != null && Instant.ofEpochMilli(observed).atZone(zone).toLocalDate() ==
        Instant.ofEpochMilli(expectedCaptureMs).atZone(zone).toLocalDate())
        return IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED
    return IndexRefreshResult.DIFFERENT_DATE
}
