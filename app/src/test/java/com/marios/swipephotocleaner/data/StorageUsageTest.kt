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
    @Test fun totalsSaturateAndDiskFractionIsBounded() {
        assertEquals(Long.MAX_VALUE, MediaUsage(bytes = Long.MAX_VALUE - 1).add(10).bytes)
        assertEquals(75L, DiskUsage(100, 25).used)
        assertEquals(0.75f, DiskUsage(100, 25).fraction, 0.001f)
        assertEquals(0f, DiskUsage(0, 0).fraction, 0f)
    }
}
