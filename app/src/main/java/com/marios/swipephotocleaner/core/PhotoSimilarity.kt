package com.marios.swipephotocleaner.core

import kotlin.math.*

enum class SimilarityKind(val label: String) {
    EXACT("Exact files"), VISUAL("Visual duplicates"), SIMILAR("Similar shots"),
    BURST("Burst shots"), DUPLICATE_FOLDERS("Duplicates by folder")
}

/** Independently implemented DCT perceptual hash (not cryptographic identity). */
data class VisualFingerprint(
    val hash: Long, val red: Int, val green: Int, val blue: Int,
    val aspect: Double, val textured: Boolean
)

object PhotoSimilarity {
    private const val SIZE = 32
    private val basis = Array(8) { k ->
        DoubleArray(SIZE) { n -> cos(PI * (n + 0.5) * k / SIZE) }
    }

    fun fingerprint(pixels: IntArray, width: Int, height: Int): VisualFingerprint {
        require(pixels.size == SIZE * SIZE && width > 0 && height > 0)
        val luma = DoubleArray(pixels.size)
        var red = 0; var green = 0; var blue = 0
        for (i in pixels.indices) {
            val p = pixels[i]
            // Deterministic black compositing of transparency.
            val a = (p ushr 24) and 255
            val r = ((p ushr 16) and 255) * a / 255
            val g = ((p ushr 8) and 255) * a / 255
            val b = (p and 255) * a / 255
            red += r; green += g; blue += b
            luma[i] = 0.299 * r + 0.587 * g + 0.114 * b
        }
        val mean = luma.average()
        val variance = luma.sumOf { (it - mean) * (it - mean) } / luma.size
        val rows = Array(SIZE) { y -> DoubleArray(8) { u ->
            (0 until SIZE).sumOf { x -> luma[y * SIZE + x] * basis[u][x] }
        } }
        val coefficients = DoubleArray(63)
        var index = 0
        for (v in 0..7) for (u in 0..7) {
            if (u == 0 && v == 0) continue
            val scale = if (u == 0 || v == 0) 1 / sqrt(2.0) else 1.0
            coefficients[index++] = scale * (0 until SIZE).sumOf { y -> rows[y][u] * basis[v][y] }
        }
        val median = coefficients.sorted()[coefficients.size / 2]
        var hash = 0L
        coefficients.forEachIndexed { i, c -> if (c > median) hash = hash or (1L shl i) }
        return VisualFingerprint(hash, red / pixels.size, green / pixels.size, blue / pixels.size,
            width.toDouble() / height, variance >= 100)
    }

    fun distance(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)

    fun visualMatch(a: VisualFingerprint, b: VisualFingerprint, screenshot: Boolean): Boolean {
        if (!a.textured || !b.textured || !compatible(a, b, if (screenshot) 20 else 42)) return false
        return distance(a.hash, b.hash) <= if (screenshot) 2 else 6
    }

    fun compatible(a: VisualFingerprint, b: VisualFingerprint, colorLimit: Int): Boolean =
        a.aspect > 0 && b.aspect > 0 && abs(ln(a.aspect / b.aspect)) <= 0.18 &&
            (abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)) / 3 <= colorLimit

    fun similarCandidate(a: VisualFingerprint, b: VisualFingerprint, captureA: Long?, captureB: Long?): Boolean {
        if (!a.textured || !b.textured || !compatible(a, b, 55)) return false
        val closeInTime = captureA != null && captureB != null &&
            abs(captureA.toDouble() - captureB.toDouble()) <= 60_000
        return distance(a.hash, b.hash) <= if (closeInTime) 18 else 10
    }

    /** Independently retrieved central-crop candidates still require the
     * existing MobileNet similarity confirmation; never visual duplicates. */
    fun centerCropCandidate(a: VisualFingerprint, b: VisualFingerprint, aCenter: Long?, bCenter: Long?): Boolean =
        a.textured && b.textured && compatible(a, b, 42) &&
            ((aCenter != null && distance(aCenter, b.hash) <= 6) ||
                (bCenter != null && distance(a.hash, bCenter) <= 6))

    /** Exact cosine confirmation is independent of how a candidate was found.
     * Existing perceptual evidence permits the calibrated .90 threshold;
     * a purely embedding-retrieved pair requires stronger evidence, and
     * different shapes/colors remain excluded. Never classifies a duplicate.
     */
    fun similarEvidence(a: VisualFingerprint, b: VisualFingerprint, captureA: Long?,
                        captureB: Long?, aCenter: Long?, bCenter: Long?, cosine: Double): Boolean {
        if (!a.textured || !b.textured || !cosine.isFinite() || cosine < .90 || !compatible(a, b, 55)) return false
        return similarCandidate(a, b, captureA, captureB) ||
            centerCropCandidate(a, b, aCenter, bCenter) || cosine >= .92
    }

    /** Additional camera-burst candidates must still have a real capture
     * interval, compatible content and independent distributed scene evidence.
     * This is not a match by itself, and never classifies a visual duplicate. */
    fun burstCandidate(a: VisualFingerprint, b: VisualFingerprint, captureA: Long?,
                       captureB: Long?, cosine: Double): Boolean =
        cosine.isFinite() && cosine >= .82 && a.textured && b.textured &&
            captureA != null && captureB != null && captureA > 0 && captureB > 0 &&
            abs(captureA.toDouble()-captureB.toDouble()) <= 60_000 &&
            abs(a.aspect/b.aspect-1) <= .015 && compatible(a, b, 55) &&
            distance(a.hash,b.hash) <= 24

    fun quantize(vector: FloatArray): ByteArray? {
        if (vector.isEmpty() || vector.any { !it.isFinite() }) return null
        val norm = sqrt(vector.sumOf { it.toDouble() * it })
        if (norm <= 0) return null
        return ByteArray(vector.size) { (vector[it] / norm * 127).roundToInt().coerceIn(-127, 127).toByte() }
    }

    fun cosine(a: ByteArray, b: ByteArray): Double {
        if (a.size != b.size || a.isEmpty()) return -1.0
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble(); val y = b[i].toDouble()
            dot += x * y; aa += x * x; bb += y * y
        }
        return if (aa == 0.0 || bb == 0.0) -1.0 else (dot / sqrt(aa * bb)).coerceIn(-1.0, 1.0)
    }
}

/** Exact Hamming-radius retrieval; unlike prefix buckets it cannot miss a bit
 * difference in a different prefix. Worst-case traversal is data-dependent. */
class HammingIndex<T> {
    private class Node<T>(val hash: Long, val values: MutableList<T>, val children: MutableMap<Int, Node<T>> = mutableMapOf())
    private var root: Node<T>? = null
    fun add(hash: Long, value: T) {
        var current = root ?: run { root = Node(hash, mutableListOf(value)); return }
        while (true) {
            val distance = PhotoSimilarity.distance(hash, current.hash)
            if (distance == 0) { current.values.add(value); return }
            val child = current.children[distance]
            if (child == null) { current.children[distance] = Node(hash, mutableListOf(value)); return }
            current = child
        }
    }

    fun within(hash: Long, radius: Int, check: () -> Unit = {}): List<T> {
        require(radius in 0..64)
        val start = root ?: return emptyList()
        val stack = ArrayDeque<Node<T>>()
        stack.add(start)
        val result = mutableListOf<T>()
        while (stack.isNotEmpty()) {
            check()
            val node = stack.removeLast()
            val distance = PhotoSimilarity.distance(hash, node.hash)
            if (distance <= radius) result.addAll(node.values)
            node.children.forEach { (edge, child) ->
                if (edge in (distance - radius)..(distance + radius)) stack.add(child)
            }
        }
        return result
    }
}
