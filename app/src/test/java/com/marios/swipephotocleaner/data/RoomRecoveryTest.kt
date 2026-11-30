package com.marios.swipephotocleaner.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RoomRecoveryTest {
    @Test fun withdrawalOfStaleRowsAndSuccessfulRetryAreDistinctFromEmptyData() = runBlocking {
        var attempts = 0
        val faults = mutableListOf<Boolean>()
        val delays = mutableListOf<Long>()
        val rows = recoverableRoomRows(flow {
            if (attempts++ == 0) {
                emit(listOf("old"))
                throw IllegalStateException("synthetic storage failure")
            }
            emit(emptyList<String>())
            emit(listOf("new"))
        }, onFault = { faults += it }, backoff = { delays += it }).take(4).toList()
        assertEquals(listOf(listOf("old"), null, emptyList<String>(), listOf("new")), rows)
        assertEquals(listOf(false, true, false, false), faults)
        assertEquals(listOf(0L), delays)
    }

    @Test fun failedDecisionProjectionIsUnknownUntilACompleteSnapshotReturns() = runBlocking {
        val loaded = DecisionSnapshot(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), listOf("pair:1"))
        var attempts = 0
        val faults = mutableListOf<Boolean>()
        val snapshots = recoverableRoomRows(flow {
            if (attempts++ == 0) {
                emit(loaded)
                error("processed history query failed")
            }
            emit(loaded.copy(progressKeys = listOf("pair:2")))
        }, onFault = { faults += it }, backoff = {}).take(3).toList()
        assertEquals(listOf(loaded, null, loaded.copy(progressKeys = listOf("pair:2"))), snapshots)
        assertEquals(listOf(false, true, false), faults)
    }

    @Test fun coroutineCancellationDoesNotBecomeStorageFailureOrRetry() {
        val faults = mutableListOf<Boolean>()
        try {
            runBlocking {
                recoverableRoomRows(flow<List<String>> {
                    throw CancellationException("synthetic cancellation")
                }, onFault = { faults += it }, backoff = { fail("Cancellation retried") }).toList()
            }
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) {
            assertTrue(faults.isEmpty())
        }
    }
}
