package com.marios.swipephotocleaner.data

import org.junit.Assert.*
import org.junit.Test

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
    @Test fun totalsSaturateAndDiskFractionIsBounded() {
        assertEquals(Long.MAX_VALUE, MediaUsage(bytes = Long.MAX_VALUE - 1).add(10).bytes)
        assertEquals(75L, DiskUsage(100, 25).used)
        assertEquals(0.75f, DiskUsage(100, 25).fraction, 0.001f)
        assertEquals(0f, DiskUsage(0, 0).fraction, 0f)
    }
}
