package com.marios.swipephotocleaner.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

class EmbeddingIndexTest {
    @Test fun smallScopeComparesEveryRepresentativeEvenWhenLshOmitsIt() = runBlocking {
        ComparisonBoundaryBenchmark.run()
        val first = ByteArray(1024) { 3 }
        val second = ByteArray(1024) { -3 }
        var comparisons = 0
        val groups = EmbeddingGrouping.cluster(listOf(first,second), { it },
            { _,_,_ -> comparisons++; false })
        assertEquals(1, comparisons)
        assertEquals(2, groups.size)
    }

    private fun vector(random: Random): FloatArray = FloatArray(1024) { random.nextGaussian().toFloat() }
    private fun quantized(v: FloatArray) = requireNotNull(PhotoSimilarity.quantize(v))

    @Test fun independentIndexRetrievesCloseVectorsWithoutPerceptualHashes() {
        val random = Random(951)
        val originals = List(240) { vector(random) }
        val base = originals.map(::quantized)
        val index = EmbeddingIndex(base.size)
        base.forEachIndexed { id, v -> index.add(index.signature(v), id) }
        var retrieved = 0
        for (i in originals.indices) {
            val query = quantized(FloatArray(1024) { j -> originals[i][j] + .21f * random.nextGaussian().toFloat() })
            assertTrue(PhotoSimilarity.cosine(query, base[i]) >= .96)
            val candidates = index.candidates(index.signature(query))
            assertFalse(candidates.limited)
            if (i in candidates.ids) retrieved++
        }
        assertTrue("close-pair recall $retrieved / ${base.size}", retrieved >= 235)
    }

    @Test fun exactCosineAndPhotoEvidenceAreRequiredForIndependentMatch() {
        val a = VisualFingerprint(0, 80, 90, 100, 1.0, true)
        val b = a.copy(hash = 0xFFFFFFFFFFFF)
        assertFalse(PhotoSimilarity.similarCandidate(a,b,null,null))
        assertFalse(PhotoSimilarity.similarEvidence(a,b,null,null,null,null,.919))
        assertTrue(PhotoSimilarity.similarEvidence(a,b,null,null,null,null,.92))
        assertFalse(PhotoSimilarity.similarEvidence(a,b.copy(red=250,green=250,blue=250),
            null,null,null,null,.999))
        assertFalse(PhotoSimilarity.similarEvidence(a,b.copy(textured=false),null,null,null,null,1.0))
        assertTrue(PhotoSimilarity.similarEvidence(a,a,null,null,null,null,.90))
        assertFalse(PhotoSimilarity.similarEvidence(a,a,null,null,null,null,.899))
    }

    @Test fun completeLinkRejectsTransitiveChainAndKeepsEveryInput() = runBlocking {
        // Adjacent vectors pass .93, endpoints fail after quantization.
        val random = Random(42)
        val x = vector(random); val y = vector(random)
        fun angle(degrees: Int): ByteArray {
            val theta = Math.toRadians(degrees.toDouble())
            return quantized(FloatArray(1024) { i ->
                (cos(theta) * x[i] + sin(theta) * y[i]).toFloat()
            })
        }
        val vectors = listOf(angle(0),angle(16),angle(32))
        assertTrue(PhotoSimilarity.cosine(vectors[0],vectors[1]) >= .93)
        assertTrue(PhotoSimilarity.cosine(vectors[1],vectors[2]) >= .93)
        assertTrue(PhotoSimilarity.cosine(vectors[0],vectors[2]) < .93)
        val items = vectors.indices.toList()
        val groups = EmbeddingGrouping.cluster(items,{ vectors[it] },{ _,_,cosine -> cosine >= .93 })
        assertEquals(listOf(0,1,2), groups.flatten().sorted())
        assertEquals(2, groups.size)
        assertTrue(groups.all { group -> group.all { a -> group.all { b ->
            PhotoSimilarity.cosine(vectors[a],vectors[b]) >= .93
        } } })
    }

    @Test fun hugeSingleGroupIsNotTruncated() = runBlocking {
        val q = quantized(vector(Random(42)))
        val items = (0 until 150).toList()
        var comparisons = 0
        val started = System.nanoTime()
        assertEquals(listOf(items), EmbeddingGrouping.cluster(items,{q},{_,_,c->comparisons++; c>=.99}))
        println("DENSE_EMBEDDING_GROUP n=${items.size} comparisons=$comparisons elapsedMs=${(System.nanoTime()-started)/1_000_000}")
        var checked = 0
        try {
            EmbeddingGrouping.cluster(items, { q }, { _, _, c -> checked++; c >= .99 },
                check = { if (checked >= 4000) throw kotlinx.coroutines.CancellationException() })
            fail("Expected cancellation during dense embedding verification")
        } catch (_: kotlinx.coroutines.CancellationException) { assertEquals(4000, checked) }
    }

    @Test fun denseCandidateLimitIsExplicitAndCancellationIsChecked() {
        val q = quantized(vector(Random(44)))
        val index = EmbeddingIndex(620)
        val signature = index.signature(q)
        repeat(620) { index.add(signature,it) }
        val result = index.candidates(signature)
        assertTrue(result.limited)
        assertEquals(512,result.ids.size)
        assertEquals(512,result.ids.toSet().size)
        try {
            index.candidates(signature) { throw kotlinx.coroutines.CancellationException("cancelled") }
            fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) { }
    }
    @Test fun denseIdenticalEmbeddingsStillVerifyIndividualEvidence() = runBlocking {
        val q = quantized(vector(Random(42)))
        val inputs = (0 until 1000).toList()
        var reads = 0
        var comparisons = 0
        val started = System.nanoTime()
        val expectedCosine = PhotoSimilarity.cosine(q, q)
        val groups = EmbeddingGrouping.cluster(inputs, { reads++; q.copyOf() }, { a, b, cosine ->
            comparisons++
            assertEquals(expectedCosine, cosine, 0.0)
            // Different per-photo evidence must not be hidden by equal embeddings.
            a % 2 == b % 2
        })
        assertEquals(inputs.size, reads)
        assertEquals(2, groups.size)
        assertEquals(inputs, groups.flatten().sorted())
        assertTrue(groups.all { group -> group.all { it % 2 == group.first() % 2 } })
        println("DENSE_REPEATED_EMBEDDINGS n=${inputs.size} pairs=$comparisons elapsedMs=${(System.nanoTime()-started)/1_000_000}")
    }

    @Test fun equivalentFullEvidenceCanSkipRepeatedPairsWithoutMergingDistinctEvidence() = runBlocking {
        val items = (0 until 2000).toList()
        val vector = ByteArray(1024) { (it % 7 + 2).toByte() }
        var comparisons = 0L
        val groups = EmbeddingGrouping.cluster(items, vector = { vector },
            matches = { a, b, cosine ->
                comparisons++
                cosine == 1.0 && a % 2 == b % 2
            }, evidenceKey = { it % 2 })
        assertEquals(listOf(1000, 1000), groups.map { it.size })
        assertTrue(groups.all { g -> g.map { it % 2 }.distinct().size == 1 })
        assertTrue("Only identical full evidence may be reused", comparisons < 4000)
        println("DENSE_IDENTICAL_EVIDENCE n=${items.size} pairs=$comparisons")
    }

    @Test fun denseDistinctVectorsPreserveReferenceCosineAndProgress() = runBlocking {
        val base = ByteArray(1024) { (it % 17 - 8).toByte() }
        val vectors = List(1024) { index -> base.copyOf().apply { this[index] = (this[index] + 1).toByte() } }
        var pairs = 0L
        var last = 0
        var progressCalls = 0
        val started = System.nanoTime()
        val groups = EmbeddingGrouping.cluster(vectors.indices.toList(), vector = { vectors[it] },
            matches = { a, b, cosine ->
                if (pairs % 997 == 0L) assertEquals(PhotoSimilarity.cosine(vectors[a], vectors[b]), cosine, 0.0)
                pairs++
                cosine >= .92
            }, progress = { done, total ->
                assertEquals(vectors.size, total)
                assertTrue(done >= last)
                last = done; progressCalls++
            })
        assertEquals(listOf(vectors.size), groups.map { it.size })
        assertEquals(1024L * 1023 / 2, pairs)
        assertEquals(vectors.size, last)
        assertTrue(progressCalls > vectors.size / 16)
        println("DENSE_DISTINCT_EMBEDDINGS n=${vectors.size} pairs=$pairs elapsedMs=${(System.nanoTime()-started)/1_000_000}")
    }
}
