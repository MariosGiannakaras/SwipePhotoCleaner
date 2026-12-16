package com.marios.swipephotocleaner.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Paths are MediaStore volume-relative directories, not absolute filesystem paths. */
object FolderRules {
    private val illegalChars = charArrayOf('\\', ':', '*', '?', '"', '<', '>', '|')

    fun normalize(input: String): String? {
        val raw = input.trim().replace('\\', '/')
        if (raw.isEmpty() || raw.startsWith('/')) return null
        val components = raw.split('/').filter { it.isNotEmpty() }
        if (components.isEmpty() || components.any {
                it == "." || it == ".." || it.any { char -> char.code < 32 || char in illegalChars }
            }
        ) return null
        // A bare new name is created under Pictures. A path ending in '/' is
        // already a complete MediaStore RELATIVE_PATH, including single-root folders.
        val explicitlyRelative = raw.endsWith('/')
        val rooted = if (!explicitlyRelative && components.size == 1 &&
            components.first() !in setOf("DCIM", "Pictures")) {
            listOf("Pictures") + components
        } else {
            components
        }
        return rooted.joinToString("/", postfix = "/")
    }

    /** Exactly one supplied path is a single destination for both horizontal swipes.
     * Blank is intentional; a nonblank invalid path and a duplicate two-slot draft
     * must never be silently accepted as single. */
    fun resolveDestinations(leftInput: String, rightInput: String): Pair<String, String>? {
        val left = normalize(leftInput)
        val right = normalize(rightInput)
        if ((leftInput.isNotBlank() && left == null) || (rightInput.isNotBlank() && right == null)) return null
        if (left != null && right != null) return if (sameDirectory(left, right)) null else left to right
        val only = left ?: right ?: return null
        return only to only
    }

    fun sameDirectory(first: String, second: String): Boolean =
        first.trimEnd('/').equals(second.trimEnd('/'), ignoreCase = true)

    fun isWithin(folder: String, ancestor: String): Boolean {
        val normalizedFolder = folder.trimEnd('/') + "/"
        val normalizedAncestor = ancestor.trimEnd('/') + "/"
        return normalizedFolder.startsWith(normalizedAncestor, ignoreCase = true)
    }

    fun isExcluded(path: String, rules: Collection<String>): Boolean =
        rules.any { isWithin(path, it) }

    /** Most-specific rule wins; exclusion wins an equal-length tie (legacy case variants). */
    fun isExcluded(path: String, rules: Map<String, Boolean>): Boolean {
        var bestLength = -1
        var excluded = false
        for ((directory, rule) in rules) {
            val length = directory.trimEnd('/').length
            if ((length > bestLength || (length == bestLength && rule)) && isWithin(path, directory)) {
                bestLength = length
                excluded = rule
            }
        }
        return excluded
    }

    enum class ExclusionState { INCLUDED, EXCLUDED, INHERITED }

    /** Same effective rule as sorting; a direct include can override an excluded parent. */
    fun exclusionState(path: String, rules: Map<String, Boolean>): ExclusionState = when {
        !isExcluded(path, rules) -> ExclusionState.INCLUDED
        rules.any { (directory, excluded) -> excluded && sameDirectory(directory, path) } -> ExclusionState.EXCLUDED
        else -> ExclusionState.INHERITED
    }

    /** A branch has exceptions when any explicitly ruled descendant has a
     * different effective state. Keep normalized keys for presentation only. */
    fun mixedExclusionBranches(rules: Map<String, Boolean>): Set<String> =
        rules.keys.flatMap { path ->
            val state = isExcluded(path, rules)
            ancestors(path).dropLast(1).filter { isExcluded(it, rules) != state }
        }.map(::directoryKey).toSet()

    fun directoryKey(path: String): String = (path.trimEnd('/') + "/").lowercase(Locale.ROOT)

    /** Include the actual directory and all volume-relative ancestors. */
    fun ancestors(path: String): List<String> {
        val components = path.trim('/').split('/').filter { it.isNotEmpty() }
        return components.indices.map { index -> components.take(index + 1).joinToString("/", postfix = "/") }
    }

    data class DirectoryRow(val path: String, val depth: Int)

    /** True directory preorder, including missing intermediate directories.
     * With roots supplied, show only their subtrees, even when no photo is visible. */
    fun directoryTree(paths: Collection<String>, roots: Collection<String>? = null): List<DirectoryRow> {
        val directories = linkedMapOf<String, String>()
        (roots.orEmpty() + paths).forEach { path ->
            ancestors(path).forEach { ancestor ->
                if (roots == null || roots.any { isWithin(ancestor, it) }) {
                    directories.putIfAbsent(directoryKey(ancestor), ancestor)
                }
            }
        }
        // A named root with another displayed ancestor is nested, not duplicated.
        val children = directories.values.groupBy { path ->
            ancestors(path).dropLast(1).lastOrNull()?.let(::directoryKey)
                ?.takeIf { it in directories }
        }
        val rows = mutableListOf<DirectoryRow>()
        fun visit(parent: String?, depth: Int) {
            // Compare directory names without the trailing slash: A sorts before A-Other.
            children[parent].orEmpty().sortedBy { directoryKey(it).trimEnd('/') }.forEach { path ->
                rows += DirectoryRow(path, depth)
                visit(directoryKey(path), depth + 1)
            }
        }
        visit(null, 0)
        return rows
    }

    fun isVisibleSource(
        path: String,
        left: String,
        right: String,
        showLeft: Boolean,
        showRight: Boolean,
        globalExclusions: Collection<String>
    ): Boolean = !isExcluded(path, globalExclusions) &&
        (!sameDirectory(left, right) || !sameDirectory(path, left)) &&
        (showLeft || !isWithin(path, left)) &&
        (showRight || !isWithin(path, right))

    fun isVisibleSource(
        path: String, left: String, right: String, showLeft: Boolean, showRight: Boolean,
        globalExclusions: Map<String, Boolean>
    ): Boolean = !isExcluded(path, globalExclusions) &&
        (!sameDirectory(left, right) || !sameDirectory(path, left)) &&
        (showLeft || !isWithin(path, left)) && (showRight || !isWithin(path, right))
}

/** Conservative MediaProvider filename budget (UTF-8, not UTF-16 length).
 * Never split a Unicode code point or let a provider silently choose a new name. */
internal object ProviderFilenameBudget {
    const val MAX_BYTES = 255
    const val MAX_ATTEMPTS = 100

    fun valid(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." &&
            name.none { it.isISOControl() || it in "\\/:*?\"<>|" } &&
            Charsets.UTF_8.newEncoder().canEncode(name) &&
            name.toByteArray(Charsets.UTF_8).size <= MAX_BYTES

    fun fit(stem: String, suffix: String, extension: String): String? {
        val budget = MAX_BYTES - (suffix + extension).toByteArray(Charsets.UTF_8).size
        if (budget <= 0 || !Charsets.UTF_8.newEncoder().canEncode(stem)) return null
        var end = 0
        var remaining = budget
        while (end < stem.length) {
            val next = end + Character.charCount(stem.codePointAt(end))
            val bytes = stem.substring(end, next).toByteArray(Charsets.UTF_8).size
            if (bytes > remaining) break
            remaining -= bytes
            end = next
        }
        if (end == 0) return null
        return (stem.substring(0, end) + suffix + extension).takeIf(::valid)
    }
}

object CollisionNames {
    private val stamp = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss")
    private val exifFormat = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss")
        .withResolverStyle(ResolverStyle.STRICT)

    /** Preserve the original EXIF wall-clock date/time rather than converting time zones. */
    fun exifStamp(raw: String?): String? = raw?.let {
        runCatching { LocalDateTime.parse(it, exifFormat).format(stamp) }.getOrNull()
    }

    /** existingName checks one actual destination directory on one storage volume. */
    fun pick(
        original: String,
        capturedMs: Long?,
        modifiedMs: Long?,
        originalStamp: String? = null,
        existingName: (String) -> Boolean
    ): String {
        require(ProviderFilenameBudget.valid(original)) { "Original filename is invalid or exceeds the UTF-8 byte limit. Move not attempted." }
        if (!existingName(original)) return original
        val dot = original.lastIndexOf('.')
        val stem = if (dot > 0) original.substring(0, dot) else original
        val extension = if (dot > 0) original.substring(dot) else ""
        val time = capturedMs?.takeIf { it > 0L }
            ?: modifiedMs?.takeIf { it > 0L }
            ?: 0L
        val suffix = originalStamp?.takeIf { it.matches(Regex("[0-9]{8}_[0-9]{6}")) }
            ?: stamp.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
        for (index in 1..ProviderFilenameBudget.MAX_ATTEMPTS) {
            val numbered = "_" + suffix + if (index == 1) "" else "_$index"
            val candidate = ProviderFilenameBudget.fit(stem, numbered, extension)
                ?: error("Cannot preserve filename extension and collision suffix within the byte limit.")
            if (!existingName(candidate)) return candidate
        }
        error("No available collision filename within the attempt limit. Move not attempted.")
    }
}

data class SortKey(val captureMs: Long, val id: Long, val volume: String? = null)

/** A newer photo inserted before the cursor must not reset the user's place. */
object SortCursor {
    /** Persistent end marker: no older unreviewed photo exists at this cursor.
     * Raw nextIndex keeps its meaning during a visit; a fresh visit may reopen it. */
    val END = SortKey(Long.MIN_VALUE, Long.MIN_VALUE)

    /** On reopening a finished ordinary session, eligibility rather than a
     * historical terminal marker controls the available unclassified media.
     * Preserve actual in-progress anchors and isolated group progress. */
    fun reopenedAnchor(anchor: SortKey?, ordinary: Boolean, ordered: List<SortKey>? = null): SortKey? =
        if (ordinary && (anchor == END || (anchor != null && ordered != null &&
                ordered.isNotEmpty() && nextIndex(ordered, anchor) == ordered.size))) null else anchor

    fun nextIndex(ordered: List<SortKey>, anchor: SortKey?): Int {
        if (ordered.isEmpty() || anchor == null) return 0
        // Legacy cursors deliberately resume at the first tied row.
        val exact = ordered.indexOfFirst {
            it.captureMs == anchor.captureMs && it.id == anchor.id &&
                (anchor.volume == null || it.volume == anchor.volume)
        }
        if (exact >= 0) return exact
        return ordered.indexOfFirst {
            it.captureMs < anchor.captureMs ||
                (it.captureMs == anchor.captureMs && (
                    it.id < anchor.id || (it.id == anchor.id && anchor.volume != null &&
                        it.volume.orEmpty() < anchor.volume)))
        }.takeIf { it >= 0 } ?: ordered.size
    }
}
