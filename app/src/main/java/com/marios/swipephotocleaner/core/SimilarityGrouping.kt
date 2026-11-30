package com.marios.swipephotocleaner.core

/** Deterministic complete-link clustering. Every candidate fit is considered;
 * the smallest worst Hamming distance wins. No fixed group-size cutoff.
 * Callers use exact/visual equivalence buckets to avoid comparing huge copies
 * of the same representation repeatedly. Disjoint output avoids double-counts.
 */
object SimilarityGrouping {
    private data class Member<T>(val item: T, val hash: Long, val alternate: Long?)
    suspend fun <T> cluster(
        items: List<T>, radius: Int, hash: (T) -> Long,
        matches: suspend (T, T) -> Boolean, check: () -> Unit = {},
        progress: suspend (Int, Int) -> Unit = { _, _ -> },
        alternateHash: ((T) -> Long?)? = null
    ): List<List<T>> {
        val index = HammingIndex<Int>()
        val alternateIndex = HammingIndex<Int>()
        val groups = mutableListOf<MutableList<Member<T>>>()
        var pairsSinceProgress = 0
        for ((position, item) in items.withIndex()) {
            check()
            val h = hash(item)
            val alternate = alternateHash?.invoke(item)
            var best = -1
            var bestDistance = Int.MAX_VALUE
            val candidates = index.within(h, radius, check).toMutableSet()
            if (alternateHash != null) {
                candidates += alternateIndex.within(h, 6, check)
                alternate?.let { candidates += index.within(it, 6, check) }
            }
            for (candidate in candidates) {
                check()
                var distance = 0
                var valid = true
                for (member in groups[candidate]) {
                    check()
                    val other = member.hash
                    val cross = minOf(alternate?.let { PhotoSimilarity.distance(it, other) } ?: Int.MAX_VALUE,
                        member.alternate?.let { PhotoSimilarity.distance(h, it) } ?: Int.MAX_VALUE)
                    val d = minOf(PhotoSimilarity.distance(h, other), cross.takeIf { it <= 6 } ?: Int.MAX_VALUE)
                    // A complete-link worst distance can only increase.
                    // Do not run another expensive raster comparison for a
                    // group that can no longer beat the best verified fit.
                    if (d > radius || d > bestDistance) { valid = false; break }
                    val verified = matches(item, member.item)
                    if (++pairsSinceProgress >= 128) {
                        progress(position, items.size)
                        pairsSinceProgress = 0
                    }
                    if (!verified) { valid = false; break }
                    distance = maxOf(distance, d)
                }
                if (valid && (distance < bestDistance || distance == bestDistance &&
                        (best < 0 || groups[candidate].size > groups[best].size ||
                            groups[candidate].size == groups[best].size && candidate < best))) {
                    best = candidate; bestDistance = distance
                }
            }
            if (best < 0) {
                index.add(h, groups.size)
                alternate?.let { alternateIndex.add(it, groups.size) }
                groups += mutableListOf(Member(item, h, alternate))
            } else groups[best] += Member(item, h, alternate)
            if (position % 16 == 15 || position == items.lastIndex) progress(position + 1, items.size)
        }
        return groups.map { group -> group.map { it.item } }
    }
}

/** Advisory thumbnail measurements, not a judgement of subject or artistic
 * quality. Resolution, edge contrast and balanced exposure are explainable. */
data class PhotoQuality(val sourcePixels: Long, val sharpness: Double, val exposure: Double) {
    val score: Double get() = kotlin.math.ln(sourcePixels.coerceAtLeast(1).toDouble()) * 0.18 +
        sharpness.coerceIn(0.0, 255.0) / 64.0 + (1.0 - kotlin.math.abs(exposure - 127.5) / 127.5)
    companion object {
        fun measure(pixels: IntArray, width: Int, height: Int, sourcePixels: Long): PhotoQuality {
            require(width > 0 && height > 0 && pixels.size.toLong() == width.toLong() * height)
            fun light(pixel: Int) = .299 * ((pixel ushr 16) and 255) +
                .587 * ((pixel ushr 8) and 255) + .114 * (pixel and 255)
            val luma = DoubleArray(pixels.size) { light(pixels[it]) }
            var edges = 0.0; var count = 0L
            for (y in 0 until height) for (x in 0 until width) {
                val i = y * width + x
                if (x > 0) { edges += kotlin.math.abs(luma[i] - luma[i - 1]); count++ }
                if (y > 0) { edges += kotlin.math.abs(luma[i] - luma[i - width]); count++ }
            }
            return PhotoQuality(sourcePixels, if (count == 0L) 0.0 else edges / count, luma.average())
        }
    }
}
