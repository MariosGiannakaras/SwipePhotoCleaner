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
internal enum class ComparisonCompletion { COMPLETE, PARTIAL, FAILED, NOT_APPLICABLE }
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
    return exactDuplicateSets(exact?.groups.orEmpty()).mapNotNull { set ->
        require(set.copies.all { it in allowed }) { "Exact result outside comparison snapshot" }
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
    val exact = stage {
        val scanned = exactScan()
        // Validate the canonical membership contract before using any atom.
        comparisonPhotoAtoms(snapshot, scanned)
        scanned
    }
    val image = if (snapshot.photos.size < 2) null else stage {
        visualScan(comparisonPhotoAtoms(snapshot, exact))
    }
    progress(ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", 0, snapshot.photos.size))
    val burst = stage { burstGroups(snapshot.photos) }
    progress(ComparisonProgress(ComparisonStage.BURST, "Recognizing burst names", snapshot.photos.size, snapshot.photos.size))
    val allGroups = exact?.groups.orEmpty() + image?.groups.orEmpty() + burst.orEmpty()
    val members = allGroups.flatMap { it.photos }.distinct()
    val allowed = snapshot.media.toHashSet()
    val current = HashSet<GalleryPhoto>()
    progress(ComparisonProgress(ComparisonStage.VERIFYING, "Verifying current results", 0, members.size))
    for ((index, photo) in members.withIndex()) {
        fence()
        if (photo in allowed && isCurrent(photo)) current += photo
        if (index % 16 == 15 || index == members.lastIndex)
            progress(ComparisonProgress(ComparisonStage.VERIFYING, "Verifying current results", index + 1, members.size))
    }
    fence()
    fun evidence(groups: List<SimilarityGroup>?, skipped: Int, applicable: Boolean,
        incomplete: Boolean = false): ComparisonStageEvidence {
        if (!applicable) return ComparisonStageEvidence(ComparisonCompletion.NOT_APPLICABLE)
        if (groups == null) return ComparisonStageEvidence(ComparisonCompletion.FAILED)
        val valid = groups.filter { it.photos.size > 1 && it.photos.all { photo -> photo in current } }
        val withheld = (groups - valid.toSet()).flatMap { it.photos }.distinct().size
        return ComparisonStageEvidence(
            if (incomplete || skipped > 0 || withheld > 0) ComparisonCompletion.PARTIAL
            else ComparisonCompletion.COMPLETE, valid, skipped + withheld)
    }
    val exactEvidence = evidence(exact?.groups, exact?.skipped ?: 0, snapshot.media.isNotEmpty())
    val visualEvidence = evidence(image?.groups?.filter { it.kind == SimilarityKind.VISUAL },
        image?.visualSkipped ?: 0, snapshot.photos.size >= 2)
    val similarEvidence = evidence(image?.groups?.filter { it.kind == SimilarityKind.SIMILAR },
        image?.similarSkipped ?: 0, snapshot.photos.size >= 2,
        incomplete = image?.aiUnavailable == true || image?.similarStageFailed == true)
    return ComparisonAnalysisResult(snapshot, exactEvidence, visualEvidence, similarEvidence,
        evidence(burst, 0, snapshot.photos.size >= 2),
        exact?.copy(groups = exactEvidence.groups, skipped = exactEvidence.skipped),
        image?.copy(groups = visualEvidence.groups + similarEvidence.groups))
}

/** Only orchestration changes: existing exact original-byte and visual/model
 * algorithms keep their independent cache lanes and decision-time rehashes. */
internal suspend fun analyzeComparison(context: Context, snapshot: ComparisonSnapshot,
    mode: ScanCacheMode, progress: suspend (ComparisonProgress) -> Unit): ComparisonAnalysisResult =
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
                SimilarityScanner(context).scanWithExactAtoms(snapshot.photos, atoms, mode) {
                    val stage = if (it.stage == SimilarityKind.SIMILAR.label || it.stage == "Analyzing photos")
                        ComparisonStage.SIMILAR else ComparisonStage.VISUAL
                    progress(ComparisonProgress(stage, it.stage, it.done, it.total))
                }
            }, progress = progress)
    }
