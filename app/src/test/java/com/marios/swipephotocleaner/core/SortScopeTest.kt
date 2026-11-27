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
}
