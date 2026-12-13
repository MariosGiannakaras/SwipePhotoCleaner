package com.marios.swipephotocleaner.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Cancellation can happen while waiting for the shared lock, before the
 * completion body consumes its one-shot request. Cleanup must also run in
 * that case, under the same lock, and only for the exact pending request.
 * Do not make the completion or any provider work noncancellable. */
internal suspend fun <T> withRepairCompletionLock(lock: Mutex,
    cancelPending: suspend () -> Unit, action: suspend () -> T): T = try {
    lock.withLock {
        currentCoroutineContext().ensureActive()
        action()
    }
} catch (cancelled: CancellationException) {
    withContext(NonCancellable) { cancelPending() }
    throw cancelled
}
