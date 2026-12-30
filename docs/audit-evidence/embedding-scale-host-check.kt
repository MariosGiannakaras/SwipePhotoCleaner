import com.marios.swipephotocleaner.core.EmbeddingIndex
import com.marios.swipephotocleaner.core.EmbeddingGrouping
import java.util.Random
import kotlin.system.measureNanoTime

private fun ms(ns: Long) = "%.2f".format(java.util.Locale.ROOT, ns / 1e6)
private fun randomIndex(n: Int, queries: Int) {
    val rng = Random(534L)
    val index = EmbeddingIndex(n)
    val samples = ArrayList<Pair<Int, IntArray>>()
    val vector = ByteArray(1024)
    val build = measureNanoTime {
        repeat(n) { id ->
            rng.nextBytes(vector)
            val key = index.signature(vector)
            index.add(key, id)
            if (id % (n / queries) == 0 && samples.size < queries) samples.add(id to key)
        }
    }
    var total = 0L; var max = 0; var limited = 0; var self = 0
    val query = measureNanoTime {
        for ((id, key) in samples) {
            val r = index.candidates(key)
            check(r.ids.size <= 512 && r.ids.distinct().size == r.ids.size)
            check(r.ids.all { it in 0 until n })
            if (id in r.ids) self++
            if (r.limited) limited++
            total += r.ids.size
            max = maxOf(max, r.ids.size)
        }
    }
    check(self == queries)
    println("INDEX n=$n queries=$queries build_ms=${ms(build)} query_ms=${ms(query)} candidates_total=$total max=$max limited=$limited self=$self")
}
private fun dense(n: Int) {
    val index = EmbeddingIndex(n)
    val sig = index.signature(ByteArray(1024) { 5 })
    repeat(n) { index.add(sig, it) }
    val found = index.candidates(sig)
    check(found.ids.size == minOf(n,512))
    check(found.limited == (n > 512))
    check(found.ids.distinct().size == found.ids.size)
    check(index.candidates(sig) == found)
    var calls = 0
    val failure = runCatching { index.candidates(sig) { if (++calls == 5) error("cancelled-test") } }.exceptionOrNull()
    check(failure?.message == "cancelled-test")
    println("DENSE_INDEX n=$n candidates=${found.ids.size} limited=${found.limited} deterministic=true cancellation_propagated=true")
}
private suspend fun denseGroup(n: Int, equivalent: Boolean) {
    val vector = ByteArray(1024) { 9 }
    var count = 0L; var limited = 0; var last = 0
    val start = System.nanoTime()
    val groups = EmbeddingGrouping.cluster((0 until n).toList(), {vector},
        matches = { _, _, cosine -> count++; check(cosine == 1.0); true },
        onLimited = { limited++ }, progress = { done, total -> check(total == n && done in last..n); last = done },
        evidenceKey = { if (equivalent) 0 else it })
    val elapsed = System.nanoTime() - start
    check(groups.size == 1 && groups.single() == (0 until n).toList())
    check(limited == 0 && last == n)
    val expected = if (equivalent) n.toLong() - 1 else n.toLong() * (n - 1) / 2
    check(count == expected)
    println("GROUP n=$n equivalent=$equivalent comparisons=$count expected=$expected groups=1 limited=$limited elapsed_ms=${ms(elapsed)}")
}
suspend fun main() {
    randomIndex(1000, 100) // warmup and bounded check
    randomIndex(5000, 1000)
    randomIndex(30000, 1000)
    for (n in listOf(512, 513, 2048)) dense(n)
    for (n in listOf(2000, 4000)) {
        denseGroup(n, true)
        denseGroup(n, false)
    }
    println("HOST_SCALE_CHECKS_PASS")
}
