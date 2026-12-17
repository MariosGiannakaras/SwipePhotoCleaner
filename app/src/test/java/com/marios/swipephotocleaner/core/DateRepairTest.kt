package com.marios.swipephotocleaner.core

import com.marios.swipephotocleaner.data.repairConsentLifecycleChecks
import com.marios.swipephotocleaner.data.repairBurstOutcomeChecks
import com.marios.swipephotocleaner.data.repairDateBatchOutcomeChecks
import com.marios.swipephotocleaner.ui.repairVisitFenceChecks
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class DateRepairTest {
    @Test fun currentGalleryScopeAndConservativeCaptureEvidence() {
        recoveryObservationChecks { expected, actual -> assertEquals(expected, actual) }
        repairRenameEvidenceChecks { expected, actual -> assertEquals(expected, actual) }
        repairTimestampEvidenceChecks { expected, actual -> assertEquals(expected, actual) }
        kotlinx.coroutines.runBlocking {
            repairExecutionChecks { expected, actual -> assertEquals(expected, actual) }
            assertEquals(8, repairConsentLifecycleChecks())
            assertEquals(1108, repairBurstOutcomeChecks())
            assertEquals(38, repairDateBatchOutcomeChecks())
            assertEquals(13, repairVisitFenceChecks())
        }

        assertEquals(97_125L, RepairMutationPolicy.temporaryScanMtime(100_125L, 98_000L, 200_000L))
        assertEquals(98_125L, RepairMutationPolicy.temporaryScanMtime(100_125L, null, 200_000L))
        assertEquals(97_125L, RepairMutationPolicy.temporaryScanMtime(100_125L, 98_125L, 100_125L))
        assertNull(RepairMutationPolicy.temporaryScanMtime(1_000L, null, 200_000L))
        assertNull(RepairMutationPolicy.temporaryScanMtime(201_000L, null, 200_000L))
        assertNull(RepairMutationPolicy.temporaryScanMtime(Long.MIN_VALUE, null, 200_000L))
        assertEquals(Long.MAX_VALUE - 2_000L,
            RepairMutationPolicy.temporaryScanMtime(Long.MAX_VALUE, null, Long.MAX_VALUE))
        assertNull(RepairMutationPolicy.temporaryScanMtime(100_125L, null, 0L))
        val preparation = com.marios.swipephotocleaner.ui.DateRepairPreparation(42L, 2)
        assertSame(preparation, preparation.requestCancel(41L))
        assertFalse(preparation.cancelRequested)
        val cancelledPreparation = preparation.requestCancel(42L)
        assertTrue(cancelledPreparation.cancelRequested)
        assertEquals(2, cancelledPreparation.total)
        assertEquals(cancelledPreparation, cancelledPreparation.requestCancel(42L))
        // A reliable original day does not make an unsupported file writable.
        fun blocked(name: String, mime: String? = null, primary: Boolean = true,
            photo: Boolean = true, known: Boolean = true, size: Long = 1L) =
            dateRefreshCandidateBlock(photo, primary, name, known, size, mime)
        assertNull(blocked("IMG.JPG", "image/jpeg"))
        assertNull(blocked("IMG.jpeg")) // potential only, exact MIME required by preflight
        for ((name, mime) in listOf("IMG.heic" to "image/heic", "IMG.png" to "image/png",
            "IMG.dng" to "image/x-adobe-dng", "IMG.jpg" to "image/heic",
            "IMG.heic" to "image/jpeg", "IMG.mp4" to "video/mp4")) {
            assertEquals(DateRefreshCandidateBlock.UNSUPPORTED_FORMAT, blocked(name, mime))
        }
        assertEquals(DateRefreshCandidateBlock.UNSUPPORTED_FORMAT, blocked("IMG.jpg", photo = false))
        assertEquals(DateRefreshCandidateBlock.UNSUPPORTED_VOLUME, blocked("IMG.jpg", primary = false))
        assertEquals(DateRefreshCandidateBlock.UNKNOWN_SIZE, blocked("IMG.jpg", known = false))
        assertEquals(DateRefreshCandidateBlock.UNKNOWN_SIZE, blocked("IMG.jpg", size = 0L))
        val zone = ZoneId.of("Europe/Athens")
        fun instant(day: String) = LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli()
        val old = LocalDateTime.parse("2020-07-01T22:30:00")
        val original = CaptureEvidence(old.toLocalDate(), old, ZoneOffset.UTC, CaptureEvidenceSource.EXIF_ORIGINAL)
        val current = instant("2026-01-01")
        assertEquals(listOf("Indexed capture / Indexed modified / Added (imported)" to current),
            indexedMediaDateFields(current, current, current))
        assertEquals(listOf("Indexed capture" to null, "Indexed modified / Provider file modified" to current,
            "Added (imported)" to (current + 1)),
            indexedMediaDateFields(0, current, current + 1, current))
        assertEquals(listOf("Indexed capture" to null, "Indexed modified" to null, "Added (imported)" to null),
            indexedMediaDateFields(null, -1, 0))
        assertEquals("Unknown", formatIndexedMediaDate(null, zone))
        assertEquals("2026-01-01 00:00:00.123 +02:00", formatIndexedMediaDate(current + 123, zone))
        assertEquals("2025-12-31 22:00:00.123 Z", formatIndexedMediaDate(current + 123, ZoneOffset.UTC))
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
        assertEquals(current, effectiveGalleryDate(0L, current))
        assertEquals(current, effectiveGalleryDate(-1L, current))
        assertNull(effectiveGalleryDate(-1L, 0L))
        for (invalid in listOf(null, 0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE / 1000L + 1L, Long.MAX_VALUE))
            assertNull(mediaStoreSecondsToMillis(invalid))
        assertEquals(1_730_000_000_000L, mediaStoreSecondsToMillis(1_730_000_000L))
        assertEquals((Long.MAX_VALUE / 1000L) * 1000L, mediaStoreSecondsToMillis(Long.MAX_VALUE / 1000L))
        assertEquals(instant("2020-07-01"), effectiveGalleryDate(instant("2020-07-01"), current))
        // Owner contract is calendar-day discrepancy detection, not a generic
        // timestamp editor. Missing DATE_TAKEN with a matching modified day
        // and a different time on the same day do not authorize a refresh.
        val matchingFallback = assessCaptureDay(effectiveGalleryDate(null, instant("2020-07-02") + 60_000),
            listOf(original), zone)
        assertEquals(DateRepairCategory.UNCHANGED, matchingFallback.category)
        assertNull(indexRefreshTarget(matchingFallback, false))
        val sameDayDifferentTime = assessCaptureDay(instant("2020-07-02") + 12 * 60 * 60_000L,
            listOf(original), zone)
        assertEquals(DateRepairCategory.UNCHANGED, sameDayDifferentTime.category)
        assertNull(indexRefreshTarget(sameDayDifferentTime, false))
        val springTime = LocalDateTime.parse("2024-03-31T02:30:00")
        val spring = CaptureEvidence(springTime.toLocalDate(), springTime, ZoneOffset.ofHours(2),
            CaptureEvidenceSource.EXIF_ORIGINAL)
        assertEquals(DateRepairCategory.UNCHANGED, assessCaptureDay(instant("2024-03-31"),
            listOf(spring), zone).category)
        val overlapTime = LocalDateTime.parse("2024-10-27T03:30:00")
        val overlap = CaptureEvidence(overlapTime.toLocalDate(), overlapTime, ZoneOffset.ofHours(3),
            CaptureEvidenceSource.EXIF_ORIGINAL)
        val conflictingOverlap = assessCaptureDay(current, listOf(overlap, overlap.copy(offset = ZoneOffset.ofHours(2))), zone)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, conflictingOverlap.category)
        assertNull(indexRefreshTarget(conflictingOverlap, false))
        val proposed = assessCaptureDay(current, listOf(original), zone)
        assertEquals(DateRepairCategory.SUGGESTED, proposed.category)
        assertEquals(old.toInstant(ZoneOffset.UTC), proposed.suggestedInstant)
        val incomplete = assessCaptureDay(current, listOf(original), zone, xmpIncomplete = true)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, incomplete.category)
        assertEquals(DateRepairReason.INCOMPLETE_ORIGINAL_METADATA, incomplete.reason)
        assertNull(incomplete.suggestedInstant)
        assertNull(indexRefreshTarget(incomplete, true))
        assertEquals(DateRepairCategory.UNCHANGED,
            assessCaptureDay(instant("2020-07-02"), listOf(original), zone, xmpIncomplete = true).category)
        assertEquals(DateRepairCategory.UNCHANGED, assessCaptureDay(instant("2020-07-02"), listOf(original), zone).category)
        assertEquals(DateRepairCategory.IGNORED, assessCaptureDay(instant("2020-07-01"), listOf(original), zone).category)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(original.copy(offset = null)), zone).category)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(original.copy(source = CaptureEvidenceSource.FILENAME)), zone).category)
        assertNull(assessCaptureDay(null, listOf(original), zone).suggestedInstant)
        val another = original.copy(day = old.toLocalDate().plusDays(1), time = old.plusDays(1))
        assertEquals(DateRepairReason.CONFLICTING_ORIGINAL, assessCaptureDay(current, listOf(original, another), zone).reason)
        assertNull(assessCaptureDay(current, listOf(original, original.copy(time = old.plusMinutes(1))), zone).suggestedInstant)
        val parsed = requireNotNull(parseExifCapture("2020:07:01 22:30:00", "+00:00", "125"))
        assertEquals(old.withNano(125_000_000).toInstant(ZoneOffset.UTC), parsed.instant)
        assertNull(parseExifCapture("2020:02:30 10:00:00", "+00:00", null))
        assertNull(parseExifCapture("0000:01:01 10:00:00", "+00:00", null))
        assertNull(parseExifCapture("2020:07:01 22:30:00", null, null)?.instant)
        assertNull(parseExifCapture("2020:07:01 22:30:00", "-00:00", null)?.instant)
        assertNull(parseExifCapture("2020:07:01 22:30:00", "+00:00", "invalid")?.instant)
        val digitized = requireNotNull(parseExifNonOriginal("2019:05:01 10:00:00", "+03:00", "123", digitized = true))
        val modifiedHint = requireNotNull(parseExifNonOriginal("2025:05:01 10:00:00", "+03:00", null, digitized = false))
        assertEquals(CaptureEvidenceSource.EXIF_DIGITIZED_HINT, digitized.source)
        assertEquals(CaptureEvidenceSource.EXIF_MODIFIED_HINT, modifiedHint.source)
        assertFalse(digitized.source.reliable)
        assertFalse(modifiedHint.source.reliable)
        assertEquals(123_000_000, digitized.time?.nano)
        assertEquals(DateRepairReason.UNVERIFIED_HINT_DIFFERS, assessCaptureDay(current, listOf(digitized, modifiedHint), zone).reason)
        assertEquals(proposed, assessCaptureDay(current, listOf(original, digitized, modifiedHint), zone))
        assertNull(parseExifNonOriginal("2020:02:30 10:00:00", "+03:00", null, digitized = true))
        assertNull(parseContainerDate("2020-07-01T22:30:00-00:00")?.instant)
        assertEquals(LocalDateTime.parse("2020-07-01T22:30:00"), parseContainerDate("2020-07-01T22:30:00-00:00")?.time)
        assertNull(parseXmpDateHint("2020-07-01T22:30:00-00:00", true)?.instant)
        val dayOnly = requireNotNull(parseExifCapture("2020:07:01", "+00:00", null))
        assertEquals(old.toLocalDate(), dayOnly.day)
        assertNull(dayOnly.instant)
        val xmp = requireNotNull(parseXmpDateHint("2021-07-01T22:30:00Z", true))
        assertEquals(DateRepairReason.CONFLICTING_ORIGINAL, assessCaptureDay(current, listOf(original, xmp), zone).reason)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(xmp), zone).category)
        assertEquals(DateRepairCategory.SUGGESTED, assessCaptureDay(current,
            listOf(original, xmp.copy(source = CaptureEvidenceSource.XMP_UNVERIFIED)), zone).category)
        val video = requireNotNull(parseContainerDate("20200701T223000.125Z"))
        assertEquals(parsed.instant, video.instant)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, assessCaptureDay(current, listOf(video), zone).category)
        assertEquals(LocalDate.parse("2020-07-01"), filenameCaptureHint("IMG_20200701_223000.jpg")?.day)
        assertEquals(LocalDate.parse("2020-07-01"), filenameCaptureHint("Screenshot_2020-07-01-22-30-00.png")?.day)
        assertNull(filenameCaptureHint("IMG_20200230_100000.jpg"))
        assertNull(filenameCaptureHint("random20200701.jpg"))
        val samsung = requireNotNull(filenameCaptureHint("20261024_212755.jpg"))
        assertEquals(LocalDate.parse("2026-10-24"), samsung.day)
        assertFalse(samsung.source.reliable)
        assertNull(samsung.instant)
        assertNull(filenameCaptureHint("20260230_212755.jpg"))
        assertNull(filenameCaptureHint("20261024_252755.jpg"))
        assertNull(filenameCaptureHint("20261024_212755999.jpg"))
        assertNotNull(filenameCaptureHint("20261024_212755_1.jpg"))
        val todayLater = LocalDate.parse("2026-12-16")
        val matchingSamsung = assessCaptureDay(instant("2026-10-24"), listOf(samsung), zone, todayLater)
        assertEquals(DateRepairCategory.UNVERIFIED, matchingSamsung.category)
        assertTrue(matchingSamsung.allowsManualPreview)
        assertNull(matchingSamsung.suggestedInstant)
        assertNull(indexRefreshTarget(matchingSamsung, false))
        val noOriginal = assessCaptureDay(current, emptyList(), zone)
        assertEquals(DateRepairCategory.UNVERIFIED, noOriginal.category)
        assertEquals(DateRepairReason.NO_RELIABLE_ORIGINAL, noOriginal.reason)
        assertTrue(noOriginal.allowsManualPreview)
        assertEquals(DateRepairCategory.UNVERIFIED, assessCaptureDay(current, listOf(modifiedHint), zone).category)
        assertEquals(DateRepairCategory.UNVERIFIED, assessCaptureDay(instant("2020-07-02"), listOf(video), zone).category)
        assertEquals(DateRepairCategory.UNVERIFIED, assessCaptureDay(current, emptyList(), zone, xmpIncomplete = true).category)
        assertEquals(DateRepairReason.UNKNOWN_GALLERY_DATE, assessCaptureDay(null, emptyList(), zone).reason)
        val mismatchingSamsung = assessCaptureDay(current, listOf(samsung), zone, todayLater)
        assertEquals(DateRepairCategory.UNVERIFIED, mismatchingSamsung.category)
        assertNull(mismatchingSamsung.suggestedInstant)
        assertNull(indexRefreshTarget(mismatchingSamsung, false))
        val earlierName = requireNotNull(filenameCaptureHint("IMG_20260115-WA0001.jpg"))
        val laterName = requireNotNull(filenameCaptureHint("IMG_20260123-WA0001.jpg"))
        for ((indexed, name, category) in listOf(
            Triple("2026-01-15", laterName, DateRepairCategory.UNVERIFIED),
            Triple("2026-01-15", earlierName, DateRepairCategory.UNVERIFIED),
            Triple("2026-01-23", earlierName, DateRepairCategory.NEEDS_REVIEW)
        )) {
            val assessment = assessCaptureDay(instant(indexed), listOf(name), zone, todayLater)
            assertEquals(category, assessment.category)
            assertNull(assessment.suggestedInstant)
            assertNull(indexRefreshTarget(assessment, false))
        }
        val laterOriginalTime = LocalDateTime.parse("2026-01-23T12:00:00")
        val laterOriginal = CaptureEvidence(laterOriginalTime.toLocalDate(), laterOriginalTime,
            ZoneOffset.UTC, CaptureEvidenceSource.EXIF_ORIGINAL)
        val laterOriginalAssessment = assessCaptureDay(instant("2026-01-15"),
            listOf(earlierName, laterOriginal), zone, todayLater)
        assertEquals(DateRepairCategory.SUGGESTED, laterOriginalAssessment.category)
        assertEquals(laterOriginal.instant?.toEpochMilli(), indexRefreshTarget(laterOriginalAssessment, false))
        assertEquals(proposed, assessCaptureDay(current, listOf(original, samsung), zone, todayLater))
        assertEquals(DateRepairCategory.UNVERIFIED, assessCaptureDay(instant("2027-01-01"),
            listOf(requireNotNull(filenameCaptureHint("IMG_20261231-WA0001.jpg"))),
            zone, todayLater).category)
        assertEquals(DateRepairCategory.UNCHANGED, assessCaptureDay(instant("2020-07-02"),
            listOf(original, samsung), zone, todayLater).category)
        val oldMs = instant("2020-07-01")
        assertTrue(indexedDayChangedAfterMove(oldMs, current, current, current, zone))
        assertFalse(indexedDayChangedAfterMove(oldMs, current, oldMs + 60_000, current + 86_400_000, zone))
        assertTrue(indexedDayChangedAfterMove(oldMs, current, null, oldMs, zone))
        assertFalse(indexedDayChangedAfterMove(null, null, current, current, zone))
        assertTrue(indexedDayChangedAfterMove(null, oldMs, null, current, zone))
        assertTrue(indexedDayChangedAfterMove(null, oldMs, null, null, zone))
        assertFalse(indexedDayChangedAfterMove(null, oldMs, oldMs + 60_000, current, zone))
        assertTrue(indexedDayChangedAfterMove(oldMs, current, instant("2020-07-02"), current, zone))
        val manualDay = LocalDate.parse("2020-07-01")
        val manual = dateRepairPreviewStamp(current, original.instant, manualDay, true, zone)
        assertEquals(manualDay, manual.day)
        assertNull(manual.instantMs)
        assertEquals(current, dateRepairPreviewStamp(current, original.instant, manualDay, false, zone).instantMs)
        assertEquals(original.instant?.toEpochMilli(),
            dateRepairPreviewStamp(current, original.instant, null, true, zone).instantMs)
        assertNull(dateRepairPreviewStamp(null, null, null, false, zone).day)
        assertEquals(DateRepairPreviewStamp(manualDay, null), dateRepairPreviewStamp(null, null, manualDay, true, zone))
        // A reliable proposal remains usable in Before/After while the
        // release capability is disabled; it is not permission to repair.
        assertFalse(DATE_INDEX_REFRESH_ENABLED)
        assertEquals(original.instant?.toEpochMilli(), indexRefreshTarget(proposed, false))
        assertNull(indexRefreshTarget(proposed, true))
        assertNull(indexRefreshTarget(proposed.copy(original = original.copy(source = CaptureEvidenceSource.VIDEO_ORIGINAL)), false))
        assertNull(indexRefreshTarget(proposed.copy(category = DateRepairCategory.NEEDS_REVIEW), false))
        assertNull(indexRefreshTarget(null, false))
        val expectedIndex = requireNotNull(indexRefreshTarget(proposed, false))
        assertEquals(IndexRefreshResult.VERIFIED, verifiedIndexRefreshResult(current, expectedIndex, expectedIndex, zone))
        assertEquals(IndexRefreshResult.UNCHANGED, verifiedIndexRefreshResult(current, current, expectedIndex, zone))
        assertEquals(IndexRefreshResult.UNCHANGED, verifiedIndexRefreshResult(null, null, expectedIndex, zone))
        assertEquals(IndexRefreshResult.DIFFERENT_DATE, verifiedIndexRefreshResult(current, null, expectedIndex, zone))
        assertEquals(IndexRefreshResult.DIFFERENT_DATE, verifiedIndexRefreshResult(current, current + 86400000L, expectedIndex, zone))
        assertEquals(IndexRefreshResult.DATE_MATCHES_TIME_UNVERIFIED,
            verifiedIndexRefreshResult(current, expectedIndex + 60000L, expectedIndex, zone))
        val today = LocalDate.parse("2026-01-01")
        val futureTime = today.plusDays(2).atTime(10, 0)
        val future = CaptureEvidence(futureTime.toLocalDate(), futureTime, ZoneOffset.UTC, CaptureEvidenceSource.EXIF_ORIGINAL)
        val futureAssessment = assessCaptureDay(current, listOf(future), zone, today)
        assertEquals(DateRepairCategory.NEEDS_REVIEW, futureAssessment.category)
        assertEquals(DateRepairReason.FUTURE_ORIGINAL_DATE, futureAssessment.reason)
        assertNull(futureAssessment.suggestedInstant)
        assertNull(indexRefreshTarget(futureAssessment, false))
        val crossTime = today.plusDays(1).atTime(1, 0)
        val cross = CaptureEvidence(crossTime.toLocalDate(), crossTime, ZoneOffset.ofHours(14), CaptureEvidenceSource.EXIF_ORIGINAL)
        assertEquals(DateRepairCategory.UNCHANGED, assessCaptureDay(current, listOf(cross), zone, today).category)
        assertEquals(DateRepairCategory.SUGGESTED, assessCaptureDay(instant("2025-12-01"), listOf(cross), zone, today).category)
        val dst = DateRepairScope(LocalDate.parse("2025-03-30"), LocalDate.parse("2025-03-30"))
        assertTrue(dst.includes(instant("2025-03-31") - 1, zone))
        assertFalse(dst.includes(instant("2025-03-31"), zone))
        assertTrue(runCatching { DateRepairScope(LocalDate.parse("2026-01-02"), LocalDate.parse("2026-01-01")) }.isFailure)
    }
}
