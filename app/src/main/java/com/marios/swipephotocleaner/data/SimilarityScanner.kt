package com.marios.swipephotocleaner.data

import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.marios.swipephotocleaner.core.SimilarityGrouping
import com.marios.swipephotocleaner.core.EmbeddingGrouping
import com.marios.swipephotocleaner.core.PhotoQuality
import com.marios.swipephotocleaner.core.PhotoSimilarity
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.VisualFingerprint
import kotlinx.coroutines.*
import java.security.MessageDigest

data class SimilarityGroup(val kind: SimilarityKind, val photos: List<GalleryPhoto>,
    val quality: Map<String, PhotoQuality> = emptyMap(), val exactSets: List<Set<String>> = emptyList()) {
    val exactCopies: Int get() {
        val uris = photos.map { it.uri.toString() }.toSet()
        return exactSets.sumOf { (it.count { uri -> uri in uris } - 1).coerceAtLeast(0) }
    }
    val potentialBytes: Long get() {
        val sizes = photos.map { it.size.coerceAtLeast(0L) }
        return (sizes.sum() - (sizes.maxOrNull() ?: 0L)).coerceAtLeast(0L)
    }
    val unknownSizes: Boolean get() = photos.any { it.size <= 0 }
    val suggested: GalleryPhoto? get() = photos.filter { it.uri.toString() in quality }
        .maxWithOrNull(compareBy<GalleryPhoto> { quality.getValue(it.uri.toString()).score }.thenBy { it.uri.toString() })
    val id: String = digestKey(kind.name + photos.map { it.uri.toString() }.sorted()
        .joinToString("") { "${it.length}:$it" })
}

/** Do not silently narrow a previously classified group after an external
 * edit or permission change. In particular, its original exact atoms and
 * suggested representative must not outlive their verified membership. */
internal fun fullyCurrentSimilarityGroups(groups: List<SimilarityGroup>, current: Set<android.net.Uri>): List<SimilarityGroup> =
    groups.filter { group -> group.photos.size > 1 && group.photos.all { it.uri in current } }

data class SimilarityResult(
    val groups: List<SimilarityGroup>,
    val skipped: Int,
    val aiUnavailable: Boolean,
    val cacheUnavailable: Boolean,
    val visualSkipped: Int = skipped,
    val similarSkipped: Int = skipped,
    val similarStageFailed: Boolean = false,
    val work: SimilarityWork = SimilarityWork(),
    val similarSearchApproximate: Boolean = false
)

data class SimilarityWork(val originalReads: Int = 0, val fingerprintDecodes: Int = 0,
    val rasterReads: Int = 0, val embeddingDecodes: Int = 0, val inferenceCalls: Int = 0)

data class SimilarityProgress(val stage: String, val done: Int, val total: Int)

private fun digestKey(input: String) = MessageDigest.getInstance("SHA-256")
    .digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

private val visualAnalysisLane = AnalysisLane()
private const val MODEL = "mobilenet_v3_small.tflite"
// Screenshot eligibility affects whether a center fingerprint and embedding
// were computed. Do not reuse the previous policy's visual cache as current.
private const val CACHE_VERSION = "phash63-rgb-v1:mobilenet-v3-small-bbbb4c51-q127-v1:screenshot-policy-v2"

/** User-initiated, sequential bounded decoder. Reads only eligible MediaStore
 * URIs; no write/trash permission or mutation path. Cancellation preserves
 * reusable fingerprints but never publishes incomplete groups. */
class SimilarityScanner(private val context: Context) {
    private data class Item(val photo: GalleryPhoto, var cached: CachedFingerprint) {
        val visual: VisualFingerprint? get() = cached.hash?.let {
            VisualFingerprint(it, cached.red, cached.green, cached.blue, cached.aspect, cached.textured)
        }
        val screenshot get() = isScreenshot(photo.kind, photo.path, photo.name)
    }

    suspend fun scan(
        photos: List<GalleryPhoto>,
        mode: ScanCacheMode = ScanCacheMode.REUSE,
        progress: suspend (SimilarityProgress) -> Unit
    ): SimilarityResult = visualAnalysisLane.run(
        onWaiting = { progress(SimilarityProgress("Waiting for visual analysis", 0, 0)) }
    ) { scanExclusive(photos, mode, progress, null) }

    /** Exact atoms come from the already verified same-attempt original scan.
     * An empty list means no verified atoms, not permission to rehash everything. */
    internal suspend fun scanWithExactAtoms(photos: List<GalleryPhoto>,
        atoms: List<List<GalleryPhoto>>, mode: ScanCacheMode, includeSimilar: Boolean = true,
        progress: suspend (SimilarityProgress) -> Unit): SimilarityResult =
        visualAnalysisLane.run(onWaiting = { progress(SimilarityProgress("Waiting for visual analysis", 0, 0)) }) {
            scanExclusive(photos, mode, progress, atoms, includeSimilar)
        }

    private suspend fun scanExclusive(
        photos: List<GalleryPhoto>,
        mode: ScanCacheMode,
        progress: suspend (SimilarityProgress) -> Unit,
        sharedExactAtoms: List<List<GalleryPhoto>>?,
        includeSimilar: Boolean = true
    ): SimilarityResult = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val catalog = MediaCatalog(context)
        suspend fun isCurrent(photo: GalleryPhoto): Boolean = try {
            catalog.matchesCurrent(photo)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        var cacheUnavailable = false
        val cache = try {
            SimilarityCache.get(context).fingerprints().also { if (mode == ScanCacheMode.CLEAR) it.clear() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (mode == ScanCacheMode.CLEAR) throw failure
            cacheUnavailable = true
            null
        }
        suspend fun write(item: Item) {
            if (item.cached.key.isEmpty() || cache == null || cacheUnavailable) return
            try { cache.save(item.cached.copy(touched = System.currentTimeMillis())) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { cacheUnavailable = true }
        }
        val versions = photos.map { it.volume }.distinct().associateWith { volume ->
            try { MediaStore.getVersion(context, volume) }
            catch (_: Exception) { null }
        }
        val sameSizes = if (sharedExactAtoms == null)
            photos.filter { it.sizeKnown && it.size > 0 }.groupingBy { it.size }.eachCount() else emptyMap()
        var originalReads = 0
        var fingerprintDecodes = 0
        var rasterReads = 0
        var embeddingDecodes = 0
        var inferenceCalls = 0
        val items = ArrayList<Item>(photos.size)
        val skipped = mutableSetOf<String>()
        progress(SimilarityProgress("Checking photos", 0, photos.size))
        for ((index, photo) in photos.withIndex()) {
            job.ensureActive()
            val uri = photo.uri.toString()
            if (sharedExactAtoms == null && (!photo.sizeKnown || photo.size <= 0)) skipped += uri
            try {
                if (!isCurrent(photo) || photo.databaseVersion != versions[photo.volume]) error("Photo changed")
                val key = if (photo.generation != null && photo.addedGeneration != null && versions[photo.volume] != null)
                    digestKey(listOf(CACHE_VERSION, versions[photo.volume], uri, photo.generation, photo.addedGeneration,
                        photo.modifiedMs, photo.size).joinToString("|")) else ""
                val previous = if (mode == ScanCacheMode.REUSE && key.isNotEmpty() && cache != null && !cacheUnavailable) try {
                    cache.get(key)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { cacheUnavailable = true; null } else null
                val item = Item(photo, previous ?: CachedFingerprint(key))
                // Full-byte SHA-256 only where another known-size file could match.
                // Original-byte evidence is fresh for each scan. A prior
                // cached digest cannot establish current unredacted access.
                val original = if (sharedExactAtoms == null && photo.sizeKnown && (sameSizes[photo.size] ?: 0) > 1) {
                    originalReads++
                    hashOriginalMedia(context.contentResolver, photo).also { if (it == null) skipped += uri }
                } else null
                item.cached = item.cached.copy(sha256 = original)
                if (item.cached.hash == null || item.cached.sourcePixels <= 0L || !item.cached.centerChecked) {
                    try {
                        var sourcePixels = 0L
                        fingerprintDecodes++
                        val (fingerprint, quality, centerHash) = decode(photo) { w, h -> sourcePixels = w.toLong() * h }.let { bitmap ->
                            try {
                                val actual = IntArray(bitmap.width * bitmap.height)
                                bitmap.getPixels(actual, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                                val measured = PhotoQuality.measure(actual, bitmap.width, bitmap.height, sourcePixels)
                                val scaled = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
                                try {
                                    val pixels = IntArray(1024)
                                    scaled.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                                    val full = PhotoSimilarity.fingerprint(pixels, bitmap.width, bitmap.height)
                                    val x = bitmap.width * 9 / 100; val y = bitmap.height * 9 / 100
                                    val centerHash = if (full.textured && !item.screenshot && x > 0 && y > 0) {
                                        val center = Bitmap.createBitmap(bitmap, x, y, bitmap.width - 2*x, bitmap.height - 2*y)
                                        try {
                                            val crop = Bitmap.createScaledBitmap(center, 32, 32, true)
                                            try {
                                                crop.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                                                PhotoSimilarity.fingerprint(pixels, bitmap.width, bitmap.height)
                                                    .takeIf { it.textured }?.hash
                                            } finally { if (crop !== center) crop.recycle() }
                                        } finally { if (center !== bitmap) center.recycle() }
                                    } else null
                                    Triple(full, measured, centerHash)
                                } finally { if (scaled !== bitmap) scaled.recycle() }
                            } finally { bitmap.recycle() }
                        }
                        item.cached = item.cached.copy(hash = fingerprint.hash, red = fingerprint.red,
                            green = fingerprint.green, blue = fingerprint.blue, aspect = fingerprint.aspect,
                            textured = fingerprint.textured, sourcePixels = quality.sourcePixels,
                            sharpness = quality.sharpness, exposure = quality.exposure, centerHash = centerHash, centerChecked = true)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { skipped += uri }
                }
                if (!isCurrent(photo)) error("Photo changed while reading")
                write(item)
                items += item
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { skipped += uri }
            if (index % 16 == 15 || index == photos.lastIndex)
                progress(SimilarityProgress("Checking photos", index + 1, photos.size))
        }

        val groups = mutableListOf<SimilarityGroup>()
        class Atom(val members: List<Item>) {
            val representative = members.firstOrNull { it.visual != null } ?: members.first()
            val screenshot = members.any { it.screenshot }
        }
        val withheldExactMembers = HashSet<GalleryPhoto>()
        val exactAtoms = if (sharedExactAtoms == null) {
            items.filter { it.photo.sizeKnown && it.cached.sha256 != null }.groupBy { it.photo.size to it.cached.sha256 }
                .values.filter { it.size > 1 }.map { Atom(it.sortedBy { member -> member.photo.uri.toString() }) }
        } else {
            val byPhoto = items.associateBy { it.photo }
            val eligible = photos.toHashSet()
            val seen = HashSet<GalleryPhoto>()
            sharedExactAtoms.mapNotNull { atom ->
                require(atom.size > 1 && atom.all { it in eligible && seen.add(it) })
                val members = atom.mapNotNull(byPhoto::get)
                if (members.size != atom.size) {
                    skipped += atom.map { it.uri.toString() }
                    withheldExactMembers += atom
                    null
                } else Atom(members.sortedBy { it.photo.uri.toString() })
            }
        }
        val exactUris = exactAtoms.flatMap { it.members }.map { it.photo.uri }.toHashSet()
        // A missing member of a verified exact atom must not make its
        // surviving copies look like independent visual/semantic witnesses.
        var remaining = (exactAtoms + items.filter { it.photo.uri !in exactUris &&
            it.photo !in withheldExactMembers }.map { Atom(listOf(it)) })
            .sortedBy { it.representative.photo.uri.toString() }

        fun append(kind: SimilarityKind, atoms: List<Atom>) {
            val members = atoms.flatMap { it.members }
            val quality = members.filter { it.cached.sourcePixels > 0 }.associate { item ->
                item.photo.uri.toString() to PhotoQuality(item.cached.sourcePixels, item.cached.sharpness, item.cached.exposure)
            }
            groups += SimilarityGroup(kind, members.map(Item::photo), quality,
                atoms.filter { it.members.size > 1 }.map { atom -> atom.members.map { it.photo.uri.toString() }.toSet() })
        }
        // Exact byte groups are indivisible atoms. If their representative is
        // a visual or semantic match, retain every exact copy in the ONE group.
        // A pHash signature is not an equivalence relation for image content.
        // Verify every non-exact photo atom pair. Screenshot-like content
        // stays exact-only: no OCR or specialized document analysis.
        val rasters = object : LinkedHashMap<String, DifferenceRaster>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DifferenceRaster>?) = size > 12
        }
        suspend fun raster(item: Item): DifferenceRaster? {
            val key = item.photo.uri.toString()
            return rasters[key] ?: try {
                if (!isCurrent(item.photo)) error("Photo changed")
                rasterReads++
                differenceRaster(context,item.photo,224).also { rasters[key] = it }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { skipped += key; null }
        }
        val visualCandidates = remaining.filter { !it.screenshot && it.representative.visual?.textured == true }
        progress(SimilarityProgress(SimilarityKind.VISUAL.label, 0, visualCandidates.size))
        val visualClusters = SimilarityGrouping.cluster(visualCandidates, 6,
            hash = { it.representative.visual!!.hash },
            matches = { a, b ->
                val x = a.representative; val y = b.representative
                if (!PhotoSimilarity.visualMatch(x.visual!!, y.visual!!, false)) false
                else {
                    val ar = raster(x); val br = raster(y)
                    ar != null && br != null && verifyVisualCopy(ar,br) { job.ensureActive() }
                }
            }, check = { job.ensureActive() },
            progress = { done, total -> progress(SimilarityProgress(SimilarityKind.VISUAL.label, done, total)) })
        rasters.clear()
        val visualUsed = mutableSetOf<Atom>()
        visualClusters.forEach { atoms ->
            if (atoms.size > 1) { append(SimilarityKind.VISUAL, atoms); visualUsed += atoms }
        }
        remaining = remaining.filterNot { it in visualUsed }
        val visualMissing = skipped.toMutableSet()
        var embedder: ImageEmbedder? = null
        var aiUnavailable = false
        var similarStageFailed = false
        var similarSearchApproximate = false
        suspend fun vector(item: Item): ByteArray? {
            item.cached.vector?.takeIf { it.size == 1024 }?.let { return it }
            if (aiUnavailable) return null
            if (embedder == null) {
                try {
                    embedder = ImageEmbedder.createFromOptions(context,
                        ImageEmbedder.ImageEmbedderOptions.builder()
                            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                            .setRunningMode(RunningMode.IMAGE)
                            .setL2Normalize(true).build())
                } catch (_: Exception) { aiUnavailable = true; return null }
                catch (_: LinkageError) { aiUnavailable = true; return null }
            }
            return try {
                if (!isCurrent(item.photo)) error("Photo changed")
                embeddingDecodes++
                val bitmap = decode(item.photo)
                val embedding = try {
                    val image = BitmapImageBuilder(bitmap).build()
                    try {
                        inferenceCalls++
                        val values = embedder!!.embed(image).embeddingResult().embeddings().first().floatEmbedding()
                        PhotoSimilarity.quantize(values)?.takeIf { it.size == 1024 }
                    } finally { image.close() }
                } finally { if (!bitmap.isRecycled) bitmap.recycle() }
                job.ensureActive()
                if (!isCurrent(item.photo)) error("Photo changed")
                if (embedding != null) {
                    item.cached = item.cached.copy(vector = embedding)
                    write(item)
                } else skipped += item.photo.uri.toString()
                embedding
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { skipped += item.photo.uri.toString(); null }
            catch (_: LinkageError) { aiUnavailable = true; null }
        }
        if (includeSimilar) try {
            val eligible = remaining.filter { it.representative.visual?.textured == true && !it.screenshot }
            // Do not gate inference by pHash: even distant hashes can describe
            // near-identical camera shots. Sequential bounded decodes and the
            // generation-keyed cache keep memory/IO predictable.
            progress(SimilarityProgress("Analyzing photos", 0, eligible.size))
            val embedded = ArrayList<Atom>(eligible.size)
            for ((position, atom) in eligible.withIndex()) {
                job.ensureActive()
                if (vector(atom.representative) != null) embedded += atom
                else skipped += atom.representative.photo.uri.toString()
                if (position % 16 == 15 || position == eligible.lastIndex)
                    progress(SimilarityProgress("Analyzing photos", position + 1, eligible.size))
            }
            progress(SimilarityProgress(SimilarityKind.SIMILAR.label, 0, embedded.size))
            // Bounded independent pixel confirmation. Never infer a
            // duplicate or relax the generic semantic-only threshold.
            val smallScope = embedded.size <= 64
            similarSearchApproximate = !smallScope
            var burstChecks = 0
            val clusters = EmbeddingGrouping.cluster(embedded,
                vector = { it.representative.cached.vector!! },
                matches = { first, second, cosine ->
                    val a = first.representative; val b = second.representative
                    val av = a.visual!!; val bv = b.visual!!
                    if (PhotoSimilarity.similarEvidence(av, bv,
                        a.photo.captureMs, b.photo.captureMs, a.cached.centerHash, b.cached.centerHash, cosine)) true
                    else if (!smallScope || !PhotoSimilarity.burstCandidate(av,bv,a.photo.captureMs,b.photo.captureMs,cosine)) false
                    else if (burstChecks >= 256) {
                        skipped += first.members.map { it.photo.uri.toString() }
                        skipped += second.members.map { it.photo.uri.toString() }
                        false
                    } else {
                        burstChecks++
                        val ar = raster(a); val br = raster(b)
                        ar != null && br != null &&
                            compareRasters(ar,br,{ job.ensureActive() },true)?.let {
                                it.distributedSceneAgreement && it.changedFraction <= .40
                            } == true
                    }
                }, check = { job.ensureActive() },
                onLimited = { atom -> skipped += atom.members.map { it.photo.uri.toString() } },
                progress = { done, total -> progress(SimilarityProgress(SimilarityKind.SIMILAR.label, done, total)) },
                evidenceKey = { atom -> atom.representative.let {
                    // Pixel confirmation is identity-specific; equal hashes
                    // and embeddings no longer prove equivalent witnesses.
                    if (smallScope) it.photo.uri.toString()
                    else Triple(it.visual, it.photo.captureMs, it.cached.centerHash)
                } })
            val used = mutableSetOf<Atom>()
            clusters.filter { it.size > 1 }.forEach { append(SimilarityKind.SIMILAR, it); used += it }
            remaining = remaining.filterNot { it in used }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (sharedExactAtoms == null) throw e
            similarStageFailed = true
            groups.removeAll { it.kind == SimilarityKind.SIMILAR }
        } catch (e: LinkageError) {
            if (sharedExactAtoms == null) throw e
            similarStageFailed = true
            groups.removeAll { it.kind == SimilarityKind.SIMILAR }
        } catch (e: OutOfMemoryError) {
            if (sharedExactAtoms == null) throw e
            similarStageFailed = true
            groups.removeAll { it.kind == SimilarityKind.SIMILAR }
        } finally {
            rasters.clear()
            try { embedder?.close() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (sharedExactAtoms == null) throw e
                similarStageFailed = true
                groups.removeAll { it.kind == SimilarityKind.SIMILAR }
            }
            catch (e: LinkageError) {
                if (sharedExactAtoms == null) throw e
                similarStageFailed = true
                groups.removeAll { it.kind == SimilarityKind.SIMILAR }
            }
            catch (e: OutOfMemoryError) {
                if (sharedExactAtoms == null) throw e
                similarStageFailed = true
                groups.removeAll { it.kind == SimilarityKind.SIMILAR }
            }
        }
        remaining.filter { it.members.size > 1 }.forEach { append(SimilarityKind.EXACT, listOf(it)) }
        // Never publish fingerprints from a changed database generation or
        // currently inaccessible/changed members. Non-matching items are irrelevant.
        for ((volume, version) in versions) {
            job.ensureActive()
            if (version != null && MediaStore.getVersion(context, volume) != version)
                error("Gallery changed during scanning. Scan again.")
        }
        val matched = groups.flatMap { it.photos }.distinctBy { it.uri }
        progress(SimilarityProgress("Verifying results", 0, matched.size))
        val stillCurrent = mutableSetOf<android.net.Uri>()
        matched.forEachIndexed { index, photo ->
            job.ensureActive()
            if (isCurrent(photo)) stillCurrent += photo.uri
            if (index % 16 == 15 || index == matched.lastIndex)
                progress(SimilarityProgress("Verifying results", index + 1, matched.size))
        }
        val verified = fullyCurrentSimilarityGroups(groups, stillCurrent)
            .sortedWith(compareByDescending<SimilarityGroup> { it.potentialBytes }.thenBy { it.id })
        // A whole invalidated group is withheld, not just its changed member.
        val published = verified.flatMap { it.photos }.mapTo(HashSet()) { it.uri }
        skipped += matched.filter { it.uri !in published }.map { it.uri.toString() }
        visualMissing += groups.filter { it.kind == SimilarityKind.VISUAL && it !in verified }
            .flatMap { it.photos }.map { it.uri.toString() }
        if (cache != null && !cacheUnavailable) try { cache.trim() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { cacheUnavailable = true }
        job.ensureActive()
        SimilarityResult(verified, skipped.size, aiUnavailable, cacheUnavailable,
            visualMissing.size, skipped.size, similarStageFailed,
            SimilarityWork(originalReads, fingerprintDecodes, rasterReads, embeddingDecodes, inferenceCalls),
            similarSearchApproximate)
    }

    private fun decode(photo: GalleryPhoto, dimensions: (Int, Int) -> Unit = { _, _ -> }): Bitmap {
        val bitmap = decodeStillPreview(context.contentResolver, photo.uri, photo.name, 224, dimensions)
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        return try { requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) }
        finally { bitmap.recycle() }
    }
}
