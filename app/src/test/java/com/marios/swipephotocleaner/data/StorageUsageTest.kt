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
        assertEquals(MediaUsage(3,30,1), primary.photos)
        assertEquals(MediaUsage(4,510,1), all.photos)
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
        assertEquals(MediaUsage(3,12,1), totals.photos)
        // The same shared classifier is consumed by visual/semantic analysis.
        val cases = listOf(
            Triple("DCIM/Screenshots/", "renamed.jpg", true),
            Triple("Pictures/sCrEeNsHoTs/", "imported.png", true),
            Triple("Pictures/", "Screenshot_20261024_212755.jpg", true),
            Triple("Download/", "screenshot-2026-10-24.png", true),
            Triple("Pictures/NotScreenshots/", "ordinary.jpg", false),
            Triple("Pictures/ScreenshotEdits/", "ordinary.jpg", false),
            Triple("DCIM/Camera/", "camera_photo_about_screenshots.jpg", false),
            Triple("DCIM/Camera/", "20261024_212755.jpg", false),
            Triple("Download/", "renamed.png", false)
        )
        for ((path, name, expected) in cases) {
            assertEquals("$path$name", expected, isScreenshot(MediaKind.PHOTO, path, name))
            assertFalse(isScreenshot(MediaKind.VIDEO, path, name))
            val one = StorageCategories().add(MediaKind.PHOTO, path, name, 5)
            assertEquals(MediaUsage(1,5,0), one.photos)
            assertEquals(if (expected) 1L else 0L, one.screenshots.count)
        }
    }
    @Test fun totalsSaturateAndDiskFractionIsBounded() {
        assertEquals(Long.MAX_VALUE, MediaUsage(bytes = Long.MAX_VALUE - 1).add(10).bytes)
        assertEquals(Long.MAX_VALUE, StorageCategories(
            images = MediaUsage(bytes = Long.MAX_VALUE - 1),
            screenshots = MediaUsage(bytes = 10)).photos.bytes)
        assertEquals(75L, DiskUsage(100, 25).used)
        assertEquals(0.75f, DiskUsage(100, 25).fraction, 0.001f)
        assertEquals(0f, DiskUsage(0, 0).fraction, 0f)
    }
}
