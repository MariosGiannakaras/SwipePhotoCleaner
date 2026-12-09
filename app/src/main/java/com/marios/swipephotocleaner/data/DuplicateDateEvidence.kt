package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.effectiveGalleryDate
import java.time.Instant
import java.time.ZoneId

internal const val MAX_DUPLICATE_DATE_HINTS = 32

private fun day(value: Long?, zone: ZoneId) =
    value?.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }

/** Only preserve indexed capture observations of verified exact-byte copies
 * explicitly selected for trash. Not import dates, not visually similar media.
 * No preferred date is selected. Evidence is not a classification or grant. */
internal fun duplicateDateEvidence(
    verified: List<VerifiedOriginalSet>, decisions: Map<GalleryPhoto, String>,
    outsideSurvivors: Set<GalleryPhoto>, zone: ZoneId, observedAt: Long
): List<DuplicateDateEvidence> = buildList {
    for (set in verified) {
        // Keep one actual observation per calendar day; no synthetic time.
        val alternatives = set.copies.filter { decisions[it] == "trash" }
            .mapNotNull { it.captureMs?.takeIf { ms -> ms > 0L } }
            .distinctBy { day(it, zone) }
        if (alternatives.isEmpty()) continue
        for (survivor in set.copies) {
            if (decisions[survivor] != "keep" && survivor !in outsideSurvivors) continue
            if (!survivor.hasDecisionIdentity()) continue
            val currentDay = day(effectiveGalleryDate(survivor.captureMs, survivor.modifiedMs), zone)
            val candidates = alternatives.asSequence().filter { day(it, zone) != currentDay }
                .take(MAX_DUPLICATE_DATE_HINTS + 1).toList()
            if (candidates.isEmpty()) continue
            add(DuplicateDateEvidence(survivor.uri.toString(), requireNotNull(survivor.databaseVersion),
                requireNotNull(survivor.addedGeneration), set.sha256,
                candidates.take(MAX_DUPLICATE_DATE_HINTS).joinToString(","),
                candidates.size > MAX_DUPLICATE_DATE_HINTS, observedAt))
        }
    }
}

internal fun DuplicateDateEvidence.captureValues(): List<Long> =
    captureCandidates.split(',').mapNotNull { it.toLongOrNull()?.takeIf { value -> value > 0L } }

internal fun DuplicateDateEvidence.valid(): Boolean =
    photoUri.isNotBlank() && sourceVersion.isNotBlank() && sourceAddedGeneration > 0L &&
        originalSha256.matches(Regex("[0-9a-f]{64}")) &&
        captureValues().let { values ->
            values.isNotEmpty() && values.size <= MAX_DUPLICATE_DATE_HINTS &&
                values.distinct().size == values.size && values.joinToString(",") == captureCandidates
        }

/** Keep earlier verified observations through another explicit duplicate decision,
 * but never associate them with replaced/changed content. Bound storage. */
internal fun mergeDuplicateDateEvidence(previous: DuplicateDateEvidence?, fresh: DuplicateDateEvidence): DuplicateDateEvidence {
    if (previous == null || !previous.valid() || previous.photoUri != fresh.photoUri ||
        previous.sourceVersion != fresh.sourceVersion || previous.sourceAddedGeneration != fresh.sourceAddedGeneration ||
        previous.originalSha256 != fresh.originalSha256) return fresh
    val values = (previous.captureValues() + fresh.captureValues()).distinct()
    return fresh.copy(captureCandidates = values.take(MAX_DUPLICATE_DATE_HINTS).joinToString(","),
        truncated = previous.truncated || fresh.truncated || values.size > MAX_DUPLICATE_DATE_HINTS)
}

internal fun DuplicateDateEvidence.differsFrom(effective: Long?, zone: ZoneId): Boolean =
    valid() && captureValues().any { day(it, zone) != day(effective, zone) }
