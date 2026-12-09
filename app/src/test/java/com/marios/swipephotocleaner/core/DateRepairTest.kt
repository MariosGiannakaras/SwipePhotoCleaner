package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class DateRepairTest {
    @Test fun currentGalleryScopeAndConservativeCaptureEvidence() {
        val zone = ZoneId.of("Europe/Athens")
        fun instant(day: String) = LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli()
        val old = LocalDateTime.parse("2020-07-01T22:30:00")
        val original = CaptureEvidence(old.toLocalDate(), old, ZoneOffset.UTC, CaptureEvidenceSource.EXIF_ORIGINAL)
        val current = instant("2026-01-01")
        val scope = DateRepairScope(LocalDate.parse("2025-01-01"), LocalDate.parse("2026-01-01"))
        assertTrue(scope.includes(current, zone))
        assertTrue(scope.includes(instant("2025-01-01"), zone))
        assertFalse(scope.includes(instant("2020-07-01"), zone))
        assertFalse(scope.includes(instant("2026-01-02"), zone))
        assertFalse(scope.includes(null, zone))
        assertTrue(DateRepairScope().includes(null, zone))
        assertTrue(DateRepairScope(from = LocalDate.parse("2025-01-01")).includes(current, zone))
        assertTrue(DateRepairScope(to = LocalDate.parse("2026-01-01")).includes(current, zone))
        assertEquals(current, effectiveGalleryDate(null, current))
        assertEquals(instant("2020-07-01"), effectiveGalleryDate(instant("2020-07-01"), current))
        val proposed = assessCaptureDay(current, listOf(original), zone)
        assertEquals(DateRepairCategory.SUGGESTED, proposed.category)
        assertEquals(old.toInstant(ZoneOffset.UTC), proposed.suggestedInstant)
        assertEquals(DateRepairCategory.UNCHANGED, assessCaptureDay(instant("2020-07-02"), listOf(original), zone).category)
        assertEquals(DateRepairCategory.IGNORED, assessCaptureDay(instant("2020-07-01"), listOf(original), zone).category)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(original.copy(offset = null)), zone).category)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(original.copy(source = CaptureEvidenceSource.FILENAME)), zone).category)
        assertNull(assessCaptureDay(null, listOf(original), zone).suggestedInstant)
        val another = original.copy(day = old.toLocalDate().plusDays(1), time = old.plusDays(1))
        assertEquals(DateRepairReason.CONFLICTING_ORIGINAL, assessCaptureDay(current, listOf(original, another), zone).reason)
        assertNull(assessCaptureDay(current, listOf(original, original.copy(time = old.plusMinutes(1))), zone).suggestedInstant)
        val dst = DateRepairScope(LocalDate.parse("2025-03-30"), LocalDate.parse("2025-03-30"))
        assertTrue(dst.includes(instant("2025-03-31") - 1, zone))
        assertFalse(dst.includes(instant("2025-03-31"), zone))
        assertTrue(runCatching { DateRepairScope(LocalDate.parse("2026-01-02"), LocalDate.parse("2026-01-01")) }.isFailure)
    }
}
