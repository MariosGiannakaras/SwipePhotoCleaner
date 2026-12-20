package com.marios.swipephotocleaner.data

import android.net.Uri
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SimilarityKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GroupedPhotosRobolectricTest {
    private fun photo(id: Long, name: String, path: String = "DCIM/Camera/", volume: String = "external_primary") =
        GalleryPhoto(id, Uri.parse("content://media/$volume/images/media/$id"), volume, path, name, 1_800_000L, 1_800_000L, 100)

    @Test fun hundredFrameBurstUsesOneCardAndNeverWidensLiveScope() {
        val frames = (1L..100).map {
            photo(it, "20261208_131415_${it.toString().padStart(3, '0')}.jpg")
        }
        val single = photo(101, "ordinary.jpg")
        val unrelated = photo(102, "20261208_131415_001.jpg", "Pictures/Other/")
        val otherVolume = photo(103, "20261208_131415_001.jpg", volume = "other")
        val video = photo(104, "20261208_131415_101.jpg").copy(kind = MediaKind.VIDEO)
        val groups = burstGroups(frames + listOf(single, unrelated, otherVolume, video))
        assertEquals(frames, groups.single().photos)
        val filtered = frames.drop(10).reversed() + single
        val deck = burstDeckMembers(filtered, groups)
        assertEquals(filtered.first(), deck.keys.single())
        assertEquals(filtered.dropLast(1), deck.values.single())
        val folded = deck.values.flatten().toSet() - deck.keys
        assertEquals(filtered[1], nextAfterInspectedPhoto(filtered, folded, deck.values.single(), filtered.first()))
        assertEquals(single, nextAfterInspectedPhoto(listOf(frames.last(), single), emptySet(), emptyList(), frames.last()))
        assertNull(nextAfterInspectedPhoto(listOf(single), emptySet(), emptyList(), single))
        // An unrelated folded frame must not displace its own representative.
        assertEquals(single, nextAfterInspectedPhoto(listOf(unrelated, frames[1], single),
            setOf(frames[1]), emptyList(), unrelated))
        assertTrue(runCatching { nextAfterInspectedPhoto(filtered, folded, deck.values.single(), unrelated) }.isFailure)
        assertEquals(emptyMap<GalleryPhoto, List<GalleryPhoto>>(), burstDeckMembers(listOf(frames.last(), single), groups))
        assertTrue(burstGroups(frames + photo(105, frames.first().name)).isEmpty())

        val actualVideo = video.copy(uri = Uri.parse("content://media/external_primary/video/media/${video.id}"))
        val unknown = single.copy(size = 0, sizeKnown = false)
        val screenshot = unrelated.copy(name = "Screenshot_20261208.jpg")
        val media = frames + listOf(unknown, screenshot, actualVideo)
        val inventory = ComparisonSnapshot(media, MediaAccess.FULL, MediaAccess.LIMITED, true)
        assertEquals(102, inventory.photos.size)
        assertEquals(listOf(actualVideo), inventory.videos)
        assertEquals(102, inventory.exactCandidates)
        assertEquals(1, inventory.unknownExactSizes)
        assertEquals(1, inventory.estimatedScreenshots)
        assertTrue(runCatching { ComparisonSnapshot(media + frames.first(), MediaAccess.FULL, MediaAccess.LIMITED, true) }.isFailure)
        assertTrue(runCatching { ComparisonSnapshot(media, MediaAccess.FULL, MediaAccess.DENIED, true) }.isFailure)
        assertTrue(runCatching { ComparisonSnapshot(listOf(video), MediaAccess.FULL, MediaAccess.FULL, true) }.isFailure)
        assertTrue(runCatching { ComparisonSnapshot(listOf(single, single.copy(name = "changed.jpg")), MediaAccess.FULL, MediaAccess.FULL, true) }.isFailure)

        kotlinx.coroutines.runBlocking {
            val a = frames.first()
            val b = frames[1]
            val canonical = SimilarityGroup(SimilarityKind.EXACT, listOf(a, b, actualVideo),
                exactSets = listOf(setOf(a.uri.toString(), b.uri.toString(), actualVideo.uri.toString())))
            val exact = DuplicateFolderScan(listOf(canonical), 1, unverified = setOf(unknown))
            assertEquals(listOf(listOf(a, b)), comparisonPhotoAtoms(inventory, exact))
            var exactCalls = 0
            var visualCalls = 0
            val progress = mutableListOf<ComparisonProgress>()
            val result = runComparisonStages(inventory, { true }, { true },
                exactScan = { exactCalls++; exact },
                visualScan = { atoms ->
                    visualCalls++
                    assertEquals(listOf(listOf(a, b)), atoms)
                    SimilarityResult(listOf(SimilarityGroup(SimilarityKind.VISUAL, listOf(a, b, frames[2]))),
                        0, true, false)
                }, progress = { progress += it })
            assertEquals(1, exactCalls)
            assertEquals(1, visualCalls)
            assertEquals(ComparisonCompletion.PARTIAL, result.exact.completion)
            assertEquals(listOf(canonical), result.exact.groups)
            assertEquals(ComparisonCompletion.PARTIAL, result.visual.completion)
            assertEquals(ComparisonCompletion.PARTIAL, result.similar.completion)
            assertEquals(ComparisonCompletion.COMPLETE, result.burst.completion)
            assertEquals(ComparisonStage.VERIFYING, progress.last().stage)
            val stale = runComparisonStages(inventory, { true }, { it != actualVideo },
                exactScan = { exact }, visualScan = { error("Visual decoder failed") }, progress = {})
            assertTrue(stale.exact.groups.isEmpty())
            assertEquals(ComparisonCompletion.PARTIAL, stale.exact.completion)
            assertEquals(ComparisonCompletion.FAILED, stale.visual.completion)
            assertEquals(ComparisonCompletion.COMPLETE, stale.burst.completion)
            val noExact = runComparisonStages(inventory, { true }, { true },
                exactScan = { error("Exact reader failed") },
                visualScan = { atoms ->
                    assertTrue(atoms.isEmpty())
                    SimilarityResult(emptyList(), 0, false, false)
                }, progress = {})
            assertEquals(ComparisonCompletion.FAILED, noExact.exact.completion)
            assertEquals(ComparisonCompletion.PARTIAL, noExact.visual.completion)
            assertEquals(ComparisonCompletion.PARTIAL, noExact.similar.completion)
            val independent = runComparisonStages(inventory, { true }, { true },
                exactScan = { exact.copy(skipped = 0, unverified = emptySet()) },
                visualScan = { SimilarityResult(listOf(SimilarityGroup(SimilarityKind.VISUAL, listOf(a,b,frames[2]))),
                    0, false, false, similarStageFailed = true) }, progress = {})
            assertEquals(ComparisonCompletion.COMPLETE, independent.visual.completion)
            assertEquals(ComparisonCompletion.FAILED, independent.similar.completion)
            val nonmatchChanged = runComparisonStages(inventory, { true }, { it != screenshot },
                exactScan = { exact.copy(skipped = 0, unverified = emptySet()) },
                visualScan = { SimilarityResult(emptyList(), 0, false, false) }, progress = {})
            assertEquals(ComparisonCompletion.PARTIAL, nonmatchChanged.exact.completion)
            assertEquals(ComparisonCompletion.PARTIAL, nonmatchChanged.visual.completion)
            assertEquals(ComparisonCompletion.PARTIAL, nonmatchChanged.burst.completion)
            val partialAtom = runComparisonStages(inventory, { true }, { it != b },
                exactScan = { exact.copy(skipped = 0, unverified = emptySet()) },
                visualScan = { SimilarityResult(listOf(SimilarityGroup(SimilarityKind.VISUAL, listOf(a,frames[2]))),
                    0, false, false) }, progress = {})
            assertTrue(partialAtom.visual.groups.isEmpty())
            assertEquals(ComparisonCompletion.PARTIAL, partialAtom.visual.completion)
            assertTrue(runCatching { comparisonPhotoAtoms(inventory, exact.copy(groups = listOf(
                canonical.copy(exactSets = listOf(setOf(a.uri.toString(), b.uri.toString())))))) }.isFailure)
            var continued = false
            val cancelled = runCatching {
                runComparisonStages(inventory, { true }, { true },
                    exactScan = { throw kotlinx.coroutines.CancellationException("test") },
                    visualScan = { continued = true; error("must not continue") }, progress = {})
            }
            assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertFalse(continued)
            selectiveComparisonChecks(inventory, exact)
        }
    }

    private suspend fun selectiveComparisonChecks(inventory: ComparisonSnapshot, exact: DuplicateFolderScan) {
        for (request in ComparisonRequest.entries) {
            var exactCalls = 0
            var visualCalls = 0
            val progress = mutableListOf<ComparisonProgress>()
            val verified = mutableSetOf<GalleryPhoto>()
            val result = runComparisonStages(inventory, { true }, { verified += it; true },
                exactScan = { exactCalls++; exact.copy(skipped = 0, unverified = emptySet()) },
                visualScan = { visualCalls++; SimilarityResult(emptyList(), 0, false, false) },
                request = request, progress = { progress += it })
            assertEquals(if (request.exact) 1 else 0, exactCalls)
            assertEquals(if (request.visual) 1 else 0, visualCalls)
            assertEquals(request.burst, progress.any { it.stage == ComparisonStage.BURST })
            listOf(request.exact to result.exact, request.visual to result.visual,
                request.similar to result.similar, request.burst to result.burst).forEach { (requested, evidence) ->
                assertEquals(if (requested) ComparisonCompletion.COMPLETE else ComparisonCompletion.NOT_RUN,
                    evidence.completion)
                if (!requested) assertTrue(evidence.groups.isEmpty())
            }
            assertEquals((if (request == ComparisonRequest.BURST) inventory.photos else inventory.media).toSet(), verified)
        }
        assertFalse(ComparisonRequest.BURST.applicable(3, 1))
        assertTrue(ComparisonRequest.EXACT.applicable(3, 1))
        assertTrue(ComparisonRequest.ALL.applicable(3, 1))
    }

    @Test fun folderChoicesIncludeOnlyExactMatchesAndAllFourKeepPolicies() {
        val a = photo(1, "a.jpg", "Pictures/A/")
        val b = photo(2, "renamed.jpg", "Pictures/B/")
        val c = photo(3, "third.jpg", "Pictures/C/")
        val a2 = photo(4, "a2.jpg", "Pictures/A/")
        val b2 = photo(5, "a2-copy.jpg", "Pictures/B/")
        val similarOnly = photo(6, "similar.jpg", "Pictures/B/")
        val unrelated = photo(7, "unrelated.jpg", "Pictures/A/")
        val groups = listOf(
            SimilarityGroup(SimilarityKind.VISUAL, listOf(a,b,c,similarOnly),
                exactSets = listOf(setOf(a.uri.toString(), b.uri.toString(), c.uri.toString()))),
            SimilarityGroup(SimilarityKind.EXACT, listOf(a2,b2), exactSets = listOf(setOf(a2.uri.toString(), b2.uri.toString()))),
            SimilarityGroup(SimilarityKind.SIMILAR, listOf(unrelated,similarOnly))
        )
        val pair = duplicateFolderPairs(groups).first()
        assertEquals("Pictures/A/", pair.first.path)
        assertEquals("Pictures/B/", pair.second.path)
        assertEquals(2, pair.exactSets.size)
        assertEquals(setOf(a,b,a2,b2), pair.photos.toSet())
        assertEquals(setOf(a,b,c,a2,b2), pair.canonicalSets.flatten().toSet())
        assertFalse(pair.preservesOtherCopies(pair.decisions(false, false)) { false })
        assertTrue(pair.preservesOtherCopies(pair.decisions(false, false)) { it == c })
        assertTrue(pair.preservesOtherCopies(pair.decisions(true, false)) { false })
        val overlapping = duplicateFolderPairs(groups).single { it.first.path == b.path && it.second.path == c.path }
        assertFalse(overlapping.preservesOtherCopies(overlapping.decisions(false, false)) { false })
        assertTrue(overlapping.preservesOtherCopies(overlapping.decisions(false, true)) { false })
        val completePair = DuplicateFolderPair(pair.first, pair.second, listOf(listOf(a2,b2)))
        assertTrue(completePair.preservesOtherCopies(completePair.decisions(false,false)) { false })
        assertEquals(listOf(a, a2), pair.previewPhotos)
        assertEquals(pair.exactSets.size, pair.previewPhotos.size)
        assertFalse(pair.previewPhotos.any { it == c || it == similarOnly || it == unrelated })
        val exact = exactDuplicateSets(groups)
        assertEquals(2, exact.size)
        assertEquals(setOf(a, b, c, a2, b2), exact.flatMap { it.copies }.toSet())
        val sameFolderOnly = ExactDuplicateSet(listOf(unrelated, photo(8, "unrelated-copy.jpg", unrelated.path)))
        val isolatedFolder = ExactDuplicateSet(listOf(photo(9, "isolated.jpg", "Pictures/Other/"),
            photo(10, "isolated-copy.jpg", "Pictures/Other/")))
        val mixed = exact + sameFolderOnly + isolatedFolder
        assertEquals(mapOf(DuplicateAlbum(a.volume, a.path) to 2,
            DuplicateAlbum(b.volume, b.path) to 2, DuplicateAlbum(c.volume, c.path) to 1),
            duplicatePriorityAlbumCounts(mixed))
        assertTrue(duplicatePriorityAlbumCounts(listOf(sameFolderOnly, isolatedFolder)).isEmpty())
        assertEquals(duplicatePriorityPlan(exact, listOf(DuplicateAlbum(b.volume, b.path)))?.decisions,
            duplicatePriorityPlan(mixed, listOf(DuplicateAlbum(b.volume, b.path)))?.decisions)
        val priority = requireNotNull(duplicatePriorityPlan(exact,
            listOf(DuplicateAlbum(b.volume, b.path), DuplicateAlbum(a.volume, a.path))))
        assertEquals(setOf(b, b2), priority.decisions.filterValues { it == "keep" }.keys)
        assertEquals(setOf(a, a2, c), priority.decisions.filterValues { it == "trash" }.keys)
        assertEquals(3, priority.trashCount)
        assertEquals(300L, priority.reclaimableBytes)
        assertNull(duplicatePriorityPlan(exact, listOf(DuplicateAlbum(a.volume, "Pictures/Other/"))))
        assertTrue(runCatching { DuplicateKeepPlan(exact, setOf(a.uri.toString())) }.isFailure)
        assertTrue(runCatching { duplicatePriorityPlan(exact + exact.first(), listOf(DuplicateAlbum(b.volume, b.path))) }.isFailure)
        val now = 1767225600000L
        val old = 1593561600000L
        val kept = a.copy(captureMs = now, databaseVersion = "fixture", addedGeneration = 1L, generation = 1L)
        val discarded = b.copy(captureMs = old, databaseVersion = "fixture", addedGeneration = 2L, generation = 1L)
        val third = c.copy(captureMs = now, databaseVersion = "fixture", addedGeneration = 3L, generation = 1L)
        val verified = listOf(VerifiedOriginalSet(listOf(kept, discarded, third), "a".repeat(64)))
        val zone = java.time.ZoneId.of("UTC")
        val evidence = duplicateDateEvidence(verified, mapOf(kept to "keep", discarded to "trash"),
            setOf(third), zone, now)
        assertEquals(setOf(kept.uri.toString(), third.uri.toString()), evidence.map { it.photoUri }.toSet())
        assertTrue(evidence.all { it.valid() && it.captureValues() == listOf(old) && it.differsFrom(now, zone) })
        assertTrue(evidence.none { it.differsFrom(old, zone) })
        assertTrue(duplicateDateEvidence(verified, mapOf(kept to "keep", discarded to "keep"),
            emptySet(), zone, now).isEmpty())
        assertTrue(duplicateDateEvidence(verified, mapOf(kept to "trash", discarded to "trash"),
            emptySet(), zone, now).isEmpty())
        val sameDay = discarded.copy(captureMs = now + 60_000)
        assertTrue(duplicateDateEvidence(listOf(VerifiedOriginalSet(listOf(kept, sameDay), "a".repeat(64))),
            mapOf(kept to "keep", sameDay to "trash"), emptySet(), zone, now).isEmpty())
        val importOnly = discarded.copy(captureMs = null, modifiedMs = old)
        assertTrue(duplicateDateEvidence(listOf(VerifiedOriginalSet(listOf(kept, importOnly), "a".repeat(64))),
            mapOf(kept to "keep", importOnly to "trash"), emptySet(), zone, now).isEmpty())
        val firstHint = evidence.first()
        val secondHint = firstHint.copy(captureCandidates = (old - 86_400_000).toString())
        assertEquals(listOf(old, old - 86_400_000), mergeDuplicateDateEvidence(firstHint, secondHint).captureValues())
        assertEquals(secondHint.copy(originalSha256 = "b".repeat(64)),
            mergeDuplicateDateEvidence(firstHint, secondHint.copy(originalSha256 = "b".repeat(64))))
        val sameFolder = ExactDuplicateSet(listOf(a, a2))
        assertNull(duplicatePriorityPlan(listOf(sameFolder), listOf(DuplicateAlbum(a.volume, a.path))))
        val oneKept = DuplicateKeepPlan(listOf(sameFolder), setOf(a.uri.toString()))
        assertEquals(mapOf(a to "keep", a2 to "trash"), oneKept.decisions)
        val stale = SimilarityGroup(SimilarityKind.EXACT, listOf(a, b),
            exactSets = listOf(setOf(a.uri.toString(), b.uri.toString(), c.uri.toString())))
        assertTrue(exactDuplicateSets(listOf(stale)).isEmpty())
        assertTrue(duplicateFolderPairs(listOf(stale)).isEmpty())
        // A late disappearance must not turn a verified three-copy atom
        // or a mixed visual group into an apparently verified smaller set.
        val current = setOf(a.uri, b.uri, a2.uri, b2.uri, similarOnly.uri, unrelated.uri)
        assertEquals(groups.drop(1), fullyCurrentSimilarityGroups(groups, current))
        assertEquals(groups, fullyCurrentSimilarityGroups(groups, current + c.uri))
        assertTrue(fullyCurrentSimilarityGroups(groups, setOf(a.uri)).isEmpty())
        assertEquals(setOf(a, c), duplicateFolderPairs(groups, DuplicateAlbum(c.volume, c.path))
            .single { it.first.path == a.path }.photos.toSet())
        for (first in listOf(false,true)) for (second in listOf(false,true)) {
            val decisions = pair.decisions(first,second)
            assertEquals(setOf(a,b,a2,b2), decisions.keys)
            assertEquals(if (first) "keep" else "trash", decisions[a])
            assertEquals(if (first) "keep" else "trash", decisions[a2])
            assertEquals(if (second) "keep" else "trash", decisions[b])
            assertEquals(if (second) "keep" else "trash", decisions[b2])
        }
    }

    @Test fun duplicateAlbumsAreSeparatedByMediaStoreVolume() {
        val a = photo(1, "one.jpg")
        val b = photo(1, "one.jpg", volume = "card")
        val sameAlbum = photo(2, "two.jpg")
        val pair = duplicateFolderPairs(listOf(SimilarityGroup(SimilarityKind.EXACT, listOf(a,b,sameAlbum),
            exactSets = listOf(setOf(a.uri.toString(), b.uri.toString(), sameAlbum.uri.toString()))))).single()
        assertEquals(setOf("card", "external_primary"), setOf(pair.first.volume, pair.second.volume))
        assertEquals(3, pair.photos.size)
        assertEquals(listOf(b), pair.previewPhotos)
        val set = ExactDuplicateSet(listOf(a, b, sameAlbum))
        assertEquals(mapOf(DuplicateAlbum(a.volume, a.path) to 2, DuplicateAlbum(b.volume, b.path) to 1),
            duplicatePriorityAlbumCounts(listOf(set)))
        val keepPrimary = requireNotNull(duplicatePriorityPlan(listOf(set), listOf(DuplicateAlbum(a.volume, a.path))))
        assertEquals(setOf(a, sameAlbum), keepPrimary.decisions.filterValues { it == "keep" }.keys)
        assertEquals(setOf(b), keepPrimary.decisions.filterValues { it == "trash" }.keys)
    }
}
