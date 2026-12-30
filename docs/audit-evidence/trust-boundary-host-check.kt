package com.marios.swipephotocleaner.core

import kotlin.random.Random

/** Host-only test of exact production FolderRules/ProviderFilenameBudget,
 * CollisionNames and MediaSafety. No Android Uri, provider, or consent simulation. */
fun main() {
    var paths = 0
    val names = listOf("alpha", "ελληνικά", "照片", "😀", "a b", ".hidden", "...", "A-Other")
    for (first in names) for (last in names) for (separator in listOf("/", "//", "\\", "\\\\", "/\\")) {
        val raw = "Pictures$separator$first$separator$last/"
        val expected = "Pictures/$first/$last/"
        check(FolderRules.normalize(raw) == expected) { raw }
        check(FolderRules.normalize(expected) == expected)
        paths++
    }
    for (name in names) for (separator in listOf("/", "//", "\\", "/\\")) {
        for (bad in listOf(".", "..", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b") + (0..31).map { "a${it.toChar()}b" }) {
            val raw = "Pictures$separator$name$separator$bad${separator}leaf/"
            check(FolderRules.normalize(raw) == null)
            check(FolderRules.resolveDestinations("Pictures/Valid/", raw) == null)
            check(FolderRules.resolveDestinations(raw, "Pictures/Valid/") == null)
            paths++
        }
        check(FolderRules.normalize("$separator$name/") == null)
        check(FolderRules.resolveDestinations("Pictures/$name/", "pictures/$name/") == null)
        paths += 2
    }
    check(FolderRules.resolveDestinations("New folder", "") == ("Pictures/New folder/" to "Pictures/New folder/"))
    check(FolderRules.resolveDestinations("", "DCIM/Camera/") == ("DCIM/Camera/" to "DCIM/Camera/"))
    check(FolderRules.resolveDestinations("", "") == null)
    paths += 3

    val random = Random(534)
    val tokens = listOf("a", "é", "α", "字", "😀", "𐐷", "e\u0301")
    val stamp = "20261230_190000"
    val suffix = "_$stamp"
    var fits = 0
    for (i in 0 until 5000) {
        val stem = buildString { repeat(random.nextInt(1, 260)) { append(tokens[random.nextInt(tokens.size)]) } }
        val extension = listOf("", ".jpg", ".heic", ".照片", "." + "x".repeat(245), "." + "y".repeat(254))[i % 6]
        // Independent maximum-prefix oracle, measured at Unicode code-point boundaries.
        val codePoints = stem.codePoints().toArray()
        var expected: String? = null
        for (n in codePoints.indices) {
            val candidate = String(codePoints, 0, n + 1) + suffix + extension
            if (candidate.toByteArray(Charsets.UTF_8).size <= 255) expected = candidate else break
        }
        val result = ProviderFilenameBudget.fit(stem, suffix, extension)
        check(result == expected) { "fit case=$i" }
        if (result != null) check(ProviderFilenameBudget.valid(result))
        fits++
    }
    val invalidNames = listOf("", ".", "..", "a/b", "a\\b", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b", "\uD800.jpg", "\uDC00.jpg", "a".repeat(256), "😀".repeat(64)) +
        ((0..31) + (127..159)).map { "a${it.toChar()}b" }
    for (bad in invalidNames) {
        var queried = 0
        check(!ProviderFilenameBudget.valid(bad))
        check(runCatching { CollisionNames.pick(bad, null, null, stamp) { queried++; false } }.isFailure)
        check(queried == 0)
    }
    var collisions = 0
    for (token in tokens) for (n in 1..255) {
        val original = token.repeat(n) + ".jpg"
        if (!ProviderFilenameBudget.valid(original)) continue
        for (free in listOf(1, 2, 100)) {
            val queried = mutableListOf<String>()
            val result = CollisionNames.pick(original, null, null, stamp) {
                queried += it; queried.size <= free
            }
            check(queried.first() == original && queried.size == free + 1)
            check(queried.distinct().size == queried.size && queried.all(ProviderFilenameBudget::valid))
            check(result == queried.last() && result.endsWith((if (free == 1) suffix else "${suffix}_$free") + ".jpg"))
            collisions++
        }
        var queried = 0
        check(runCatching { CollisionNames.pick(original, null, null, stamp) { queried++; true } }.isFailure)
        check(queried == 101)
        collisions++
    }

    var metadata = 0
    val values = listOf<Long?>(null, -1, 0, 100, 101)
    val generations = listOf<Long?>(null, 100, 101)
    for (qm in values) for (om in values) for (qs in values) for (os in values)
        for (qg in generations) for (og in generations) for (mask in 0 until 64) {
            val q = QueuedMediaSource("external_primary", "Pictures/Source/", "source.jpg", qm, qs, qg)
            val o = ObservedMediaSource(
                if (mask and 1 == 0) q.volume else "secondary",
                if (mask and 2 == 0) q.path else "Pictures/Other/",
                if (mask and 4 == 0) q.name else "different.jpg", om,
                trashed = mask and 8 != 0, size = os, pending = mask and 16 != 0, generation = og)
            val dest = if (mask and 32 == 0) "Pictures/Destination/" else o.path
            val complete = qm != null && qm > 0 && qm == om && qs != null && qs > 0 && qs == os
            val safe = (mask and 31 == 0) && complete && (qg == null || qg == og)
            check((MediaSafety.rejectTrash(q, o) == null) == safe)
            check((MediaSafety.rejectMove(q, o, dest) == null) == (safe && dest != o.path))
            metadata++
        }
    println("HOST_TRUST_BOUNDARY_PASS paths=$paths fit_cases=$fits invalid_filenames=${invalidNames.size} collision_cases=$collisions metadata_cases=$metadata guard_calls=${metadata*2} seed=534")
}
