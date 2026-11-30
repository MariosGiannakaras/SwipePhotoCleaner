package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SortScopeTest {
    private val now = Instant.parse("2026-11-27T10:25:00Z")
    private val zone = ZoneId.of("Europe/Athens")
    private val primary = "external_primary"

    @Test fun folderKeysAreExactVolumeQualifiedAndScopeKeysAreCanonical() {
        val screenshots = SortScope.folderKey(primary, "Pictures/Screenshots/")
        val sameName = SortScope.folderKey("ABCD-1234", "Pictures/Screenshots/")
        val nested = SortScope.folderKey(primary, "Pictures/Screenshots/Nested/")
        assertNotEquals(screenshots, sameName)
        assertNotEquals(screenshots, nested)
        val onlyScreenshots = SortScope(setOf(screenshots))
        assertTrue(onlyScreenshots.containsFolder(primary, "Pictures/Screenshots/"))
        assertFalse(onlyScreenshots.containsFolder("ABCD-1234", "Pictures/Screenshots/"))
        assertFalse(onlyScreenshots.containsFolder(primary, "Pictures/Screenshots/Nested/"))
        assertFalse(onlyScreenshots.containsFolder(primary, "DCIM/Screenshots/"))
        assertTrue(SortScope().containsFolder(primary, "DCIM/Camera/"))
        assertEquals("pair:5", SortScope().cursorKey("pair:5"))
        assertEquals("keep-trash", SortScope().cursorKey("keep-trash"))
        assertEquals(SortScope(linkedSetOf(screenshots, sameName)).cursorKey("pair:5"),
            SortScope(linkedSetOf(sameName, screenshots)).cursorKey("pair:5"))
        assertNotEquals(onlyScreenshots.cursorKey("pair:5"), onlyScreenshots.cursorKey("pair:6"))
        assertNotEquals(onlyScreenshots.cursorKey("keep-trash"),
            onlyScreenshots.copy(range = SortRange.WEEK).cursorKey("keep-trash"))
        assertNotEquals(onlyScreenshots.cursorKey("keep-trash"), SortScope().cursorKey("keep-trash"))
    }

    @Test fun mediaTypeIntersectsDateAndAlbumWithoutChangingExistingPhotoCursors() {
        val baseline = SortScope(setOf(SortScope.folderKey(primary, "DCIM/Camera/")), SortRange.WEEK)
        assertEquals("pair:5", SortScope(mediaType = MediaTypeFilter.PHOTOS).cursorKey("pair:5"))
        assertEquals(baseline.cursorKey("pair:5"), baseline.copy(mediaType = MediaTypeFilter.PHOTOS).cursorKey("pair:5"))
        val keys = MediaTypeFilter.entries.map { baseline.copy(mediaType = it).cursorKey("pair:5") }
        assertEquals(3, keys.toSet().size)
        assertTrue(MediaTypeFilter.ALL.includes(MediaKind.PHOTO))
        assertTrue(MediaTypeFilter.ALL.includes(MediaKind.VIDEO))
        assertTrue(MediaTypeFilter.PHOTOS.includes(MediaKind.PHOTO))
        assertFalse(MediaTypeFilter.PHOTOS.includes(MediaKind.VIDEO))
        assertTrue(MediaTypeFilter.VIDEOS.includes(MediaKind.VIDEO))
        assertFalse(MediaTypeFilter.VIDEOS.includes(MediaKind.PHOTO))
        assertTrue(baseline.copy(mediaType = MediaTypeFilter.VIDEOS).containsFolder(primary, "DCIM/Camera/"))
        assertFalse(baseline.copy(mediaType = MediaTypeFilter.VIDEOS).containsFolder(primary, "Movies/"))
    }

    @Test fun rollingDateBoundsPreferCaptureFallbackAndExcludeUnknownAndFuture() {
        val cutoff = SortRange.WEEK.cutoff(now, zone)!!
        assertEquals(now.toEpochMilli() - 7 * 86_400_000L, cutoff)
        assertEquals(now.toEpochMilli() - 30 * 86_400_000L, SortRange.MONTH.cutoff(now, zone))
        val upper = now.toEpochMilli()
        assertTrue(matchesSortTime(cutoff, null, cutoff, upper))
        assertFalse(matchesSortTime(cutoff - 1, upper, cutoff, upper))
        assertTrue(matchesSortTime(null, cutoff, cutoff, upper))
        assertTrue(matchesSortTime(0, upper, cutoff, upper))
        assertFalse(matchesSortTime(null, 0, cutoff, upper))
        assertFalse(matchesSortTime(upper + 1, upper, cutoff, upper))
        assertTrue(matchesSortTime(null, null, null, upper))
        assertTrue(matchesSortTime(upper + 1, null, null, upper))
        assertEquals(now.atZone(zone).minusMonths(12).toInstant().toEpochMilli(),
            SortRange.YEAR.cutoff(now, zone))
        assertNull(SortRange.ALL.cutoff(now, zone))
    }
    @Test fun alternateOrdersIsolateLegacyCursorAndUnknownSizeSortsLast() {
        val base = SortScope()
        assertNotEquals(base.cursorKey("keep-trash"), base.copy(order = SortOrder.SMALLEST).cursorKey("keep-trash"))
        assertTrue(SortOrder.SMALLEST.value(0, 10) > SortOrder.SMALLEST.value(0, 100))
        assertTrue(SortOrder.SMALLEST.value(0, 100) > SortOrder.SMALLEST.value(0, 0))
        assertTrue(SortOrder.OLDEST.value(10, 0) > SortOrder.OLDEST.value(20, 0))
        assertTrue(SortOrder.LARGEST.value(0, 100) > SortOrder.LARGEST.value(0, 10))
    }

    @Test fun subtreeIsExplicitAndNeverCrossesVolume() {
        val scope = SortScope(setOf(SortScope.folderKey("external_primary", "Pictures/Parent/")))
        assertFalse(scope.containsFolder("external_primary", "Pictures/Parent/Child/"))
        assertTrue(scope.copy(includeSubfolders = true).containsFolder("external_primary", "Pictures/Parent/Child/"))
        assertFalse(scope.copy(includeSubfolders = true).containsFolder("secondary", "Pictures/Parent/Child/"))
        assertFalse(scope.copy(includeSubfolders = true).containsFolder("external_primary", "Pictures/ParentOther/"))
    }

    @Test fun customAndCalendarPeriodKeepExactTimeBounds() {
        val now = java.time.Instant.parse("2026-02-18T12:00:00Z")
        val zone = java.time.ZoneId.of("UTC")
        val calendar = SortScope(range = SortRange.THIS_MONTH)
        assertTrue(calendar.matchesTime(java.time.Instant.parse("2026-02-01T00:00:00Z").toEpochMilli(), null, now, zone))
        assertFalse(calendar.matchesTime(java.time.Instant.parse("2026-01-31T23:59:59Z").toEpochMilli(), null, now, zone))
        val custom = SortScope(range = SortRange.CUSTOM, periodStart = 1000, periodEnd = 2000)
        assertTrue(custom.matchesTime(1000, null, now, zone))
        assertTrue(custom.matchesTime(2000, null, now, zone))
        assertFalse(custom.matchesTime(2001, null, now, zone))
        assertNotEquals(custom.cursorKey("keep-trash"), custom.copy(periodEnd = 3000).cursorKey("keep-trash"))
    }
    @Test fun explicitlyEmptyAlbumsDoNotMatchOrReuseAllCursor() {
        val all = SortScope()
        val none = all.copy(noAlbumsSelected = true)
        assertFalse(none.containsFolder(primary, "Pictures/"))
        assertFalse(none.copy(includeSubfolders = true).containsFolder(primary, "Pictures/Child/"))
        assertNotEquals(all.cursorKey("keep-trash"), none.cursorKey("keep-trash"))
        assertEquals(all.cursorKey("keep-trash"), none.copy(noAlbumsSelected = false).cursorKey("keep-trash"))
    }

    @Test fun inactiveDateBoundsAreIgnoredAndClearedWithoutChangingLegacyCursor() {
        val custom = SortScope(range = SortRange.CUSTOM, periodStart = 1000, periodEnd = 2000)
        val cleared = custom.copy(range = SortRange.ALL)
        assertEquals(SortScope(), cleared.normalized())
        assertEquals(SortScope().cursorKey("keep-trash"), cleared.cursorKey("keep-trash"))
        assertEquals(SortScope(range = SortRange.WEEK).cursorKey("pair:3"),
            custom.copy(range = SortRange.WEEK).cursorKey("pair:3"))
        assertEquals(custom, custom.normalized())
        val since = custom.copy(range = SortRange.SINCE_LAST)
        assertEquals(1000L, since.normalized().periodStart)
        assertNull(since.normalized().periodEnd)
    }
    @Test fun sinceLastReviewUsesAdditionNotCaptureAndFreezesBaseline() {
        val since = SortScope(range = SortRange.SINCE_LAST, periodStart = 2000)
        assertTrue(since.matchesTime(100, 100, now, zone, added = 3000))
        assertFalse(since.matchesTime(3000, 4000, now, zone, added = 100))
        assertTrue(since.matchesTime(100, 100, now, zone, added = 2000))
        assertFalse(since.matchesTime(3000, 4000, now, zone, added = null))
    }

    @Test fun verifiedProcessingPreservesProgressAcrossCurrentScopeChanges() {
        val initial = SortWorkProgress(10, 4, 1, 0, 0)
        assertEquals(0.5f, initial.fraction, 0.0001f)
        val removed = SortWorkProgress(8, 2, 1, 0, 2)
        assertEquals(initial.fraction, removed.fraction, 0.0001f)
        val oneStillInScope = SortWorkProgress(9, 2, 1, 1, 1)
        assertEquals(1, oneStillInScope.processedOutsideScope)
        assertEquals(initial.fraction, oneStillInScope.fraction, 0.0001f)
        assertEquals(0f, SortWorkProgress(0, 0, 0, 0, 0).fraction, 0.0001f)
        // The other five include deferred, unclassified or blocked items:
        // none are automatically counted as completed.
        assertEquals(5L, oneStillInScope.completed)
    }
    @Test fun pendingAgainDoesNotAddHistoricalWorkToCurrentMembership() {
        val previouslyProcessed = SortWorkProgress(2, 0, 0, 1, 0)
        val history = listOf("photo1" to "identity", "photo1" to "identity")
        val current = setOf("photo1" to "identity", "photo2" to "identity2")
        val pendingAgain = SortWorkProgress(2, 1, 0, 0, historicalOutsideScope(history, current))
        assertEquals(1, historicalOutsideScope(history, setOf("photo1" to "replacement")))
        assertEquals(previouslyProcessed.fraction, pendingAgain.fraction, 0.0001f)
        assertEquals(2L, pendingAgain.totalWork)
        assertEquals(0f, SortWorkProgress(2, 0, 0, 0, 0).fraction, 0.0001f)
        assertEquals("pair:1", baseSortMode("pair:1:scope:hash:similar:group"))
        assertEquals("keep-trash", baseSortMode("keep-trash:similar:group"))
    }
}
