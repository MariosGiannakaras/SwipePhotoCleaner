package com.marios.swipephotocleaner.core

import java.util.Random
import kotlinx.coroutines.runBlocking

/** Host/JVM diagnostic using the production embedding index and exact
 * complete-link predicate. Synthetic vector family is the independent truth;
 * it is never passed to the matcher. Not a MobileNet/image accuracy test. */
internal object ComparisonBoundaryBenchmark {
    private data class Sample(val id: Int, val family: Int, val vector: ByteArray)
    private fun pairs(groups: List<List<Sample>>): Set<Pair<Int, Int>> =
        groups.flatMap { group -> group.flatMapIndexed { i, a ->
            group.drop(i + 1).map { b -> minOf(a.id, b.id) to maxOf(a.id, b.id) }
        } }.toSet()

    private fun report(label: String, expected: Set<Pair<Int, Int>>, actual: Set<Pair<Int, Int>>,
        checks: Long, elapsedMs: Long, limited: Int) {
        val tp = actual.intersect(expected).size
        val fp = (actual - expected).size
        val fn = (expected - actual).size
        val precision = if (actual.isEmpty()) 1.0 else tp.toDouble() / actual.size
        val recall = if (expected.isEmpty()) 1.0 else tp.toDouble() / expected.size
        println("COMPARISON_BOUNDARY $label tp=$tp fp=$fp fn=$fn precision=$precision recall=$recall checks=$checks limited=$limited elapsedMs=$elapsedMs")
        check(fp == 0) { "Synthetic unrelated embedding families merged" }
    }

    suspend fun run() {
        for (size in listOf(63, 64, 65, 256)) {
            val rng = Random(20261217)
            val bases = List((size + 3) / 4) { FloatArray(1024) { rng.nextGaussian().toFloat() } }
            val samples = List(size) { i ->
                val base = bases[i / 4]
                Sample(i, i / 4, requireNotNull(PhotoSimilarity.quantize(
                    FloatArray(1024) { j -> base[j] + .17f * rng.nextGaussian().toFloat() })))
            }.shuffled(Random(91))
            val truth = pairs(samples.groupBy { it.family }.values.toList())
            // Independent exhaustive complete-link reference using the same
            // cosine predicate, not a second approximate retrieval path.
            val reference = mutableListOf<MutableList<Sample>>()
            var referenceChecks = 0L
            val refStart = System.nanoTime()
            for (item in samples) {
                val eligible = reference.mapIndexedNotNull { index, group ->
                    val scores = group.map { member ->
                        referenceChecks++
                        PhotoSimilarity.cosine(item.vector, member.vector)
                    }
                    val worst = scores.minOrNull() ?: -1.0
                    (index to worst).takeIf { worst >= .92 }
                }
                val best = eligible.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }
                    .thenByDescending { reference[it.first].size }.thenBy { it.first }).firstOrNull()
                if (best == null) reference += mutableListOf(item) else reference[best.first] += item
            }
            val referencePairs = pairs(reference)
            report("exhaustive-n=$size", truth, referencePairs, referenceChecks,
                (System.nanoTime() - refStart) / 1_000_000, 0)
            check(referencePairs == truth) { "Synthetic labels disagree with exhaustive cosine reference" }
            var checks = 0L
            var limited = 0
            var last = 0
            val start = System.nanoTime()
            val actual = EmbeddingGrouping.cluster(samples, { it.vector },
                matches = { _, _, cosine -> checks++; cosine >= .92 },
                onLimited = { limited++ }, progress = { done, total ->
                    check(total == size && done in last..total); last = done
                })
            check(actual.flatten().map { it.id }.sorted() == (0 until size).toList())
            check(last == size)
            val observed = pairs(actual)
            report("production-n=$size", truth, observed, checks, (System.nanoTime() - start) / 1_000_000, limited)
            // <=64 is required to match the exhaustive reference. Larger
            // LSH recall is measured, not turned into a fabricated PASS.
            if (size <= 64) check(observed == referencePairs && limited == 0)
        }

        // Dense equal-vector witnesses with distinct non-vector evidence.
        // Match predicate depends on evidence, never on a family label.
        val q = ByteArray(1024) { (it % 17 - 8).toByte() }
        val dense = (0 until 620).map { Sample(it, it % 2, q.copyOf()) }
        val fingerprints = dense.associate { sample ->
            sample.id to VisualFingerprint(0L, if (sample.id % 2 == 0) 10 else 240,
                if (sample.id % 2 == 0) 10 else 240, if (sample.id % 2 == 0) 10 else 240, 1.0, true)
        }
        var checks = 0L
        var limited = 0
        val start = System.nanoTime()
        val actual = EmbeddingGrouping.cluster(dense, { it.vector },
            matches = { a, b, cosine ->
                checks++
                PhotoSimilarity.similarEvidence(fingerprints.getValue(a.id), fingerprints.getValue(b.id),
                    null, null, null, null, cosine)
            }, onLimited = { limited++ }, evidenceKey = { fingerprints.getValue(it.id) })
        val truth = pairs(dense.groupBy { it.family }.values.toList())
        val observed = pairs(actual)
        report("production-dense-n=620", truth, observed, checks, (System.nanoTime() - start) / 1_000_000, limited)
        check(observed == truth && limited == 0 && checks < 2000)
        val index = EmbeddingIndex(620)
        val signature = index.signature(q)
        repeat(620) { index.add(signature, it) }
        val candidates = index.candidates(signature)
        check(candidates.limited && candidates.ids.size == 512 && candidates.ids.toSet().size == 512)
        println("COMPARISON_BOUNDARY dense-candidate-limit total=620 retrieved=${candidates.ids.size} limited=${candidates.limited}")
    }
}

fun main() = runBlocking { ComparisonBoundaryBenchmark.run() }
