package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PhotoSimilarityTest {
    @Test fun burstCandidateNeedsRealTimeCompatibleTextureAndIndependentConfirmation() {
        val a = VisualFingerprint(0L, 90, 110, 120, 1.33, true)
        val b = a.copy(hash = (1L shl 20)-1)
        assertTrue(PhotoSimilarity.burstCandidate(a,b,1000L,2000L,.85))
        assertFalse(PhotoSimilarity.similarEvidence(a,b,1000L,2000L,null,null,.85))
        assertFalse(PhotoSimilarity.burstCandidate(a,b,null,2000L,.85))
        assertFalse(PhotoSimilarity.burstCandidate(a,b,1000L,100000L,.85))
        assertFalse(PhotoSimilarity.burstCandidate(a,b.copy(aspect=2.0),1000L,2000L,.85))
        assertFalse(PhotoSimilarity.burstCandidate(a,b.copy(textured=false),1000L,2000L,.85))
        assertFalse(PhotoSimilarity.burstCandidate(a,b,1000L,2000L,Double.NaN))
    }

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
    @Test fun groupingDoesNotTruncateLargeExactSignatureSets() = kotlinx.coroutines.runBlocking {
        val items = (0 until 1000).toList()
        var comparisons = 0
        val started = System.nanoTime()
        val groups = SimilarityGrouping.cluster(items, 6, hash = { 0L },
            matches = { _, _ -> comparisons++; true })
        assertEquals(listOf(items), groups)
        println("DENSE_VISUAL_GROUP n=${items.size} comparisons=$comparisons elapsedMs=${(System.nanoTime()-started)/1_000_000}")
        // A dense real library may take much longer than this cheap synthetic
        // predicate; cancellation must be checked inside member verification.
        var checked = 0
        try {
            SimilarityGrouping.cluster(items, 6, hash = { 0L },
                matches = { _, _ -> checked++; true },
                check = { if (checked >= 4000) throw kotlinx.coroutines.CancellationException() })
            fail("Expected cancellation during dense group verification")
        } catch (_: kotlinx.coroutines.CancellationException) { assertEquals(4000, checked) }
    }

    @Test fun completeLinkAvoidsTransitiveFalsePositiveAndChoosesClosestCluster() = kotlinx.coroutines.runBlocking {
        // 0 and 3 are close; 15 is close to 3 but not 0. No chain merge.
        val values = listOf(0L, 3L, 15L)
        val groups = SimilarityGrouping.cluster(values, 2, hash = { it },
            matches = { a, b -> PhotoSimilarity.distance(a, b) <= 2 })
        assertEquals(listOf(listOf(0L, 3L), listOf(15L)), groups)
        val all = groups.flatten()
        assertEquals(values.toSet(), all.toSet())
        assertEquals(values.size, all.size)
        // Representative 0 is the best confirmed fit for item 1. Group 7
        // has a strictly worse lower bound and must not invoke a costly verifier.
        val checked = mutableListOf<Pair<Long, Long>>()
        val closest = SimilarityGrouping.cluster(listOf(0L, 7L, 1L), 3, hash = { it },
            matches = { a, b -> checked += a to b; a != 7L })
        assertEquals(listOf(listOf(0L, 1L), listOf(7L)), closest)
        assertFalse(1L to 7L in checked)

    }

    @Test fun hammingIndexedCandidateRetrievalMatchesIndependentBruteForceOnLabeledCorpus() {
        val random = java.util.Random(82)
        val corpus = (0 until 500).map { random.nextLong() and Long.MAX_VALUE }
        val labeled = corpus.take(25).flatMap { h -> listOf(h, h xor 3L, h xor 0x3F, h xor 0xFFFF, h.inv()) }
        val all = corpus + labeled
        val index = HammingIndex<Int>()
        all.forEachIndexed { i, h -> index.add(h, i) }
        for (query in labeled) {
            for (radius in listOf(2, 6, 18)) {
                val brute = all.indices.filter { PhotoSimilarity.distance(query, all[it]) <= radius }.toSet()
                assertEquals(brute, index.within(query, radius).toSet())
            }
        }
    }

    @Test fun qualityHintUsesResolutionEdgeDetailAndExposureWithoutClassification() {
        val plain = IntArray(1024) { 0xff808080.toInt() }
        val detailed = IntArray(1024) { if (it % 4 < 2) 0xff202020.toInt() else 0xffe0e0e0.toInt() }
        val low = PhotoQuality.measure(plain, 32, 32, 10_000)
        val high = PhotoQuality.measure(detailed, 32, 32, 4_000_000)
        assertTrue(high.sharpness > low.sharpness)
        assertTrue(high.score > low.score)
        assertTrue(high.exposure in 100.0..150.0)
    }
    @Test fun alternateCenterHashRetrievesFullCropWithoutRelaxingOtherVisualMatches() = kotlinx.coroutines.runBlocking {
        val full = VisualFingerprint(0, 80, 90, 100, 1.0, true)
        val cropped = full.copy(hash = 0xFFFFFF)
        assertFalse(PhotoSimilarity.similarCandidate(full, cropped, 1000L, 2000L))
        assertTrue(PhotoSimilarity.centerCropCandidate(full, cropped, cropped.hash, null))
        assertFalse(PhotoSimilarity.centerCropCandidate(full, cropped.copy(textured = false), cropped.hash, null))
        assertFalse(PhotoSimilarity.centerCropCandidate(full, cropped.copy(red = 255, green = 255, blue = 255), cropped.hash, null))
        val groups = SimilarityGrouping.cluster(listOf(full, cropped), 18, hash = { it.hash },
            matches = { a,b -> PhotoSimilarity.centerCropCandidate(a,b,
                if (a == full) cropped.hash else null, if (b == full) cropped.hash else null) },
            alternateHash = { if (it == full) cropped.hash else null })
        assertEquals(listOf(listOf(full, cropped)), groups)
    }

}
