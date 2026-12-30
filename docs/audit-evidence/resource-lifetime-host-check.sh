#!/usr/bin/env bash
# Run with exact AnalysisLane.kt and MediaStreamDigest.kt as arguments.
set -euo pipefail
lane=$(realpath "$1"); digest=$(realpath "$2")
[[ $(git hash-object "$lane") == 517b62fbb43225aa7f982cc62e1c9ef0d4a74632 ]]
[[ $(git hash-object "$digest") == ec3c6afa7763fe3b772f1f15b8e969ed208b37c2 ]]
coroutines=${COROUTINES_JAR:-$(dirname "$(readlink -f "$(command -v kotlinc)")")/../lib/kotlinx-coroutines-core-jvm.jar}
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
cat > "$work/Uri.kt" <<'KT'
package android.net
class Uri
KT
cat > "$work/ContentResolver.kt" <<'KT'
package android.content
import android.net.Uri
import java.io.InputStream
class ContentResolver(private val open: () -> InputStream?) {
    fun openInputStream(uri: Uri): InputStream? = open()
}
KT
cat > "$work/Harness.kt" <<'KT'
package com.marios.swipephotocleaner.data

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

private class Probe(private val inner: InputStream, private val beforeRead: (Int) -> Unit = {}) : FilterInputStream(inner) {
    var reads = 0
    var closes = 0
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        check(len <= 65536)
        beforeRead(++reads)
        return super.read(b, off, len)
    }
    override fun close() { closes++; super.close() }
}
private fun oracle(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun main() = runBlocking {
    withTimeout(60_000) {
        val lane = AnalysisLane()
        val other = AnalysisLane()
        val active = AtomicInteger()
        val entries = AtomicInteger()
        coroutineScope {
            repeat(400) {
                launch(Dispatchers.Default) {
                    lane.run({}) {
                        check(active.incrementAndGet() == 1)
                        try { yield(); entries.incrementAndGet() }
                        finally { check(active.decrementAndGet() == 0) }
                    }
                }
            }
        }
        check(entries.get() == 400 && active.get() == 0)
        repeat(100) {
            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val owner = launch { lane.run({ error("Unexpected wait") }) { entered.complete(Unit); release.await() } }
                entered.await()
                val waiting = CompletableDeferred<Unit>()
                val waiter = launch { lane.run({ waiting.complete(Unit) }) { error("Cancelled waiter entered") } }
                waiting.await(); waiter.cancelAndJoin()
                check(owner.isActive)
                check(other.run({ error("Independent lane blocked") }) { 17 } == 17)
                val refused = CompletableDeferred<Unit>()
                val badWaiter = launch {
                    try { lane.run({ throw IOException("waiting callback") }) { error("Failed waiter entered") }; error("Callback failure swallowed") }
                    catch (_: IOException) { refused.complete(Unit) }
                }
                refused.await(); badWaiter.join()
                val waitingNext = CompletableDeferred<Unit>()
                val next = async { lane.run({ waitingNext.complete(Unit) }) { 23 } }
                waitingNext.await(); check(!next.isCompleted)
                if (it % 2 == 0) { owner.cancelAndJoin() } else { release.complete(Unit); owner.join() }
                check(next.await() == 23)
            }
            try { lane.run({}) { throw IOException("owner failure") }; error("Owner failure swallowed") }
            catch (_: IOException) { }
            check(lane.run({ error("Lane not released") }) { true })
        }
        val random = Random(534)
        val bytes = random.nextBytes(262_159)
        val file = File.createTempFile("spc-resource-", ".bin")
        try {
            file.writeBytes(bytes)
            val uri = Uri()
            var successes = 0
            repeat(160) { i ->
                val n = listOf(0, 1, 65535, 65536, 65537, bytes.size)[i % 6]
                val sample = bytes.copyOf(n)
                val probe = Probe(ByteArrayInputStream(sample))
                check(hashReadableMediaView(ContentResolver { probe }, uri) == oracle(sample))
                check(probe.closes == 1)
                successes++
            }
            repeat(80) {
                val probe = Probe(file.inputStream())
                check(hashReadableMediaView(ContentResolver { probe }, uri) == oracle(bytes))
                check(probe.closes == 1)
                successes++
            }
            var faults = 0
            repeat(60) {
                val probe = Probe(file.inputStream()) { read -> if (read == 2) throw IOException("read fault") }
                check(runCatching { hashReadableMediaView(ContentResolver { probe }, uri) }.exceptionOrNull() is IOException)
                check(probe.closes == 1 && probe.reads == 2)
                val stalled = object : InputStream() {
                    var closed = 0
                    override fun read(): Int = 0
                    override fun read(b: ByteArray, off: Int, len: Int): Int = 0
                    override fun close() { closed++ }
                }
                check(runCatching { hashReadableMediaView(ContentResolver { stalled }, uri) }.isFailure)
                check(stalled.closed == 1)
                check(runCatching { hashReadableMediaView(ContentResolver { null }, uri) }.isFailure)
                faults += 3
            }
            repeat(100) {
                val job = Job()
                val probe = Probe(file.inputStream()) { read -> if (read == 1) job.cancel() }
                val task = CoroutineScope(job + Dispatchers.Default).async { hashReadableMediaView(ContentResolver { probe }, uri) }
                try { task.await(); error("Cancellation swallowed") } catch (_: CancellationException) { }
                task.join(); job.join()
                check(probe.closes == 1 && probe.reads == 1)
            }
            println("HOST_RESOURCE_LIFETIME_PASS serialized=400 lane_cycles=100 digest_success=$successes digest_faults=$faults digest_cancel=100 seed=534")
        } finally { check(file.delete()) }
    }
}
KT
kotlinc "$lane" "$digest" "$work/Uri.kt" "$work/ContentResolver.kt" "$work/Harness.kt" -cp "$coroutines" -include-runtime -d "$work/check.jar"
java -Xmx512m -cp "$work/check.jar:$coroutines" com.marios.swipephotocleaner.data.HarnessKt
java -Xmx512m -cp "$work/check.jar:$coroutines" com.marios.swipephotocleaner.data.HarnessKt
