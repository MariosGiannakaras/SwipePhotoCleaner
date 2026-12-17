package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SimilarityKind
import org.junit.Assert.*

/** Pair metrics use fixture labels independent of both scanners. Exact atoms
 * remain separately visible even when embedded in visual/similar groups. */
internal suspend fun verifyCombinedBenchmark(
    context: Context, label: String, media: List<GalleryPhoto>,
    truth: Map<SimilarityKind, List<Set<Uri>>>, exerciseCache: Boolean = false
) {
    fun pairs(sets: List<Set<Uri>>): Set<Set<Uri>> = sets.flatMap { set ->
        val members = set.toList()
        members.flatMapIndexed { index, uri -> members.drop(index + 1).map { setOf(uri, it) } }
    }.toSet()
    fun metrics(owner: String, kind: SimilarityKind, groups: List<Set<Uri>>) {
        val expected = pairs(truth[kind].orEmpty())
        val actual = pairs(groups)
        val tp = actual.intersect(expected).size
        val fp = (actual - expected).size
        val fn = (expected - actual).size
        val precision = if (actual.isEmpty()) 1.0 else tp.toDouble() / actual.size
        val recall = if (expected.isEmpty()) 1.0 else tp.toDouble() / expected.size
        Log.i("SPC_COMPARE_BENCHMARK", "$label $owner ${kind.name} tp=$tp fp=$fp fn=$fn precision=$precision recall=$recall")
        assertEquals("$label $owner ${kind.name} false positives", 0, fp)
        assertEquals("$label $owner ${kind.name} false negatives", 0, fn)
    }
    fun groups(items: List<SimilarityGroup>, kind: SimilarityKind) =
        items.filter { it.kind == kind }.map { group -> group.photos.mapTo(linkedSetOf()) { it.uri } }
    fun exactGroups(scan: DuplicateFolderScan) = exactDuplicateSets(scan.groups)
        .map { set -> set.copies.mapTo(linkedSetOf()) { it.uri } }
    val photoInput = media.filter { it.kind == MediaKind.PHOTO }
    val exactTruth = SimilarityKind.EXACT in truth
    val visualTruth = SimilarityKind.VISUAL in truth
    val similarTruth = SimilarityKind.SIMILAR in truth
    val burstTruth = SimilarityKind.BURST in truth
    val resolver = context.contentResolver
    val before = media.associateWith { requireNotNull(hashOriginalMedia(resolver, it)) }
    val scope = ComparisonSnapshot(media, mediaReadAccess(context, MediaKind.PHOTO),
        mediaReadAccess(context, MediaKind.VIDEO),
        context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED)
    val baselineStart = SystemClock.elapsedRealtime()
    val exact = scanDuplicateFolders(context, media, ScanCacheMode.FRESH) {}
    val visual = if (photoInput.size >= 2) SimilarityScanner(context).scan(photoInput, ScanCacheMode.FRESH) {} else null
    val baselineBurst = burstGroups(photoInput)
    val baselineMs = SystemClock.elapsedRealtime() - baselineStart
    if (exactTruth) metrics("baseline", SimilarityKind.EXACT, exactGroups(exact))
    if (visualTruth) metrics("baseline", SimilarityKind.VISUAL, groups(visual?.groups.orEmpty(), SimilarityKind.VISUAL))
    if (similarTruth) metrics("baseline", SimilarityKind.SIMILAR, groups(visual?.groups.orEmpty(), SimilarityKind.SIMILAR))
    if (burstTruth) metrics("baseline", SimilarityKind.BURST, groups(baselineBurst, SimilarityKind.BURST))
    Log.i("SPC_COMPARE_BENCHMARK", "$label baseline elapsedMs=$baselineMs exact=${exact.work} image=${visual?.work}")
    var previous: ComparisonAnalysisResult? = null
    for (mode in if (exerciseCache) listOf(ScanCacheMode.FRESH, ScanCacheMode.REUSE, ScanCacheMode.CLEAR)
        else listOf(ScanCacheMode.FRESH)) {
        val started = SystemClock.elapsedRealtime()
        val progress = mutableListOf<ComparisonProgress>()
        val actual = analyzeComparison(context, scope, mode) { progress += it }
        assertSame(scope, actual.snapshot)
        assertTrue(progress.any { it.stage == ComparisonStage.EXACT })
        assertTrue(progress.any { it.stage == ComparisonStage.BURST })
        assertEquals(ComparisonStage.VERIFYING, progress.last().stage)
        assertEquals(media.size, progress.last().done)
        assertEquals(media.size, progress.last().total)
        if (exactTruth) {
            assertEquals(ComparisonCompletion.COMPLETE, actual.exact.completion)
            metrics(mode.name, SimilarityKind.EXACT, exactGroups(requireNotNull(actual.exactScan)))
        }
        if (visualTruth) {
            assertEquals(ComparisonCompletion.COMPLETE, actual.visual.completion)
            metrics(mode.name, SimilarityKind.VISUAL, groups(actual.visual.groups, SimilarityKind.VISUAL))
        }
        if (similarTruth) {
            assertEquals(ComparisonCompletion.COMPLETE, actual.similar.completion)
            metrics(mode.name, SimilarityKind.SIMILAR, groups(actual.similar.groups, SimilarityKind.SIMILAR))
        }
        if (burstTruth) {
            assertEquals(ComparisonCompletion.COMPLETE, actual.burst.completion)
            metrics(mode.name, SimilarityKind.BURST, groups(actual.burst.groups, SimilarityKind.BURST))
        }
        val work = actual.visualScan?.work
        assertEquals("Combined photo stage must not repeat original-byte hashing", 0, work?.originalReads ?: 0)
        if (mode == ScanCacheMode.FRESH && (visual?.work?.originalReads ?: 0) > 0) {
            assertTrue("Shared attempt must eliminate the legacy repeated byte-hash calls",
                requireNotNull(actual.exactScan).work.digestOpens + (work?.originalReads ?: 0) <
                    exact.work.digestOpens + requireNotNull(visual).work.originalReads)
        }
        previous?.let { prior ->
            assertEquals(listOf(prior.exact.groups, prior.visual.groups, prior.similar.groups, prior.burst.groups)
                .map { it.map { group -> group.id }.toSet() },
                listOf(actual.exact.groups, actual.visual.groups, actual.similar.groups, actual.burst.groups)
                    .map { it.map { group -> group.id }.toSet() })
        }
        previous = actual
        Log.i("SPC_COMPARE_BENCHMARK", "$label ${mode.name} elapsedMs=${SystemClock.elapsedRealtime() - started} exact=${actual.exactScan?.work} image=$work")
    }
    for (photo in media) assertEquals(before.getValue(photo), hashOriginalMedia(resolver, photo))
}
