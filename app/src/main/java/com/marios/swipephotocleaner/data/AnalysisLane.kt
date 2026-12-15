package com.marios.swipephotocleaner.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** One independent, cancellable resource lane. Visual analysis and exact
 * byte hashing use separate instances; neither owns the media mutation lock.
 * Cancellation while waiting never acquires or releases another task's lock. */
internal class AnalysisLane {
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
