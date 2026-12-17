package com.marios.swipephotocleaner.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Date scope is evaluated on the CURRENT gallery ordering, never a repair proposal. */
internal data class DateRepairScope(val from: LocalDate? = null, val to: LocalDate? = null) {
    init { require(from == null || to == null || !to.isBefore(from)) }

    fun includes(effectiveMs: Long?, zone: ZoneId): Boolean {
        if (from == null && to == null) return true
        val day = effectiveMs?.takeIf { it > 0L }?.let {
            Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        } ?: return false
        return (from == null || !day.isBefore(from)) && (to == null || !day.isAfter(to))
    }
}

/** Match MediaCatalog's positive capture, then modification fallback.
 * Import/added time is separate evidence, not an original capture date. */
internal fun effectiveGalleryDate(captureMs: Long?, modifiedMs: Long?): Long? =
    captureMs?.takeIf { it > 0L } ?: modifiedMs?.takeIf { it > 0L }

/** MediaStore modification/import timestamps use seconds, unlike DATE_TAKEN.
 * Unknown, nonpositive and overflowing values must not become plausible dates. */
internal fun mediaStoreSecondsToMillis(seconds: Long?): Long? =
    seconds?.takeIf { it > 0L && it <= Long.MAX_VALUE / 1000L }?.times(1000L)

internal enum class CaptureEvidenceSource(val reliable: Boolean) {
    EXIF_ORIGINAL(true), VIDEO_ORIGINAL(true), CORROBORATED_ORIGINAL(true),
    EXIF_DIGITIZED_HINT(false), EXIF_MODIFIED_HINT(false),
    FILENAME(false), VIDEO_CONTAINER_DATE(false), XMP_ORIGINAL_HINT(false), XMP_UNVERIFIED(false), IMPORT_OR_MODIFIED(false)
}

/** A missing offset or missing time stays missing; do not manufacture midnight.
 * The reader must establish source provenance before assigning reliable evidence. */
internal data class CaptureEvidence(
    val day: LocalDate, val time: LocalDateTime?, val offset: ZoneOffset?,
    val source: CaptureEvidenceSource
) {
    init {
        require(time == null || time.toLocalDate() == day)
        require(offset == null || time != null)
    }

    val instant: Instant? get() = if (time != null && offset != null) time.toInstant(offset) else null
}

internal enum class DateRepairCategory { SUGGESTED, NEEDS_REVIEW, UNVERIFIED, IGNORED, UNCHANGED }
internal enum class DateRepairReason {
    MATCHING_DAY, LEGITIMATE_ZONE_DAY, ORIGINAL_DAY_DIFFERS, CONFLICTING_ORIGINAL,
    UNKNOWN_GALLERY_DATE, UNKNOWN_OFFSET_OR_TIME, NO_RELIABLE_ORIGINAL, INCOMPLETE_ORIGINAL_METADATA,
    FUTURE_ORIGINAL_DATE, UNVERIFIED_HINT_DIFFERS
}

internal data class DateRepairAssessment(
    val category: DateRepairCategory, val reason: DateRepairReason,
    val original: CaptureEvidence? = null
) {
    /** Uncertain rows remain eligible for explicit day-only simulation. */
    val allowsManualPreview: Boolean get() =
        category == DateRepairCategory.NEEDS_REVIEW || category == DateRepairCategory.UNVERIFIED

    /** A proposal is not permission or capability to write any provider column. */
    val suggestedInstant: Instant? get() =
        original?.instant.takeIf { category == DateRepairCategory.SUGGESTED }
}

/** Conservative calendar-day analysis. Compare reliable originals, not the
 * numerically oldest import/edit time or a visual match. A known offset can
 * explain midnight crossings; missing offsets never auto-select a repair. */
internal fun assessCaptureDay(
    effectiveMs: Long?, evidence: List<CaptureEvidence>, galleryZone: ZoneId,
    today: LocalDate = LocalDate.now(galleryZone),
    xmpIncomplete: Boolean = false
): DateRepairAssessment {
    val day = effectiveMs?.takeIf { it > 0L }?.let {
        Instant.ofEpochMilli(it).atZone(galleryZone).toLocalDate()
    }
    val originals = evidence.filter { it.source.reliable }
    if (originals.isEmpty()) {
        if (day == null) return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
            DateRepairReason.UNKNOWN_GALLERY_DATE)
        // Missing original metadata is not evidence of a wrong date.
        // Capture-oriented hints can identify a discrepancy to inspect,
        // never establish the true capture time or authorize a write.
        // A generic modified/import/XMP edit date is not a capture hint.
        val hints = evidence.filter { it.source in setOf(
            CaptureEvidenceSource.FILENAME, CaptureEvidenceSource.EXIF_DIGITIZED_HINT,
            CaptureEvidenceSource.VIDEO_CONTAINER_DATE, CaptureEvidenceSource.XMP_ORIGINAL_HINT
        ) }
        val differing = hints.firstOrNull {
            // A later filename can describe a send, download or edit; it
            // must not create a correction proposal on its own. Earlier
            // names are conditional hints only, never a repair instant.
            (it.source != CaptureEvidenceSource.FILENAME ||
                (it.day.isBefore(day) && !it.day.isAfter(today))) &&
                day != it.day && day != it.instant?.atZone(galleryZone)?.toLocalDate()
        }
        if (differing != null) return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
            DateRepairReason.UNVERIFIED_HINT_DIFFERS, differing)
        return DateRepairAssessment(DateRepairCategory.UNVERIFIED,
            if (xmpIncomplete) DateRepairReason.INCOMPLETE_ORIGINAL_METADATA
            else DateRepairReason.NO_RELIABLE_ORIGINAL)
    }
    // A corrupt camera clock may contain syntactically valid future dates.
    // Compare the known instant's gallery day, not its remote civil day:
    // an offset across midnight alone is not a future-capture error.
    val future = originals.firstOrNull {
        (it.instant?.atZone(galleryZone)?.toLocalDate() ?: it.day).isAfter(today)
    }
    if (future != null) return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
        DateRepairReason.FUTURE_ORIGINAL_DATE, future)
    val complete = originals.filter { it.instant != null }
    // Reliable sources with explicit offsets may describe the same instant
    // using different civil dates. Different precise instants on one day
    // are not themselves a repair; never choose one arbitrarily for a write.
    val projectedDays = complete.map { requireNotNull(it.instant).atZone(galleryZone).toLocalDate() }.toSet()
    val unzonedDays = originals.filter { it.instant == null }.map { it.day }.toSet()
    val civilDays = originals.map { it.day }.toSet()
    if (projectedDays.size > 1 || (complete.isEmpty() && civilDays.size > 1) ||
        unzonedDays.any { unknown -> unknown !in complete.map { it.day }.toSet() && unknown !in projectedDays } && complete.isNotEmpty())
        return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW, DateRepairReason.CONFLICTING_ORIGINAL)

    // An explicit XMP original-capture claim is not sufficient on its own,
    // but a contradictory civil day must not silently authorize a proposal.
    val conflictingXmp = evidence.any { hint ->
        hint.source == CaptureEvidenceSource.XMP_ORIGINAL_HINT &&
            hint.day !in civilDays && hint.day !in projectedDays &&
            hint.instant?.atZone(galleryZone)?.toLocalDate() !in (civilDays + projectedDays)
    }
    if (conflictingXmp) return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
        DateRepairReason.CONFLICTING_ORIGINAL)

    val original = complete.firstOrNull() ?: originals.first()
    if (day == null) return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
        DateRepairReason.UNKNOWN_GALLERY_DATE, original)
    if (day in projectedDays) return DateRepairAssessment(DateRepairCategory.UNCHANGED,
        DateRepairReason.MATCHING_DAY, original)
    if (day in civilDays) return DateRepairAssessment(
        if (projectedDays.isEmpty()) DateRepairCategory.UNCHANGED else DateRepairCategory.IGNORED,
        if (projectedDays.isEmpty()) DateRepairReason.MATCHING_DAY else DateRepairReason.LEGITIMATE_ZONE_DAY, original)
    if (complete.isEmpty() || complete.map { it.instant }.distinct().size != 1)
        return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
            DateRepairReason.UNKNOWN_OFFSET_OR_TIME, original)
    if (xmpIncomplete)
        return DateRepairAssessment(DateRepairCategory.NEEDS_REVIEW,
            DateRepairReason.INCOMPLETE_ORIGINAL_METADATA, original)
    return DateRepairAssessment(DateRepairCategory.SUGGESTED, DateRepairReason.ORIGINAL_DAY_DIFFERS, original)
}

/** A physical move can succeed even when a provider changes its indexed day.
 * Import/mtime changes with an unchanged capture day are not discrepancies.
 * Neither indexed value alone proves the true original capture date. */
internal fun indexedDayChangedAfterMove(beforeCaptureMs: Long?, beforeModifiedMs: Long?,
    afterCaptureMs: Long?, afterModifiedMs: Long?, zone: ZoneId): Boolean {
    val before = effectiveGalleryDate(beforeCaptureMs, beforeModifiedMs) ?: return false
    val after = effectiveGalleryDate(afterCaptureMs, afterModifiedMs)
    if (beforeCaptureMs != null && beforeCaptureMs > 0L &&
        (afterCaptureMs == null || afterCaptureMs <= 0L)) return true
    if (after == null) return true
    return Instant.ofEpochMilli(before).atZone(zone).toLocalDate() !=
        Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
}

/** A day-only manual draft deliberately has no instant. In a chronological
 * day group put unknown-time drafts after known times, then use stable IDs. */
internal data class DateRepairPreviewStamp(val day: LocalDate?, val instantMs: Long?)

internal fun dateRepairPreviewStamp(effectiveMs: Long?, suggested: Instant?, manualDay: LocalDate?,
    selectedAfter: Boolean, zone: ZoneId): DateRepairPreviewStamp {
    if (selectedAfter && manualDay != null) return DateRepairPreviewStamp(manualDay, null)
    val instant = if (selectedAfter && suggested != null) suggested else
        effectiveMs?.takeIf { it > 0L }?.let(Instant::ofEpochMilli)
    return DateRepairPreviewStamp(instant?.atZone(zone)?.toLocalDate(), instant?.toEpochMilli())
}

/** Display indexed facts without promoting import or modification to original capture.
 * Only equal known instants share a value; unknown fields remain explicitly separate. */
internal fun indexedMediaDateFields(captureMs: Long?, modifiedMs: Long?, addedMs: Long?,
    descriptorModifiedMs: Long? = null): List<Pair<String, Long?>> {
    val fields = listOf("Indexed capture" to captureMs, "Indexed modified" to modifiedMs,
        "Added (imported)" to addedMs) +
        listOfNotNull(descriptorModifiedMs?.let { "Provider file modified" to it })
    val groups = mutableListOf<Pair<String, Long?>>()
    for ((label, raw) in fields) {
        val value = raw?.takeIf { it > 0L }
        val index = if (value == null) -1 else groups.indexOfFirst { it.second == value }
        if (index < 0) groups += label to value
        else groups[index] = (groups[index].first + " / " + label) to value
    }
    return groups
}

internal fun formatIndexedMediaDate(value: Long?, zone: ZoneId): String =
    value?.takeIf { it > 0L }?.let {
        Instant.ofEpochMilli(it).atZone(zone).format(
            java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS XXX", java.util.Locale.ROOT))
    } ?: "Unknown"
