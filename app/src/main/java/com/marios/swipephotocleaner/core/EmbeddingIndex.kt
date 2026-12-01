package com.marios.swipephotocleaner.core

/**
 * Bounded angular locality-sensitive index for the already quantized embedding.
 * It proposes candidates, never decides a match. Eight independent 16-bit
 * random-projection tables, including the one-bit neighbours, avoid a full
 * all-gallery vector comparison. The fixed seed makes repeated scans stable.
 * Compact integer chains store one entry per group representative per table.
 */
class EmbeddingIndex(private val capacity: Int, private val limit: Int = 512) {
    companion object {
        private const val DIMENSIONS = 1024
        private const val TABLES = 8
        private const val BITS = 16
        private const val SAMPLES = 64
        private val projections = java.util.Random(0x535043L).let { rng ->
            Array(TABLES * BITS) {
                IntArray(SAMPLES) { (rng.nextInt(DIMENSIONS) shl 1) or rng.nextInt(2) }
            }
        }
    }

    init { require(capacity >= 0 && limit > 0) }
    private val heads = Array(TABLES) { IntArray(1 shl BITS) { -1 } }
    private val links = Array(TABLES) { IntArray(capacity) { -1 } }
    private val added = BooleanArray(capacity)

    data class Candidates(val ids: List<Int>, val limited: Boolean)

    fun signature(vector: ByteArray, check: () -> Unit = {}): IntArray {
        require(vector.size == DIMENSIONS)
        return IntArray(TABLES) { table ->
            check()
            var key = 0
            for (bit in 0 until BITS) {
                var sum = 0
                for (sample in projections[table * BITS + bit]) {
                    val v = vector[sample ushr 1].toInt()
                    sum += if (sample and 1 == 0) v else -v
                }
                if (sum >= 0) key = key or (1 shl bit)
            }
            key
        }
    }

    fun add(signature: IntArray, id: Int) {
        require(signature.size == TABLES && id in 0 until capacity && !added[id])
        added[id] = true
        for (table in 0 until TABLES) {
            val key = signature[table]
            require(key in heads[table].indices)
            links[table][id] = heads[table][key]
            heads[table][key] = id
        }
    }

    fun candidates(signature: IntArray, check: () -> Unit = {}): Candidates {
        require(signature.size == TABLES && signature.all { it in 0 until (1 shl BITS) })
        val found = LinkedHashSet<Int>()
        // Prefer exact signature buckets, then round-robin one-bit neighbors.
        // A dense bucket must not consume the entire budget before other
        // tables can contribute their candidates.
        fun collect(probeCount: Int, key: (Int, Int) -> Int): Boolean {
            val cursors = IntArray(TABLES * probeCount) { i ->
                heads[i % TABLES][key(i % TABLES, i / TABLES)]
            }
            while (true) {
                check()
                var active = false
                for (i in cursors.indices) {
                    val id = cursors[i]
                    if (id < 0) continue
                    active = true
                    cursors[i] = links[i % TABLES][id]
                    if (id !in found) {
                        if (found.size == limit) return false
                        found += id
                    }
                }
                if (!active) return true
            }
        }
        val exact = collect(1) { table, _ -> signature[table] }
        if (!exact) return Candidates(found.toList(), true)
        val near = collect(BITS) { table, bit -> signature[table] xor (1 shl bit) }
        return Candidates(found.toList(), !near)
    }
}

/**
 * Independent embedding retrieval with a complete-link evidence check.
 * One representative is enough for candidate lookup (every accepted member
 * must also match that representative). Candidate limits are reported to the
 * caller, never passed off as a complete scan. No limit on the group size.
 */
object EmbeddingGrouping {
    // Intern identical quantized vectors only for cosine math, never for
    // media equivalence: the per-photo match predicate still runs for each pair.
    private class VectorKey(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is VectorKey && bytes.contentEquals(other.bytes)
    }
    private class Prepared(val bytes: ByteArray) {
        // 1024 signed-byte products fit exactly in Int. Avoid a double
        // conversion/multiplication per element for every dense candidate.
        val normSquared = bytes.sumOf { it.toInt() * it.toInt() }
        var references = 0
        var signature: IntArray? = null
        fun cosine(other: Prepared): Double {
            if (bytes.size != other.bytes.size || bytes.isEmpty() || normSquared == 0 ||
                other.normSquared == 0) return -1.0
            if (this === other) return 1.0
            var dot = 0
            for (i in bytes.indices) dot += bytes[i].toInt() * other.bytes[i].toInt()
            return (dot / kotlin.math.sqrt(normSquared.toDouble() * other.normSquared)).coerceIn(-1.0, 1.0)
        }
    }
    private data class Member<T>(val item: T, val vector: Prepared)
    private class Group<T> {
        val members = mutableListOf<T>()
        val witnesses = mutableListOf<Member<T>>()
        private val evidence = HashSet<Pair<Prepared, Any>>()
        fun add(item: T, vector: Prepared, key: Any?) {
            members += item
            // Equal embeddings alone are NOT evidence equivalence. Only
            // callers supplying the full non-vector predicate inputs may
            // deduplicate otherwise identical verification work.
            if (key == null || evidence.add(vector to key)) witnesses += Member(item, vector)
        }
    }

    suspend fun <T> cluster(
        items: List<T>,
        vector: (T) -> ByteArray,
        matches: suspend (T, T, Double) -> Boolean,
        check: () -> Unit = {},
        onLimited: (T) -> Unit = {},
        progress: suspend (Int, Int) -> Unit = { _, _ -> },
        evidenceKey: ((T) -> Any?)? = null
    ): List<List<T>> {
        val index = EmbeddingIndex(items.size)
        val groups = mutableListOf<Group<T>>()
        val vectors = HashMap<VectorKey, Prepared>()
        var pairsSinceProgress = 0
        for ((position, item) in items.withIndex()) {
            check()
            val key = VectorKey(vector(item))
            val prepared = vectors.getOrPut(key) { Prepared(key.bytes) }
            val signature = prepared.signature ?: index.signature(prepared.bytes, check).also {
                prepared.signature = it
            }
            // Small album/scope scans have a strict finite upper bound.
            // Approximate LSH can omit even high-cosine pairs; exhaustive
            // group representatives remove that failure mode without changing
            // the complete-link predicate or large-gallery resource bound.
            val candidates = if (items.size <= 64)
                EmbeddingIndex.Candidates(groups.indices.toList(), false)
            else index.candidates(signature, check)
            if (candidates.limited) onLimited(item)
            var best = -1
            var bestWorst = Double.NEGATIVE_INFINITY
            // Per-query only, and only for a vector with repeated witnesses.
            // All-distinct sets allocate no pair cache, never an N² matrix.
            var repeatedCosines: MutableMap<Prepared, Double>? = null
            for (candidate in candidates.ids) {
                check()
                var worst = 1.0
                var valid = true
                for (member in groups[candidate].witnesses) {
                    check()
                    val cosine = if (member.vector === prepared || member.vector.references <= 1)
                        prepared.cosine(member.vector)
                    else {
                        val cache = repeatedCosines ?: HashMap<Prepared, Double>().also { repeatedCosines = it }
                        cache.getOrPut(member.vector) { prepared.cosine(member.vector) }
                    }
                    val matchesAll = matches(item, member.item, cosine)
                    if (++pairsSinceProgress >= 4096) {
                        progress(position, items.size)
                        pairsSinceProgress = 0
                    }
                    if (!matchesAll) { valid = false; break }
                    worst = minOf(worst, cosine)
                    if (worst < bestWorst) { valid = false; break }
                }
                if (valid && (worst > bestWorst || worst == bestWorst &&
                        (best < 0 || groups[candidate].members.size > groups[best].members.size ||
                            groups[candidate].members.size == groups[best].members.size && candidate < best))) {
                    best = candidate
                    bestWorst = worst
                }
            }
            if (best < 0) {
                index.add(signature, groups.size)
                groups += Group<T>().also { it.add(item, prepared, evidenceKey?.invoke(item)) }
            } else groups[best].add(item, prepared, evidenceKey?.invoke(item))
            prepared.references++
            if (position % 16 == 15 || position == items.lastIndex) progress(position + 1, items.size)
        }
        return groups.map { it.members }
    }
}
