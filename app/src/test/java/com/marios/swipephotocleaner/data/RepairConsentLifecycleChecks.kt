package com.marios.swipephotocleaner.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Pure JVM regression of the real completion-lock helper. The synthetic
 * owner models exact pending-token consumption and an outstanding scanner
 * fence; actual coordinator/provider behavior is covered by native probes. */
internal suspend fun repairConsentLifecycleChecks(): Int = coroutineScope {
    class Owner {
        val lock = Mutex()
        var pending: Any? = null
        var busy = false
        var outstanding = false
        var actions = 0
        var cleanups = 0
        var writes = 0

        fun reserve(): Any {
            check(!busy)
            return Any().also { pending = it; busy = true }
        }

        suspend fun cancel(request: Any) = withContext(NonCancellable) {
            lock.withLock {
                if (pending === request) {
                    pending = null
                    busy = false
                    cleanups++
                }
            }
        }

        suspend fun complete(request: Any, action: suspend () -> Unit = {}) =
            withRepairCompletionLock(lock, { cancel(request) }) withLock@ {
                if (pending !== request) return@withLock false
                pending = null
                actions++
                try {
                    action()
                    writes++
                    true
                } finally {
                    if (!outstanding) busy = false
                }
            }
    }

    suspend fun cancelledWhileLocked(owner: Owner, action: suspend () -> Unit) = coroutineScope {
        val job = owner.lock.withLock {
            launch(start = CoroutineStart.UNDISPATCHED) { action() }.also { it.cancel() }
        }
        job.join()
        check(job.isCancelled)
    }

    var cases = 0
    val a = Owner()
    val first = a.reserve()
    cancelledWhileLocked(a) { a.complete(first) }
    check(!a.busy && a.pending == null && a.cleanups == 1 && a.actions == 0 && a.writes == 0)
    check(!a.complete(first))
    cases++

    val second = a.reserve()
    cancelledWhileLocked(a) { a.complete(first) }
    check(a.busy && a.pending === second && a.cleanups == 1 && a.writes == 0)
    check(a.complete(second) && !a.busy && a.actions == 1 && a.writes == 1)
    cases++

    val b = Owner()
    val third = b.reserve()
    cancelledWhileLocked(b) { b.cancel(third) }
    check(!b.busy && b.cleanups == 1 && b.writes == 0)
    cases++

    val c = Owner()
    val fourth = c.reserve()
    val entered = CompletableDeferred<Unit>()
    val active = launch(start = CoroutineStart.UNDISPATCHED) {
        c.complete(fourth) { entered.complete(Unit); awaitCancellation() }
    }
    entered.await()
    active.cancelAndJoin()
    check(!c.busy && c.pending == null && c.actions == 1 && c.cleanups == 0 && c.writes == 0)
    check(!c.complete(fourth))
    cases++

    val fifth = c.reserve()
    c.cancel(fourth)
    check(c.busy && c.pending === fifth && c.cleanups == 0)
    c.cancel(fifth)
    cases++

    val d = Owner()
    val sixth = d.reserve()
    check(runCatching { d.complete(sixth) { error("synthetic failure") } }.exceptionOrNull() is IllegalStateException)
    check(!d.busy && d.actions == 1 && d.cleanups == 0 && d.writes == 0)
    cases++

    val e = Owner()
    val seventh = e.reserve()
    val alreadyCancelled = launch(start = CoroutineStart.UNDISPATCHED) {
        currentCoroutineContext().cancel()
        e.complete(seventh)
    }
    alreadyCancelled.join()
    check(alreadyCancelled.isCancelled && !e.busy && e.pending == null && e.cleanups == 1 && e.actions == 0)
    cases++

    val f = Owner()
    val eighth = f.reserve()
    val scannerStarted = CompletableDeferred<Unit>()
    val scanning = launch(start = CoroutineStart.UNDISPATCHED) {
        f.complete(eighth) {
            f.outstanding = true
            scannerStarted.complete(Unit)
            awaitCancellation()
        }
    }
    scannerStarted.await()
    scanning.cancelAndJoin()
    check(f.busy && f.outstanding && f.pending == null && f.cleanups == 0 && f.actions == 1 && f.writes == 0)
    f.cancel(eighth)
    check(f.busy && f.cleanups == 0)
    cases++
    cases
}
