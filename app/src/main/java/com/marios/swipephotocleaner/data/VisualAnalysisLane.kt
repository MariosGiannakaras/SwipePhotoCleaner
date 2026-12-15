package com.marios.swipephotocleaner.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** Serialize only the shared visual scanner/model/cache pipeline. Exact byte
 * hashing, metadata analysis and physical-operation ownership are independent.
 * Cancellation while waiting never acquires or releases another task's lock. */
internal class VisualAnalysisLane {
    private val mutex = Mutex()

    suspend fun <T> run(onWaiting: suspend () -> Unit, work: suspend () -> T): T {
        if (!mutex.tryLock()) {
            onWaiting()
            mutex.lock()
        }
        try {
            currentCoroutineContext().ensureActive()
            return work()
        } finally {
            mutex.unlock()
        }
    }
}
