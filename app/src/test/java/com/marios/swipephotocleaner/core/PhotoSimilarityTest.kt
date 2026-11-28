package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PhotoSimilarityTest {
    @Test fun radiusIndexMatchesBruteForceIncludingDifferentPrefixes() {
        val hashes = (0..1000).map { Random(it).nextLong() } + listOf(0L, Long.MIN_VALUE, 128L, 0L)
        val index = HammingIndex<Int>()
        hashes.forEachIndexed { i, hash -> index.add(hash, i) }
        for (query in hashes.take(40) + listOf(0L, Long.MIN_VALUE)) for (radius in listOf(0, 1, 6, 18)) {
            assertEquals(hashes.indices.filter { PhotoSimilarity.distance(query, hashes[it]) <= radius }.toSet(),
                index.within(query, radius).toSet())
        }
    }

    @Test fun largeSyntheticIndexPreservesCandidatesAndCanCancel() {
        val random = Random(20261128)
        val hashes = List(10_240) { random.nextLong() and Long.MAX_VALUE }
        val index = HammingIndex<Int>()
        val started = System.nanoTime()
        hashes.forEachIndexed { i, hash -> index.add(hash, i) }
        val built = System.nanoTime()
        for (query in hashes.filterIndexed { i, _ -> i % 160 == 0 }) for (radius in listOf(6, 18)) {
            assertEquals(hashes.indices.filter { PhotoSimilarity.distance(query, hashes[it]) <= radius }.toSet(),
                index.within(query, radius).toSet())
        }
        val elapsed = System.nanoTime()
        println("SIMILARITY_INDEX_10K buildMs=${(built-started)/1_000_000} queriesMs=${(elapsed-built)/1_000_000}")
        // The exact root query at radius 18 may legitimately prune every
        // child. A radius of 64 deterministically visits the entire index,
        // so cancelling at the tenth visited node exercises traversal.
        var visited = 0
        try {
            index.within(hashes.first(), 64) {
                if (++visited == 10) throw java.util.concurrent.CancellationException("test")
            }
            fail("Cancellation was not observed during traversal")
        } catch (_: java.util.concurrent.CancellationException) {
            assertEquals(10, visited)
        }
        // Even a query pruned at the root must observe cancellation.
        try {
            index.within(hashes.first(), 18) {
                throw java.util.concurrent.CancellationException("test")
            }
            fail("Cancellation was not observed at the root")
        } catch (_: java.util.concurrent.CancellationException) {
            // Expected.
        }
    }

    @Test fun uniformImagesAndColorOrAspectMismatchAreNotNearDuplicates() {
        val uniform = PhotoSimilarity.fingerprint(IntArray(1024) { 0xFF112233.toInt() }, 32, 32)
        assertFalse(uniform.textured)
        assertFalse(PhotoSimilarity.visualMatch(uniform, uniform, false))
        val sample = VisualFingerprint(0, 80, 90, 100, 1.0, true)
        assertTrue(PhotoSimilarity.visualMatch(sample, sample.copy(hash = 7), false))
        assertFalse(PhotoSimilarity.visualMatch(sample, sample.copy(hash = 7), true))
        assertFalse(PhotoSimilarity.visualMatch(sample, sample.copy(aspect = 2.0), false))
        assertFalse(PhotoSimilarity.visualMatch(sample, sample.copy(red = 255, green = 255, blue = 255), false))
    }

    @Test fun timeCanWidenCandidateSearchButNotGuaranteeSimilarity() {
        val sample = VisualFingerprint(0, 80, 90, 100, 1.0, true)
        val altered = sample.copy(hash = 0xFFFF)
        assertTrue(PhotoSimilarity.similarCandidate(sample, altered, 1000L, 1500L))
        assertFalse(PhotoSimilarity.similarCandidate(sample, altered, null, null))
        assertFalse(PhotoSimilarity.similarCandidate(sample, altered, 1000L, 100_000L))
    }

    @Test fun normalizedVectorsRejectInvalidAndDistinguishOpposites() {
        val a = PhotoSimilarity.quantize(floatArrayOf(1f, 2f, 3f))!!
        val b = PhotoSimilarity.quantize(floatArrayOf(2f, 4f, 6f))!!
        assertEquals(1.0, PhotoSimilarity.cosine(a, b), 0.00001)
        assertEquals(-1.0, PhotoSimilarity.cosine(a, PhotoSimilarity.quantize(floatArrayOf(-1f, -2f, -3f))!!), 0.00001)
        assertNull(PhotoSimilarity.quantize(floatArrayOf(0f, 0f)))
        assertNull(PhotoSimilarity.quantize(floatArrayOf(Float.NaN, 1f)))
    }

    @Test fun samePatternHashIsDeterministicAndHasTexture() {
        val pixels = IntArray(1024) { i ->
            val gray = (i * 31 + (i / 32) * 9) % 256
            (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
        val a = PhotoSimilarity.fingerprint(pixels, 320, 320)
        val b = PhotoSimilarity.fingerprint(pixels, 640, 640)
        assertTrue(a.textured)
        assertEquals(0, PhotoSimilarity.distance(a.hash, b.hash))
        assertTrue(PhotoSimilarity.visualMatch(a, b, false))
    }
}
