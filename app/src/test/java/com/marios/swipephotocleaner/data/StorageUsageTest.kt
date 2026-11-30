package com.marios.swipephotocleaner.data

import org.junit.Assert.*
import org.junit.Test
import com.marios.swipephotocleaner.core.MediaKind

class StorageUsageTest {
    @Test fun knownUnknownAndZeroAreDistinguished() {
        val usage = MediaUsage().add(123).add(null).add(-1).add(0)
        assertEquals(4L, usage.count)
        assertEquals(123L, usage.bytes)
        assertEquals(2L, usage.unknownSizes)
    }
    @Test fun primarySegmentsAreDisjointAndResidualIncludesUnknown() {
        val primary = StorageCategories(MediaUsage(2, 20, 1), MediaUsage(1, 10), MediaUsage(1, 15))
        val all = primary.copy(images = MediaUsage(3, 500, 1))
        assertEquals(listOf(20L, 15L, 10L, 30L, 25L),
            StorageUsage(all, primary).segments(DiskUsage(100, 25)))
        assertNull(StorageUsage(all, primary).segments(DiskUsage(40, 10)))
        assertNull(StorageUsage(all, primary).segments(DiskUsage(100, 101)))
    }
    @Test fun classificationIsExclusiveAndAmbiguousFolderNamesAreNotScreenshots() {
        val totals = StorageCategories()
            .add(MediaKind.PHOTO, "Pictures/Screenshots/", "a.png", 12)
            .add(MediaKind.PHOTO, "Pictures/NotScreenshots/", "a.png", 0)
            .add(MediaKind.PHOTO, "Pictures/", "Screenshot_2026.png", null)
            .add(MediaKind.VIDEO, "Pictures/Screenshots/", "Screenshot_recording.mp4", 40)
        assertEquals(MediaUsage(1,0,0), totals.images)
        assertEquals(MediaUsage(2,12,1), totals.screenshots)
        assertEquals(MediaUsage(1,40,0), totals.videos)
    }
    @Test fun totalsSaturateAndDiskFractionIsBounded() {
        assertEquals(Long.MAX_VALUE, MediaUsage(bytes = Long.MAX_VALUE - 1).add(10).bytes)
        assertEquals(75L, DiskUsage(100, 25).used)
        assertEquals(0.75f, DiskUsage(100, 25).fraction, 0.001f)
        assertEquals(0f, DiskUsage(0, 0).fraction, 0f)
    }
}
