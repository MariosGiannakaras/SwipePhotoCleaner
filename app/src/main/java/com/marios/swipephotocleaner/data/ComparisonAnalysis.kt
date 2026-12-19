package com.marios.swipephotocleaner.data

import android.content.Context
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.SimilarityKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Exact captured membership, not a permission grant or an implicit whole-gallery scan.
 * The caller resolves the chosen date/album scope once before making this snapshot.
 * Reject conflicting rows before converting to sets; never widen a scope to find matches. */
internal class ComparisonSnapshot(
    media: Collection<GalleryPhoto>,
    val photoAccess: MediaAccess,
    val videoAccess: MediaAccess,
    val originalAccess: Boolean
) {
    val media: List<GalleryPhoto> = media.toList()
    init {
        require(this.media.map { it.uri }.toSet().size == this.media.size)
        require(this.media.map { it.volume to it.id }.toSet().size == this.media.size)
        require(this.media.all {
            mediaKindForUri(it.uri) == it.kind && it.uri.pathSegments.first() == it.volume &&
                it.uri.lastPathSegment?.toLongOrNull() == it.id &&
                (if (it.kind == MediaKind.PHOTO) photoAccess else videoAccess) != MediaAccess.DENIED
        })
    }
    val photos = this.media.filter { it.kind == MediaKind.PHOTO }
    val videos = this.media.filter { it.kind == MediaKind.VIDEO }
    val exactCandidates = exactHashCandidates(this.media).size
    val unknownExactSizes = this.media.count { !it.sizeKnown || it.size <= 0L }
    val estimatedScreenshots = photos.count { isScreenshot(it.kind, it.path, it.name) }
}

/** Size is only a candidate prefilter, never a proof of equality. Unknown sizes
 * are accounted for separately; equal-size photos and videos share one inventory. */
internal fun exactHashCandidates(media: List<GalleryPhoto>): List<GalleryPhoto> =
    media.filter { it.sizeKnown && it.size > 0L }.groupBy { it.size }
        .values.filter { it.size > 1 }.flatten()

internal enum class ComparisonStage { EXACT, VISUAL, SIMILAR, BURST, VERIFYING }
/** Shared canonical grouping rules. Similar depends on Visual, which depends
 * on fresh exact atoms. Burst needs no image decoding or original hashing. */
internal enum class ComparisonRequest(val label: String, val exact: Boolean,
    val visual: Boolean, val similar: Boolean, val burst: Boolean) {
    EXACT("Exact duplicates", true, false, false, false),
    VISUAL("Visual duplicates", true, true, false, false),
    SIMILAR("Similar shots", true, true, true, false),
    BURST("Burst shots", false, false, false, true),
    ALL("Run all", true, true, true, true);

    fun applicable(mediaCount: Int, photoCount: Int): Boolean =
        if (this == EXACT || this == ALL) mediaCount >= 2 else photoCount >= 2
}

internal enum class ComparisonCompletion { COMPLETE, PARTIAL, FAILED, NOT_APPLICABLE, NOT_RUN }
internal data class ComparisonProgress(val stage: ComparisonStage, val detail: String, val done: Int, val total: Int)
internal data class ComparisonStageEvidence(
    val completion: ComparisonCompletion,
    val groups: List<SimilarityGroup> = emptyList(),
    val skipped: Int = 0
)
internal data class ComparisonAnalysisResult(
    val snapshot: ComparisonSnapshot,
    val exact: ComparisonStageEvidence,
    val visual: ComparisonStageEvidence,
    val similar: ComparisonStageEvidence,
    val burst: ComparisonStageEvidence,
    val exactScan: DuplicateFolderScan?,
    val visualScan: SimilarityResult?
)

/** Verified canonical atoms from this exact attempt, never a cached pHash
 * or a guessed equal-size match. Project only photo members for image analysis;
 * exact UI retains the original full photo/video set. */
internal fun comparisonPhotoAtoms(snapshot: ComparisonSnapshot, exact: DuplicateFolderScan?): List<List<GalleryPhoto>> {
    val allowed = snapshot.media.toHashSet()
    val groups = exact?.groups.orEmpty()
    val seen = HashSet<GalleryPhoto>()
    for (group in groups) {
        val members = group.photos
        require(group.kind == SimilarityKind.EXACT && members.size >= 2 &&
            members.all { it in allowed && it.sizeKnown && it.size > 0 && seen.add(it) } &&
            members.map { it.size }.distinct().size == 1 &&
            group.exactSets == listOf(members.map { it.uri.toString() }.toSet())) {
            "Malformed or overlapping exact group"
        }
    }
    return exactDuplicateSets(groups).mapNotNull { set ->
        set.copies.filter { it.kind == MediaKind.PHOTO }.takeIf { it.size > 1 }
    }
}

/** One sequential logical attempt, independently truthful stage outcomes.
 * Cancellation and access/identity changes never publish a complete old attempt.
 * Stage functions are injected for deterministic failure/cancellation tests. */
internal suspend fun runComparisonStages(
    snapshot: ComparisonSnapshot,
    accessCurrent: () -> Boolean,
    isCurrent: suspend (GalleryPhoto) -> Boolean,
    exactScan: suspend () -> DuplicateFolderScan,
    visualScan: suspend (List<List<GalleryPhoto>>) -> SimilarityResult,
    request: ComparisonRequest = ComparisonRequest.ALL,
    progress: suspend (ComparisonProgress) -> Unit
): ComparisonAnalysisResult {
    suspend fun fence() {
        currentCoroutineContext().ensureActive()
        check(accessCurrent()) { "Comparison access changed" }
    }
    suspend fun <T> stage(run: suspend () -> T): T? {
        fence()
        val value = try { run() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        catch (_: LinkageError) { null }
        catch (_: OutOfMemoryError) { null }
        fence()
        return value
    }
    val exact = if (request.exact) stage {
        val scanned = exactScan()
        // Validate the canonical membership contract before using any atom.
        comparisonPhotoAtoms(snapshot, scanned)
        require(scanned.unverified.all { it in snapshot.media }) { "Unknown unverified media" }
        scanned
    } else null
    val image = if (!request.visual || snapshot.photos.size < 2) null else stage {
        visualScan(comparisonPhotoAtoms(snapshot, exact))
    }
    val burst = if (request.burst) {
        progress(ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", 0, snapshot.photos.size))
        stage { burstGroups(snapshot.photos) }.also {
            progress(ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", snapshot.photos.size, snapshot.photos.size))
        }
    } else null
    // A changed non-match can also invalidate a claim of complete coverage.
    // Revalidate the exact captured inventory, not merely published groups.
    val members = if (request == ComparisonRequest.BURST) snapshot.photos else snapshot.media
    val current = HashSet<GalleryPhoto>()
    progress(ComparisonProgress(ComparisonStage.VERIFYING, "Verifying current results", 0, members.size))
    for ((index, photo) in members.withIndex()) {
        fence()
        if (isCurrent(photo)) current += photo
        if (index % 16 == 15 || index == members.lastIndex)
            progress(ComparisonProgress(ComparisonStage.VERIFYING, "Verifying current results", index + 1, members.size))
    }
    fence()
    val stale = snapshot.media.filterNot { it in current }.toSet()
    val stalePhotos = stale.filter { it.kind == MediaKind.PHOTO }.toSet()
    val allAllowed = snapshot.media.toHashSet()
    val photoAllowed = snapshot.photos.toHashSet()
    fun evidence(groups: List<SimilarityGroup>?, skipped: Int, applicable: Boolean,
        allowed: Set<GalleryPhoto>, invalid: Set<GalleryPhoto>,
        incomplete: Boolean = false, requested: Boolean = true): ComparisonStageEvidence {
        if (!requested) return ComparisonStageEvidence(ComparisonCompletion.NOT_RUN)
        if (!applicable) return ComparisonStageEvidence(ComparisonCompletion.NOT_APPLICABLE)
        if (groups == null) return ComparisonStageEvidence(ComparisonCompletion.FAILED)
        val valid = groups.filter { group -> group.photos.size > 1 &&
            group.photos.toSet().size == group.photos.size &&
            group.photos.all { it in allowed && it in current && it !in invalid } }
        val withheld = (groups - valid.toSet()).flatMap { it.photos }.filter { it in allowed }.toSet()
        // The scanner's aggregate missing count may already include a stale
        // member; publish a lower bound, never a double-counted total.
        val missing = maxOf(skipped, (invalid + withheld).size).coerceIn(0, allowed.size)
        return ComparisonStageEvidence(
            if (incomplete || missing > 0 || valid.size != groups.size) ComparisonCompletion.PARTIAL
            else ComparisonCompletion.COMPLETE, valid, missing)
    }
    val invalidExact = stale + exact?.unverified.orEmpty()
    val exactEvidence = evidence(exact?.groups, exact?.skipped ?: 0, snapshot.media.size >= 2,
        allAllowed, invalidExact, requested = request.exact)
    // An exact atom can be used as evidence in the photo stages. If any
    // member of that atom has changed, withhold every dependent group.
    // Unverified video-only rows do not make a photo comparison incomplete.
    val staleAtoms = comparisonPhotoAtoms(snapshot, exact).filter { atom -> atom.any { it in stalePhotos } }
        .flatten().toSet()
    val invalidImageMembers = stalePhotos + staleAtoms
    val photoExactIncomplete = exact == null ||
        (exact.skipped > 0 && (exact.unverified.size != exact.skipped ||
            exact.unverified.any { it.kind == MediaKind.PHOTO })) || staleAtoms.isNotEmpty()
    val visualEvidence = evidence(image?.groups?.filter { it.kind == SimilarityKind.VISUAL },
        image?.visualSkipped ?: 0, snapshot.photos.size >= 2, photoAllowed, invalidImageMembers,
        incomplete = photoExactIncomplete, requested = request.visual)
    val similarEvidence = evidence(image?.groups?.filter { it.kind == SimilarityKind.SIMILAR }
        ?.takeUnless { image?.similarStageFailed == true },
        image?.similarSkipped ?: 0, snapshot.photos.size >= 2, photoAllowed, invalidImageMembers,
        incomplete = photoExactIncomplete || image?.aiUnavailable == true, requested = request.similar)
    return ComparisonAnalysisResult(snapshot, exactEvidence, visualEvidence, similarEvidence,
        evidence(burst, 0, snapshot.photos.size >= 2, photoAllowed, stalePhotos, requested = request.burst),
        exact?.copy(groups = exactEvidence.groups, skipped = exactEvidence.skipped),
        image?.copy(groups = visualEvidence.groups + similarEvidence.groups))
}

/** Only orchestration changes: existing exact original-byte and visual/model
 * algorithms keep their independent cache lanes and decision-time rehashes. */
internal suspend fun analyzeComparison(context: Context, snapshot: ComparisonSnapshot,
    mode: ScanCacheMode, request: ComparisonRequest = ComparisonRequest.ALL,
    progress: suspend (ComparisonProgress) -> Unit): ComparisonAnalysisResult =
    withContext(Dispatchers.IO) {
        val catalog = MediaCatalog(context)
        runComparisonStages(snapshot,
            accessCurrent = {
                mediaReadAccess(context, MediaKind.PHOTO) == snapshot.photoAccess &&
                    mediaReadAccess(context, MediaKind.VIDEO) == snapshot.videoAccess &&
                    (context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED) == snapshot.originalAccess
            },
            isCurrent = { photo ->
                try { catalog.matchesCurrent(photo) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            },
            exactScan = {
                scanDuplicateFolders(context, snapshot.media, mode) {
                    val detail = when (it.stage) {
                        DuplicateScanStage.WAITING -> "Waiting for exact analysis"
                        DuplicateScanStage.HASHING -> "Checking exact candidates"
                        DuplicateScanStage.VERIFYING -> "Verifying exact files"
                    }
                    progress(ComparisonProgress(ComparisonStage.EXACT, detail, it.done, it.total))
                }
            },
            visualScan = { atoms ->
                SimilarityScanner(context).scanWithExactAtoms(snapshot.photos, atoms, mode, includeSimilar = request.similar) {
                    val stage = if (it.stage == SimilarityKind.SIMILAR.label || it.stage == "Analyzing photos")
                        ComparisonStage.SIMILAR else ComparisonStage.VISUAL
                    progress(ComparisonProgress(stage, it.stage, it.done, it.total))
                }
            }, request = request, progress = progress)
    }
