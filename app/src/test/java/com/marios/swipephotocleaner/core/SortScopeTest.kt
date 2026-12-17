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
        // The persisted key is opaque. A human-facing search must decode
        // the canonical identity while the exact key still owns selection.
        assertEquals(primary to "Pictures/Screenshots/", SortScope.decodeFolderKey(screenshots))
        assertEquals("ABCD-1234" to "Pictures/Screenshots/", SortScope.decodeFolderKey(sameName))
        assertEquals(primary to "Pictures/Screenshots/Nested/", SortScope.decodeFolderKey(nested))
        val unicodePath = "Pictures/Στιγμές 2026/"
        assertEquals(primary to unicodePath, SortScope.decodeFolderKey(SortScope.folderKey(primary, unicodePath)))
        assertNull(SortScope.decodeFolderKey("Pictures/Screenshots/"))
        assertNull(SortScope.decodeFolderKey("not!base64"))
        assertNull(SortScope.decodeFolderKey(""))
        assertNull(SortScope.decodeFolderKey(SortScope.folderKey("v", "p") + "="))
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
        for (invalid in listOf(custom.copy(periodStart = null), custom.copy(periodEnd = null),
                custom.copy(periodStart = null, periodEnd = null), custom.copy(periodStart = 2001))) {
            assertFalse(invalid.matchesTime(1500, 1500, now, zone))
            assertFalse(invalid.matchesTime(null, null, now, zone))
            assertTrue(invalid.copy(range = SortRange.ALL).matchesTime(1500, null, now, zone))
        }
        val future = now.toEpochMilli() + 1000
        assertFalse(custom.copy(periodStart = 1000, periodEnd = future).matchesTime(future, null, now, zone))
        assertNotEquals(custom.cursorKey("keep-trash"), custom.copy(periodEnd = 3000).cursorKey("keep-trash"))
        val leap = CalendarRange.month(java.time.YearMonth.of(2024, 2))
        val (first, last) = leap.bounds(zone)
        assertEquals(29L * 24 * 60 * 60 * 1000, last - first + 1)
        assertEquals("Feb 2024", leap.label())
        val scope = custom.copy(periodStart = first, periodEnd = last)
        assertTrue(scope.matchesTime(first, null, now, zone))
        assertTrue(scope.matchesTime(null, last, now, zone))
        assertFalse(scope.matchesTime(last + 1, null, now, zone))
        assertFalse(scope.matchesTime(first - 1, null, now, zone))
        assertEquals(leap, scope.calendarRange(zone))
        assertEquals("Feb 2024", scope.dateFilterLabel(zone))
        val athens = java.time.ZoneId.of("Europe/Athens")
        for ((date, hours) in listOf("2026-03-29" to 23L, "2026-10-25" to 25L)) {
            val day = java.time.LocalDate.parse(date)
            val one = CalendarRange(day, day)
            val (a, b) = one.bounds(athens)
            assertEquals(hours * 60 * 60 * 1000, b - a + 1)
            assertEquals(one, CalendarRange.fromBounds(a, b, athens))
        }
        assertEquals("2–20 Mar 2025", CalendarRange(java.time.LocalDate.parse("2025-03-02"),
            java.time.LocalDate.parse("2025-03-20")).label())

    }
    @Test fun explicitlyEmptyAlbumsDoNotMatchOrReuseAllCursor() {
        val all = SortScope()
        val none = all.copy(noAlbumsSelected = true)
        assertFalse(none.containsFolder(primary, "Pictures/"))
        assertFalse(none.copy(includeSubfolders = true).containsFolder(primary, "Pictures/Child/"))
        assertNotEquals(all.cursorKey("keep-trash"), none.cursorKey("keep-trash"))
        assertEquals(all.cursorKey("keep-trash"), none.copy(noAlbumsSelected = false).cursorKey("keep-trash"))
        val blocked = SortScope.folderKey(primary, "Pictures/Organized/")
        val complement = SortScope(setOf(blocked), allExcept = true)
        assertFalse(complement.containsFolder(primary, "Pictures/Organized/"))
        assertTrue(complement.containsFolder(primary, "Pictures/Organized/Child/"))
        assertFalse(complement.copy(includeSubfolders = true).containsFolder(primary, "Pictures/Organized/Child/"))
        assertTrue(complement.copy(includeSubfolders = true).containsFolder(primary, "Pictures/OrganizedOther/"))
        assertTrue(complement.containsFolder("secondary", "Pictures/Organized/"))
        assertTrue(complement.containsFolder(primary, "Pictures/NewlyAdded/"))
        assertNotEquals(complement.cursorKey("keep-trash"), all.cursorKey("keep-trash"))
        assertNotEquals(complement.cursorKey("keep-trash"), complement.copy(allExcept = false).cursorKey("keep-trash"))
        assertEquals(all.cursorKey("keep-trash"), complement.copy(folders = emptySet()).cursorKey("keep-trash"))
        assertFalse(complement.copy(folders = setOf("invalid-key")).containsFolder(primary, "DCIM/Camera/"))
        // Decodable is not necessarily canonical. A padded or malformed
        // omitted key must fail closed instead of silently including the album.
        val exact = SortScope.folderKey("v", "p")
        fun encode(raw: String) = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(raw.toByteArray(Charsets.UTF_8))
        val badUtf8 = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(byteArrayOf(49, 58, 118, 0xc0.toByte()))
        for (invalid in listOf(exact + "==", encode("01:vp"), encode("2147483647:vp"),
                encode("1:v"), encode("0:p"), badUtf8, "invalid-key")) {
            for (tree in listOf(false, true)) {
                val damaged = complement.copy(folders = setOf(invalid), includeSubfolders = tree)
                assertFalse(damaged.containsFolder("v", "p"))
                assertFalse(damaged.containsFolder(primary, "DCIM/Camera/"))
                assertFalse(damaged.copy(folders = setOf(blocked, invalid)).containsFolder(primary, "Pictures/New/"))
            }
        }
        val unicodePath = "Pictures/Φωτογραφίες/"
        val unicode = SortScope(setOf(SortScope.folderKey(primary, unicodePath)), allExcept = true)
        assertFalse(unicode.containsFolder(primary, unicodePath))
        assertTrue(unicode.containsFolder("secondary", unicodePath))
        assertTrue(unicode.containsFolder(primary, unicodePath + "Child/"))
        assertFalse(unicode.copy(includeSubfolders = true).containsFolder(primary, unicodePath + "Child/"))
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
    @Test fun groupAndAllOrdersShareOnlyExactParentHistoryWithoutDoubleCounting() {
        val scope = SortScope(folders = setOf(SortScope.folderKey(primary, "DCIM/Camera/")),
            range = SortRange.CUSTOM, periodStart = 1000, periodEnd = 2000, includeSubfolders = true)
        val mode = "pair:1"
        val ordinary = scope.cursorKey(mode)
        val oldOrder = scope.copy(order = SortOrder.OLDEST).cursorKey(mode)
        val largestOrder = scope.copy(order = SortOrder.LARGEST).cursorKey(mode)
        assertNotEquals(ordinary, oldOrder)
        val keys = scope.historyCursorKeys(mode)
        assertEquals(4, keys.size)
        assertEquals(keys, scope.copy(order = SortOrder.SMALLEST).historyCursorKeys(mode))
        val group = "$oldOrder:similar:g"
        assertTrue(matchesHistoryScope(group, keys, null))
        assertTrue(matchesHistoryScope("$largestOrder:similar:g", keys, "g"))
        assertTrue(matchesHistoryScope(ordinary, keys, null))
        assertFalse(matchesHistoryScope(ordinary, keys, "g"))
        assertFalse(matchesHistoryScope("$oldOrder:similar:other", keys, "g"))
        assertFalse(matchesHistoryScope(scope.cursorKey("pair:10"), keys, null))
        assertFalse(matchesHistoryScope(scope.copy(periodEnd = 3000).cursorKey(mode), keys, null))
        assertFalse(matchesHistoryScope(scope.copy(mediaType = MediaTypeFilter.ALL).cursorKey(mode), keys, null))
        assertFalse(matchesHistoryScope(scope.copy(includeSubfolders = false).cursorKey(mode), keys, null))
        assertFalse(matchesHistoryScope(scope.copy(noAlbumsSelected = true).cursorKey(mode), keys, null))
        assertFalse(matchesHistoryScope(null, keys, null))
        // Two pending group members become verified and leave the ordinary
        // source. Reopening under any order must preserve progress.
        val prior = SortWorkProgress(4, 2, 0, 0, 0)
        val history = listOf(group to ("a" to "moved-a"), group to ("b" to "moved-b"),
            largestOrder to ("a" to "moved-a"), scope.cursorKey("pair:10") to ("other" to "id"))
        val relevant = history.filter { matchesHistoryScope(it.first, keys, null) }.map { it.second }
        assertEquals(prior.fraction, SortWorkProgress(2, 0, 0, 0,
            historicalOutsideScope(relevant, emptySet())).fraction, 0.0001f)
        // If A remains visible, count the current identity only once.
        assertEquals(prior.fraction, SortWorkProgress(3, 0, 0, 1,
            historicalOutsideScope(relevant, setOf("a" to "moved-a"))).fraction, 0.0001f)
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
