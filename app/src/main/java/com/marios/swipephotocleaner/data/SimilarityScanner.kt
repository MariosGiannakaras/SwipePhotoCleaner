package com.marios.swipephotocleaner.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.MediaStore
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.marios.swipephotocleaner.core.HammingIndex
import com.marios.swipephotocleaner.core.PhotoSimilarity
import com.marios.swipephotocleaner.core.SimilarityKind
import com.marios.swipephotocleaner.core.VisualFingerprint
import kotlinx.coroutines.*
import java.security.MessageDigest
import kotlin.math.roundToInt

data class SimilarityGroup(val kind: SimilarityKind, val photos: List<GalleryPhoto>) {
    val id: String = digestKey(kind.name + photos.map { it.uri.toString() }.sorted()
        .joinToString("") { "${it.length}:$it" })
}

data class SimilarityResult(
    val groups: List<SimilarityGroup>,
    val skipped: Int,
    val aiUnavailable: Boolean,
    val cacheUnavailable: Boolean
)

data class SimilarityProgress(val stage: String, val done: Int, val total: Int)

private fun digestKey(input: String) = MessageDigest.getInstance("SHA-256")
    .digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

private const val MODEL = "mobilenet_v3_small.tflite"
private const val CACHE_VERSION = "phash63-rgb-v1:mobilenet-v3-small-bbbb4c51-q127-v1"

/** User-initiated, sequential bounded decoder. Reads only eligible MediaStore
 * URIs; no write/trash permission or mutation path. Cancellation preserves
 * reusable fingerprints but never publishes incomplete groups. */
class SimilarityScanner(private val context: Context) {
    private data class Item(val photo: GalleryPhoto, var cached: CachedFingerprint) {
        val visual: VisualFingerprint? get() = cached.hash?.let {
            VisualFingerprint(it, cached.red, cached.green, cached.blue, cached.aspect, cached.textured)
        }
        val screenshot get() = photo.path.contains("screenshot", true) || photo.name.contains("screenshot", true)
    }

    suspend fun scan(
        photos: List<GalleryPhoto>,
        progress: suspend (SimilarityProgress) -> Unit
    ): SimilarityResult = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        var cacheUnavailable = false
        val cache = try { SimilarityCache.get(context).fingerprints() }
        catch (_: Exception) { cacheUnavailable = true; null }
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
        val sameSizes = photos.filter { it.size > 0 }.groupingBy { it.size }.eachCount()
        val items = ArrayList<Item>(photos.size)
        val skipped = mutableSetOf<String>()
        progress(SimilarityProgress("Checking photos", 0, photos.size))
        for ((index, photo) in photos.withIndex()) {
            job.ensureActive()
            val uri = photo.uri.toString()
            try {
                if (!isCurrent(photo)) error("Photo changed")
                val key = if (photo.generation != null && versions[photo.volume] != null)
                    digestKey(listOf(CACHE_VERSION, versions[photo.volume], uri, photo.generation,
                        photo.modifiedMs, photo.size).joinToString("|")) else ""
                val previous = if (key.isNotEmpty() && cache != null && !cacheUnavailable) try {
                    cache.get(key)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { cacheUnavailable = true; null } else null
                val item = Item(photo, previous ?: CachedFingerprint(key))
                // Full-byte SHA-256 only where another known-size file could match.
                if ((sameSizes[photo.size] ?: 0) > 1 && item.cached.sha256 == null) {
                    try { item.cached = item.cached.copy(sha256 = fullHash(photo)) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { skipped += uri }
                }
                if (item.cached.hash == null) {
                    try {
                        val fingerprint = decode(photo).let { bitmap ->
                            try {
                                val scaled = Bitmap.createScaledBitmap(bitmap, 32, 32, true)
                                try {
                                    val pixels = IntArray(1024)
                                    scaled.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                                    PhotoSimilarity.fingerprint(pixels, bitmap.width, bitmap.height)
                                } finally { if (scaled !== bitmap) scaled.recycle() }
                            } finally { bitmap.recycle() }
                        }
                        item.cached = item.cached.copy(hash = fingerprint.hash, red = fingerprint.red,
                            green = fingerprint.green, blue = fingerprint.blue, aspect = fingerprint.aspect,
                            textured = fingerprint.textured)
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
        items.filter { it.cached.sha256 != null }.groupBy { it.photo.size to it.cached.sha256 }
            .values.filter { it.size > 1 }.forEach {
                groups += SimilarityGroup(SimilarityKind.EXACT, it.map(Item::photo))
            }
        // Each member must match every existing member; avoid transitive chains.
        // Group size is bounded for manageable visual comparison, exact byte
        // groups are not split. The index holds only group anchors.
        suspend fun grouped(
            kind: SimilarityKind, radius: Int, match: suspend (Item, Item) -> Boolean
        ) {
            val index = HammingIndex<Int>()
            val clusters = mutableListOf<MutableList<Item>>()
            val textured = items.filter { it.visual?.textured == true }
            // Repeated copies with the same visual signature are handled by the
            // exact/visual categories; don't run quadratic AI comparisons of
            // tens of thousands of copies of the same representation.
            val eligible = if (kind == SimilarityKind.SIMILAR)
                textured.filterNot { it.screenshot }.distinctBy { it.visual }
            else textured
            for ((position, item) in eligible.withIndex()) {
                job.ensureActive()
                val hash = item.visual!!.hash
                val candidates = index.within(hash, radius) { job.ensureActive() }
                var chosen: MutableList<Item>? = null
                for (candidate in candidates) {
                    job.ensureActive()
                    val cluster = clusters[candidate]
                    if (cluster.size >= 64) continue
                    var matches = true
                    for (other in cluster) {
                        job.ensureActive()
                        if (!match(item, other)) { matches = false; break }
                    }
                    if (matches) { chosen = cluster; break }
                }
                if (chosen == null) {
                    index.add(hash, clusters.size)
                    clusters.add(mutableListOf(item))
                } else chosen.add(item)
                if (position % 16 == 15 || position == eligible.lastIndex)
                    progress(SimilarityProgress(kind.label, position + 1, eligible.size))
            }
            clusters.filter { it.size > 1 }.forEach {
                groups += SimilarityGroup(kind, it.map(Item::photo))
            }
        }
        grouped(SimilarityKind.VISUAL, 6) { a, b ->
            PhotoSimilarity.visualMatch(a.visual!!, b.visual!!, a.screenshot || b.screenshot)
        }
        var embedder: ImageEmbedder? = null
        var aiUnavailable = false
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
                val bitmap = decode(item.photo)
                val embedding = try {
                    val image = BitmapImageBuilder(bitmap).build()
                    try {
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
        try {
            grouped(SimilarityKind.SIMILAR, 18) { a, b ->
                if (a.screenshot || b.screenshot ||
                    !PhotoSimilarity.similarCandidate(a.visual!!, b.visual!!,
                        a.photo.captureMs, b.photo.captureMs) ||
                    PhotoSimilarity.visualMatch(a.visual!!, b.visual!!, false)) false
                else {
                    val av = vector(a)
                    val bv = vector(b)
                    av != null && bv != null && PhotoSimilarity.cosine(av, bv) >= 0.93
                }
            }
        } finally { embedder?.close() }
        // Never publish fingerprints from a changed database generation or
        // currently inaccessible/changed members. Non-matching items are irrelevant.
        for ((volume, version) in versions) {
            job.ensureActive()
            if (version != null && MediaStore.getVersion(context, volume) != version)
                error("Gallery changed during scanning. Scan again.")
        }
        val matched = groups.flatMap { it.photos }.distinctBy { it.uri }
        val stillCurrent = matched.filter { job.ensureActive(); isCurrent(it) }.map { it.uri }.toSet()
        skipped += matched.filter { it.uri !in stillCurrent }.map { it.uri.toString() }
        val verified = groups.mapNotNull { group ->
            val available = group.photos.filter { it.uri in stillCurrent }
            if (available.size > 1) SimilarityGroup(group.kind, available) else null
        }
        if (cache != null && !cacheUnavailable) try { cache.trim() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { cacheUnavailable = true }
        job.ensureActive()
        SimilarityResult(verified, skipped.size, aiUnavailable, cacheUnavailable)
    }

    /** Metadata revalidation handles deletion, revocation and ordinary edits.
     * Without generation we never reuse cache entries across scans. */
    private fun isCurrent(photo: GalleryPhoto): Boolean = try {
        context.contentResolver.query(photo.uri, arrayOf(
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.IS_PENDING
        ), null, null, null)?.use {
            it.moveToFirst() && it.getLong(0) == photo.size &&
                (if (it.isNull(1)) null else it.getLong(1) * 1000L) == photo.modifiedMs &&
                (photo.generation == null || (!it.isNull(2) && it.getLong(2) == photo.generation)) &&
                it.getInt(3) == 0 && it.getInt(4) == 0
        } == true
    } catch (_: Exception) { false }

    private suspend fun fullHash(photo: GalleryPhoto): String {
        val job = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var length = 0L
        (context.contentResolver.openInputStream(photo.uri) ?: error("File unavailable")).use {
            while (true) {
                job.ensureActive()
                val count = it.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                length += count
            }
        }
        check(length == photo.size)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun decode(photo: GalleryPhoto): Bitmap {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(width > 0 && height > 0)
            val ratio = minOf(1.0, 224.0 / maxOf(width, height))
            decoder.setTargetSize((width * ratio).roundToInt().coerceAtLeast(1),
                (height * ratio).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        return try { requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) }
        finally { bitmap.recycle() }
    }
}
