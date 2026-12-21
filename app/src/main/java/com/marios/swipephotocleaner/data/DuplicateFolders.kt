package com.marios.swipephotocleaner.data

import android.content.ContentResolver
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import kotlinx.coroutines.ensureActive
/** A pair of exact MediaStore albums, not just their possibly equal display names. */
data class DuplicateAlbum(val volume: String, val path: String) : Comparable<DuplicateAlbum> {
    override fun compareTo(other: DuplicateAlbum): Int =
        compareValuesBy(this, other, DuplicateAlbum::volume, DuplicateAlbum::path)
}

/** Canonical full-content set. A representative is presentation only; decisions
 * always address the original copies by exact provider identity. */
data class ExactDuplicateSet(val copies: List<GalleryPhoto>) {
    init {
        require(copies.size >= 2 && copies.map { it.uri }.distinct().size == copies.size)
        require(copies.all { it.sizeKnown && it.size > 0L && it.size == copies.first().size })
    }
    val cover: GalleryPhoto = copies.minByOrNull { it.uri.toString() }!!
    val albums: Map<DuplicateAlbum, List<GalleryPhoto>> =
        copies.groupBy { DuplicateAlbum(it.volume, it.path) }
}

/** Extract only complete verified atoms, never visually similar neighbors.
 * A stale/incomplete atom is omitted rather than silently narrowing its scope.
 * Overlapping atoms fail closed instead of allowing contradictory decisions. */
fun exactDuplicateSets(groups: List<SimilarityGroup>): List<ExactDuplicateSet> {
    val result = mutableListOf<ExactDuplicateSet>()
    val seen = hashSetOf<String>()
    for (group in groups) {
        val byUri = group.photos.associateBy { it.uri.toString() }
        for (atom in group.exactSets) {
            val copies = atom.mapNotNull(byUri::get)
            if (copies.size < 2 || copies.size != atom.size) continue
            val exact = ExactDuplicateSet(copies.sortedBy { it.uri.toString() })
            require(atom.all { seen.add(it) }) { "Overlapping exact sets" }
            result += exact
        }
    }
    return result.sortedBy { it.cover.uri.toString() }
}

/** Global counts are derived from disjoint canonical sets, never from
 * overlapping folder-pair projections. Extra copies is an inventory count,
 * not a proposed trash count or a claim that space has been reclaimed. */
internal data class DuplicateInventory(val groups: Int, val copies: Long) {
    val extraCopies: Long get() = copies - groups
}
internal fun duplicateInventory(sets: List<ExactDuplicateSet>): DuplicateInventory =
    DuplicateInventory(sets.size, sets.sumOf { it.copies.size.toLong() })

/** Explicit, reviewable proposal only; this does not write Room or media.
 * Every touched set must keep at least one copy, and every URI appears once. */
class DuplicateKeepPlan(val sets: List<ExactDuplicateSet>, val keepUris: Set<String>) {
    private val photos = sets.flatMap { it.copies }
    init {
        val uris = photos.map { it.uri.toString() }.toSet()
        require(sets.isNotEmpty() && uris.size == photos.size && keepUris.all { it in uris })
        require(sets.all { set -> set.copies.any { it.uri.toString() in keepUris } })
    }
    val decisions: Map<GalleryPhoto, String> = photos.associateWith {
        if (it.uri.toString() in keepUris) "keep" else "trash"
    }
    val trashCount: Int = decisions.values.count { it == "trash" }
    val reclaimableBytes: Long = decisions.entries.fold(0L) { total, (photo, action) ->
        if (action != "trash") total else if (Long.MAX_VALUE - total < photo.size) Long.MAX_VALUE else total + photo.size
    }
}

/** Counts only copies participating in cross-folder sets. Same-folder-only
 * duplicates are managed explicitly By file and cannot be affected by priority. */
internal fun duplicatePriorityAlbumCounts(sets: List<ExactDuplicateSet>): Map<DuplicateAlbum, Int> =
    buildMap {
        for (set in sets) {
            if (set.albums.size < 2) continue
            for ((album, copies) in set.albums) put(album, (get(album) ?: 0) + copies.size)
        }
    }

/** Resolve folder priority once per content set. Keep all copies in the first
 * ranked folder present in that set, propose trash for its other copies only.
 * Sets with no ranked folder or no other-folder copies remain untouched.
 * Same-folder duplicate selection is explicit by-file, not an implicit tie-break. */
fun duplicatePriorityPlan(sets: List<ExactDuplicateSet>, priority: List<DuplicateAlbum>): DuplicateKeepPlan? {
    require(priority.distinct().size == priority.size)
    val allUris = sets.flatMap { set -> set.copies.map { it.uri } }
    require(allUris.distinct().size == allUris.size) { "Overlapping exact sets" }
    val ranks = priority.withIndex().associate { it.value to it.index }
    val chosen = mutableListOf<ExactDuplicateSet>()
    val keep = linkedSetOf<String>()
    for (set in sets) {
        val winner = set.albums.keys.filter { it in ranks }.minByOrNull { ranks.getValue(it) } ?: continue
        val winners = set.albums.getValue(winner)
        if (winners.size == set.copies.size) continue
        chosen += set
        keep += winners.map { it.uri.toString() }
    }
    return if (chosen.isEmpty()) null else DuplicateKeepPlan(chosen, keep)
}

data class DuplicateFolderPair(
    val first: DuplicateAlbum,
    val second: DuplicateAlbum,
    val exactSets: List<List<GalleryPhoto>>,
    val canonicalSets: List<List<GalleryPhoto>> = exactSets
) {
    val photos: List<GalleryPhoto> = exactSets.flatten().distinctBy { it.uri }
    val firstCount = photos.count { it.volume == first.volume && it.path == first.path }
    val secondCount = photos.size - firstCount

    /** One stable cover per verified content set, not one per physical copy. */
    val previewPhotos: List<GalleryPhoto> = exactSets.mapNotNull { copies ->
        copies.minWithOrNull(compareBy<GalleryPhoto> { it.volume != first.volume || it.path != first.path }
            .thenBy { it.uri.toString() })
    }

    fun decisions(keepFirst: Boolean, keepSecond: Boolean): Map<GalleryPhoto, String> =
        photos.associateWith { photo ->
            if (if (photo.volume == first.volume && photo.path == first.path) keepFirst else keepSecond)
                "keep" else "trash"
        }
}

/** Exact SHA-256 atoms are available even inside visual/semantic groups.
 * Only cross-folder matches are included; unique files and third albums
 * are never affected by a two-folder choice. */
fun duplicateAlbums(groups: List<SimilarityGroup>): List<DuplicateAlbum> =
    groups.flatMap { group -> group.photos.map { DuplicateAlbum(it.volume, it.path) } }.distinct().sorted()

fun duplicateFolderPairs(groups: List<SimilarityGroup>, anchor: DuplicateAlbum? = null): List<DuplicateFolderPair> {
    val byPair = linkedMapOf<Pair<DuplicateAlbum, DuplicateAlbum>, MutableList<List<GalleryPhoto>>>()
    val canonical = linkedMapOf<Pair<DuplicateAlbum, DuplicateAlbum>, MutableList<List<GalleryPhoto>>>()
    for (set in exactDuplicateSets(groups)) {
        val albums = set.albums
        val keys = albums.keys.sorted()
        fun append(first: DuplicateAlbum, second: DuplicateAlbum) {
            val pair = if (first < second) first to second else second to first
            byPair.getOrPut(pair) { mutableListOf() }.add(albums.getValue(pair.first) + albums.getValue(pair.second))
            canonical.getOrPut(pair) { mutableListOf() }.add(set.copies)
        }
        if (anchor != null) {
            if (anchor in albums) keys.filter { it != anchor }.forEach { append(anchor, it) }
        } else for (i in keys.indices) for (j in i + 1 until keys.size) append(keys[i], keys[j])
    }
    return byPair.map { (pair, sets) -> DuplicateFolderPair(pair.first, pair.second, sets, canonical.getValue(pair)) }
        .sortedWith(compareByDescending<DuplicateFolderPair> { it.photos.size }.thenBy { it.first }.thenBy { it.second })
}

/** Hash known-size candidates across and within albums, without image
 * decoding or the AI model. Unreadable/changed media are not published. */
data class DuplicateFolderScan(val groups: List<SimilarityGroup>, val skipped: Int,
    val reused: Int = 0, val cacheUnavailable: Boolean = false,
    val scopeCount: Int? = null, val candidateCount: Int? = null,
    // Bounded, non-identifying reason counts for hashing and exact-set verification.
    internal val verificationFailures: Map<String, Int> = emptyMap(),
    // Exact row identities for incomplete evidence; older synthetic callers
    // may omit this and the combined pipeline then treats skipped kinds as unknown.
    internal val unverified: Set<GalleryPhoto> = emptySet(),
    val work: ExactScanWork = ExactScanWork())

data class ExactScanWork(val digestOpens: Int = 0, val fullReads: Int = 0,
    val verificationOpens: Int = 0, val verificationFullReads: Int = 0)

enum class DuplicateScanStage { WAITING, HASHING, VERIFYING }
data class DuplicateScanProgress(val stage: DuplicateScanStage, val done: Int, val total: Int)

// Separate from the visual/model lane. Multiple retained Sort and Home
// duplicate requests can wait independently without competing for file IO.
private val duplicateAnalysisLane = AnalysisLane()

suspend fun scanDuplicateFolders(context: android.content.Context, photos: List<GalleryPhoto>,
    mode: ScanCacheMode = ScanCacheMode.REUSE,
    progress: suspend (DuplicateScanProgress) -> Unit): DuplicateFolderScan =
    duplicateAnalysisLane.run(onWaiting = { progress(DuplicateScanProgress(DuplicateScanStage.WAITING, 0, 0)) }) {
        scanDuplicateFoldersSerial(context, photos, mode, progress)
    }

private suspend fun scanDuplicateFoldersSerial(context: android.content.Context, photos: List<GalleryPhoto>,
    mode: ScanCacheMode,
    progress: suspend (DuplicateScanProgress) -> Unit): DuplicateFolderScan =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val catalog = MediaCatalog(context)
        var cacheUnavailable = false
        var reused = 0
        val cache = try {
            SimilarityCache.get(context).originals().also { if (mode == ScanCacheMode.CLEAR) it.clear() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (mode == ScanCacheMode.CLEAR) throw failure
            cacheUnavailable = true
            null
        }
        val distinct = photos.distinctBy { it.uri }
        val candidates = exactHashCandidates(distinct)
        val byHash = linkedMapOf<Pair<Long, String>, MutableList<GalleryPhoto>>()
        val observedDigests = HashMap<android.net.Uri, OriginalDigest>()
        val buffer = ByteArray(64 * 1024)
        val unverified = distinct.filterTo(linkedSetOf()) { !it.sizeKnown || it.size <= 0L }
        var digestOpens = 0
        var fullReads = 0
        var verificationOpens = 0
        var verificationFullReads = 0
        val verificationFailures = linkedMapOf<String, Int>()
        progress(DuplicateScanProgress(DuplicateScanStage.HASHING, 0, candidates.size))
        candidates.forEachIndexed { index, photo ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            var failureStage = "hash-provider-before"
            try {
                check(catalog.matchesCurrent(photo))
                failureStage = "hash-original-unreadable-or-unstable"
                digestOpens++
                val original = requireNotNull(readOriginalDigest(context.contentResolver, photo, buffer) { key ->
                    if (mode != ScanCacheMode.REUSE || cache == null || cacheUnavailable) null
                    else try { cache.get(key)?.sha256 }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { cacheUnavailable = true; null }
                })
                failureStage = "hash-provider-after"
                check(catalog.matchesCurrent(photo))
                failureStage = "hash-record-exception"
                if (original.reused) reused++ else fullReads++
                if (original.key != null && cache != null && !cacheUnavailable) try {
                    cache.save(CachedOriginalDigest(original.key, original.sha256))
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { cacheUnavailable = true }
                observedDigests[photo.uri] = original
                byHash.getOrPut(photo.size to original.sha256) { mutableListOf() }.add(photo)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                unverified += photo
                verificationFailures[failureStage] = (verificationFailures[failureStage] ?: 0) + 1
            }
            if (index % 16 == 15 || index == candidates.lastIndex)
                progress(DuplicateScanProgress(DuplicateScanStage.HASHING, index + 1, candidates.size))
        }
        // A late external edit/revoke invalidates the whole matched set;
        // never publish a silently narrowed group from an earlier hash pass.
        val groups = mutableListOf<SimilarityGroup>()
        val matchedBuckets = byHash.values.filter { it.size > 1 }
        val verifyTotal = matchedBuckets.sumOf { it.size }
        var verifiedChecks = 0
        progress(DuplicateScanProgress(DuplicateScanStage.VERIFYING, 0, verifyTotal))
        for (bucket in matchedBuckets) {
            var valid = true
            for (photo in bucket) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val failure = try {
                    val observed = observedDigests.getValue(photo.uri)
                    // Re-open the actual original before publication. A stable
                    // descriptor can reuse this attempt's digest; a changed or
                    // opaque descriptor cannot silently publish stale evidence.
                    if (!catalog.matchesCurrent(photo)) "provider-before"
                    else {
                        verificationOpens++
                        val actual = readOriginalDigest(context.contentResolver, photo, buffer) { key ->
                            observed.sha256.takeIf { key == observed.key }
                        }
                        if (actual != null && !actual.reused) verificationFullReads++
                        when {
                            actual == null -> "original-unreadable-or-unstable"
                            actual.sha256 != observed.sha256 -> "digest-changed"
                            observed.key != null && actual.key != observed.key -> "descriptor-changed"
                            !catalog.matchesCurrent(photo) -> "provider-after"
                            else -> null
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { "verification-exception" }
                if (failure != null) {
                    valid = false
                    verificationFailures[failure] = (verificationFailures[failure] ?: 0) + 1
                }
                verifiedChecks++
                if (verifiedChecks % 16 == 0 || verifiedChecks == verifyTotal)
                    progress(DuplicateScanProgress(DuplicateScanStage.VERIFYING, verifiedChecks, verifyTotal))
            }
            if (valid) groups += SimilarityGroup(com.marios.swipephotocleaner.core.SimilarityKind.EXACT, bucket,
                exactSets = listOf(bucket.map { it.uri.toString() }.toSet()))
            else unverified += bucket
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (cache != null && !cacheUnavailable) try { cache.trim() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { cacheUnavailable = true }
        DuplicateFolderScan(groups, unverified.size, reused, cacheUnavailable, distinct.size, candidates.size,
            verificationFailures.toMap(), unverified.toSet(),
            ExactScanWork(digestOpens, fullReads, verificationOpens, verificationFullReads))
    }

/** Cache only versioned rows with a regular, currently open original descriptor.
 * Opaque streams and missing generations fall back to full hashing. */
private fun originalDigestKey(photo: GalleryPhoto, fd: FileDescriptor, offset: Long): String? {
    if (offset != 0L || photo.databaseVersion.isNullOrBlank() ||
        photo.generation == null || photo.generation <= 0L ||
        photo.addedGeneration == null || photo.addedGeneration <= 0L) return null
    val stat = try { Os.fstat(fd) } catch (_: Exception) { return null }
    if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != photo.size ||
        stat.st_ino <= 0L || stat.st_mtime <= 0L || stat.st_ctime <= 0L) return null
    val fields = listOf("original-sha256-v1", photo.databaseVersion, photo.uri.toString(),
        photo.volume, photo.path, photo.name, photo.kind.name, photo.generation,
        photo.addedGeneration, photo.modifiedMs, photo.addedMs, photo.size,
        stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec,
        stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec)
    val identity = fields.joinToString("") { value ->
        val text = value?.toString() ?: return@joinToString "-1:"
        "${text.length}:$text"
    }
    return java.security.MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

private data class OriginalDigest(val sha256: String, val key: String?, val reused: Boolean)

/** Cache hits are read-only scan evidence, never authority to mutate media.
 * Every candidate opens the original descriptor even when reusing a digest. */
private suspend fun readOriginalDigest(resolver: ContentResolver, photo: GalleryPhoto,
    buffer: ByteArray, lookup: suspend (String) -> String?): OriginalDigest? {
    if (!photo.sizeKnown || photo.size <= 0L || buffer.isEmpty()) return null
    return try {
        val uri = MediaStore.setRequireOriginal(photo.uri)
        suspend fun consume(stream: java.io.InputStream, fd: FileDescriptor, offset: Long): OriginalDigest? {
            val before = originalDigestKey(photo, fd, offset)
            val previous = before?.let { lookup(it) }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (previous != null && previous.length == 64 &&
                previous.all { it in '0'..'9' || it in 'a'..'f' }) {
                if (originalDigestKey(photo, fd, offset) != before) return null
                return OriginalDigest(previous, before, true)
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            var length = 0L
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                if (count == 0 || count.toLong() > photo.size - length) return null
                length += count
                digest.update(buffer, 0, count)
            }
            if (length != photo.size || (before != null && originalDigestKey(photo, fd, offset) != before)) return null
            return OriginalDigest(digest.digest().joinToString("") { "%02x".format(it) }, before, false)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
            val descriptor = resolver.openTypedAssetFileDescriptor(uri, "*/*", options) ?: return null
            descriptor.use { asset ->
                val cacheOffset = if (asset.declaredLength == -1L || asset.declaredLength == photo.size)
                    asset.startOffset else -1L
                asset.createInputStream().use { consume(it, asset.fileDescriptor, cacheOffset) }
            }
        } else {
            val descriptor = resolver.openFileDescriptor(uri, "r") ?: return null
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { consume(it, descriptor.fileDescriptor, 0L) }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}

/** Decision and date-history evidence always reads the complete original. */
internal suspend fun hashOriginalMedia(resolver: ContentResolver, photo: GalleryPhoto,
    buffer: ByteArray = ByteArray(64 * 1024)): String? =
    readOriginalDigest(resolver, photo, buffer) { null }?.sha256

/** Rehash every copy in every touched exact set, without narrowing scope.
 * The caller additionally revalidates current provider and Room identities. */
internal data class VerifiedOriginalSet(val copies: List<GalleryPhoto>, val sha256: String)

private suspend fun verifiedOriginalSets(resolver: ContentResolver, sets: List<List<GalleryPhoto>>): List<VerifiedOriginalSet>? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val seen = HashSet<String>()
        val verified = ArrayList<VerifiedOriginalSet>(sets.size)
        val buffer = ByteArray(64 * 1024)
        for (set in sets) {
            if (set.size < 2 || set.any { it.size != set.first().size })
                return@withContext null
            var expected: String? = null
            for (photo in set) {
                if (!seen.add(photo.uri.toString()) || !photo.sizeKnown || photo.size <= 0L)
                    return@withContext null
                val hash = hashOriginalMedia(resolver, photo, buffer) ?: return@withContext null
                if (expected != null && hash != expected) return@withContext null
                expected = hash
            }
            verified += VerifiedOriginalSet(set.toList(), requireNotNull(expected))
        }
        verified.takeIf { it.isNotEmpty() }
    }

/** Validate the pair projection and protect the remaining copy in a larger
 * canonical set. A deliberately acknowledged two-folder-only Keep neither
 * remains available; overlapping pairs may not silently exhaust a set. */
fun DuplicateFolderPair.preservesOtherCopies(proposed: Map<GalleryPhoto, String>,
    usableOutsidePair: (GalleryPhoto) -> Boolean): Boolean {
    if (canonicalSets.size != exactSets.size || proposed.keys != photos.toSet()) return false
    val all = canonicalSets.flatten()
    if (all.map { it.uri }.distinct().size != all.size) return false
    return canonicalSets.zip(exactSets).all { (whole, projection) ->
        val inPair = whole.filter { DuplicateAlbum(it.volume, it.path) in setOf(first, second) }
        inPair.toSet() == projection.toSet() && inPair.size == projection.size &&
            (whole.size == projection.size || whole.any {
                proposed[it] == "keep" || (it !in proposed && usableOutsidePair(it))
            })
    }
}

/** A pair must affect exactly its two named folders, never a third folder. */
internal suspend fun verifiedDuplicateSets(resolver: ContentResolver, pair: DuplicateFolderPair): List<VerifiedOriginalSet>? =
    if (pair.first != pair.second && pair.exactSets.all { set ->
        set.map { DuplicateAlbum(it.volume, it.path) }.toSet() == setOf(pair.first, pair.second)
    } && pair.preservesOtherCopies(pair.decisions(true, true)) { true })
        verifiedOriginalSets(resolver, pair.canonicalSets) else null

suspend fun verifyDuplicateSets(resolver: ContentResolver, pair: DuplicateFolderPair): Boolean =
    verifiedDuplicateSets(resolver, pair) != null

/** Canonical file/priority plan verification has the same exact byte gate. */
internal suspend fun verifiedExactDuplicatePlan(resolver: ContentResolver, plan: DuplicateKeepPlan): List<VerifiedOriginalSet>? =
    verifiedOriginalSets(resolver, plan.sets.map { it.copies })

suspend fun verifyExactDuplicatePlan(resolver: ContentResolver, plan: DuplicateKeepPlan): Boolean =
    verifiedExactDuplicatePlan(resolver, plan) != null
