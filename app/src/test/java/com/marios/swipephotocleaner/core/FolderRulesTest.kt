package com.marios.swipephotocleaner.core

import org.junit.Assert.*
import org.junit.Test

class FolderRulesTest {
    @Test fun normalizesPathsAndRejectsTraversal() {
        assertEquals("Pictures/Travel/", FolderRules.normalize("Travel"))
        assertEquals("DCIM/Camera/", FolderRules.normalize("DCIM/Camera/"))
        assertEquals("Download/MyPictures/", FolderRules.normalize("Download/MyPictures/"))
        assertEquals("Download/", FolderRules.normalize("Download/"))
        assertEquals("Screenshots/", FolderRules.normalize("Screenshots/"))
        assertNull(FolderRules.normalize("../DCIM"))
        assertNull(FolderRules.normalize("/storage/emulated/0/DCIM"))
        assertNull(FolderRules.normalize("Pictures/a:b"))
        val only = "Pictures/Travel/"
        assertEquals(only to only, FolderRules.resolveDestinations("Travel", ""))
        assertEquals(only to only, FolderRules.resolveDestinations("", only))
        assertEquals(only to "DCIM/Camera/", FolderRules.resolveDestinations("Travel", "DCIM/Camera/"))
        assertNull(FolderRules.resolveDestinations("", " "))
        assertNull(FolderRules.resolveDestinations("Travel", "/Pictures/Unsafe/"))
        assertNull(FolderRules.resolveDestinations("Pictures/Travel/", "pictures/travel/"))
    }

    @Test fun globalExclusionsIncludeDescendants() {
        assertTrue(FolderRules.isWithin("DCIM/Camera/Trip/", "DCIM/Camera/"))
        assertTrue(FolderRules.isWithin("dcim/CAMERA/Trip/", "DCIM/Camera/"))
        assertTrue(FolderRules.sameDirectory("Pictures/Sorted/", "pictures/SORTED"))
        assertFalse(FolderRules.sameDirectory("Pictures/Sorted/", "Pictures/Sorted2/"))
        assertFalse(FolderRules.isWithin("DCIM/Camera2/", "DCIM/Camera/"))
        assertFalse(FolderRules.isVisibleSource(
            "DCIM/Camera/", "Pictures/Left/", "Pictures/Right/", false, false, listOf("DCIM/")
        ))
        assertTrue(FolderRules.isVisibleSource(
            "DCIM/Camera/", "Pictures/Left/", "Pictures/Right/", false, false, emptyList()
        ))
    }

    @Test fun closestFolderRuleWinsWithoutOverridingPairDestinationPolicy() {
        val rules = mapOf("Pictures/" to true, "Pictures/Family/" to false,
            "Pictures/Family/Private/" to true)
        assertTrue(FolderRules.isExcluded("Pictures/", rules))
        assertTrue(FolderRules.isExcluded("Pictures/Screenshots/", rules))
        assertFalse(FolderRules.isExcluded("pictures/FAMILY/", rules))
        assertFalse(FolderRules.isExcluded("Pictures/Family/New/Trip/", rules))
        assertTrue(FolderRules.isExcluded("Pictures/Family/Private/Trip/", rules))
        assertTrue(FolderRules.isExcluded("Pictures/Family2/", rules))
        assertFalse(FolderRules.isExcluded("Pictures2/Family/", rules))
        assertEquals(FolderRules.ExclusionState.EXCLUDED, FolderRules.exclusionState("pictures/", rules))
        assertEquals(FolderRules.ExclusionState.INHERITED, FolderRules.exclusionState("Pictures/Screenshots/", rules))
        assertEquals(FolderRules.ExclusionState.INCLUDED, FolderRules.exclusionState("pictures/FAMILY/", rules))
        assertEquals(FolderRules.ExclusionState.INCLUDED, FolderRules.exclusionState("Pictures/Family/New/Trip/", rules))
        assertEquals(FolderRules.ExclusionState.EXCLUDED, FolderRules.exclusionState("Pictures/Family/Private/", rules))
        assertEquals(FolderRules.ExclusionState.INHERITED, FolderRules.exclusionState("Pictures/Family/Private/Trip/", rules))
        assertEquals(FolderRules.ExclusionState.INCLUDED, FolderRules.exclusionState("Pictures2/Family/", rules))
        assertEquals(FolderRules.ExclusionState.EXCLUDED, FolderRules.exclusionState("pictures/family/",
            mapOf("Pictures/Family/" to false, "PICTURES/FAMILY/" to true)))
        assertEquals(setOf("pictures/", "pictures/family/"), FolderRules.mixedExclusionBranches(rules))
        assertEquals(setOf("pictures/", "pictures/family/"),
            FolderRules.mixedExclusionBranches(mapOf("PICTURES/" to true, "pictures/FAMILY/" to false,
                "pictures/family/PRIVATE/" to true, "Pictures2/" to false)))
        assertTrue(FolderRules.mixedExclusionBranches(emptyMap()).isEmpty())
        assertEquals(setOf("pictures/"), FolderRules.mixedExclusionBranches(mapOf("Pictures/Family/" to true)))
        assertTrue(FolderRules.mixedExclusionBranches(mapOf("Pictures/" to true, "Pictures/Family/" to true)).isEmpty())
        assertFalse(FolderRules.isVisibleSource("Pictures/Family/New/", "Pictures/Family/",
            "DCIM/Other/", false, false, rules))
        assertTrue(FolderRules.isVisibleSource("Pictures/Family/New/", "Pictures/Family/",
            "DCIM/Other/", true, false, rules))
        // In single mode the exact destination can never be moved to itself;
        // the optional source flag admits only permitted descendants.
        val single = "Pictures/Family/"
        assertFalse(FolderRules.isVisibleSource(single, single, single, true, true, rules))
        assertTrue(FolderRules.isVisibleSource(single + "New/", single, single, true, true, rules))
        assertFalse(FolderRules.isVisibleSource(single + "Private/", single, single, true, true, rules))
        assertFalse(FolderRules.isVisibleSource(single + "New/", single, single, false, false, rules))
        assertFalse(FolderRules.isVisibleSource(single, single, single, true, true, emptyList()))
        assertTrue(FolderRules.isVisibleSource(single + "New/", single, single, true, true, emptyList()))
    }

    @Test fun directoryTreeIncludesIntermediateAndPersistedEmptyFoldersInPreorder() {
        val paths = listOf("Pictures/A/Deep/Leaf/", "Pictures/A-Other/", "DCIM/Camera/",
            "pictures/A/deep/Second/", "Pictures/Direct/")
        val roots = listOf("Pictures/", "Pictures/A/Empty/")
        val rows = FolderRules.directoryTree(paths, roots)
        assertEquals(listOf("Pictures/", "Pictures/A/", "Pictures/A/Deep/",
            "Pictures/A/Deep/Leaf/", "pictures/A/deep/Second/", "Pictures/A/Empty/",
            "Pictures/A-Other/", "Pictures/Direct/").map(FolderRules::directoryKey),
            rows.map { FolderRules.directoryKey(it.path) })
        assertEquals(listOf(0, 1, 2, 3, 3, 2, 1, 1), rows.map { it.depth })
        assertTrue(FolderRules.directoryTree(paths).any { it.path == "DCIM/" && it.depth == 0 })
        assertTrue(FolderRules.directoryTree(paths, emptyList()).isEmpty())
    }

    @Test fun collisionRenamesOnlyIncomingFile() {
        val existing = setOf("photo.jpg")
        val name = CollisionNames.pick("photo.jpg", 1000, null) { it in existing }
        assertNotEquals("photo.jpg", name)
        assertTrue(name.endsWith(".jpg"))
        assertEquals("unique.jpg", CollisionNames.pick("unique.jpg", null, null) { it in existing })
        val stamp = "20240229_112233"
        for (size in listOf(239, 250, 255)) {
            val original = "a".repeat(size - 4) + ".jpg"
            assertEquals(original, CollisionNames.pick(original, null, null) { false })
            val first = CollisionNames.pick(original, null, null, stamp) { it.equals(original, true) }
            val second = CollisionNames.pick(original, null, null, stamp) {
                it.equals(original, true) || it.equals(first, true)
            }
            assertTrue(first.endsWith("_${stamp}.jpg"))
            assertTrue(second.endsWith("_${stamp}_2.jpg"))
            assertTrue(first.toByteArray().size <= 255)
            assertTrue(second.toByteArray().size <= 255)
        }
        val unicode = "😀".repeat(62) + ".jpg"
        val fitted = CollisionNames.pick(unicode, null, null, stamp) { it == unicode }
        assertTrue(ProviderFilenameBudget.valid(fitted))
        assertTrue(fitted.endsWith("_${stamp}.jpg"))
        assertTrue(fitted.substringBefore("_$stamp").codePoints().allMatch { it == 0x1F600 })
        val longExtension = "x." + "a".repeat(253)
        assertTrue(runCatching { CollisionNames.pick(longExtension, null, null, stamp) { true } }.isFailure)
        for (invalid in listOf("a/b.jpg", "a\u0000.jpg", "a".repeat(256), "\uD800.jpg")) {
            assertTrue(runCatching { CollisionNames.pick(invalid, null, null) { false } }.isFailure)
        }
        var attempts = 0
        assertTrue(runCatching { CollisionNames.pick("photo.jpg", null, null, stamp) { attempts++; true } }.isFailure)
        assertEquals(1 + ProviderFilenameBudget.MAX_ATTEMPTS, attempts)
    }

    @Test fun exifUsesOriginalWallClockAndRejectsInvalidDates() {
        assertEquals("20240229_112233", CollisionNames.exifStamp("2024:02:29 11:22:33"))
        assertNull(CollisionNames.exifStamp("2023:02:29 11:22:33"))
        assertEquals("photo_20240229_112233.jpg", CollisionNames.pick(
            "photo.jpg", null, null, originalStamp = "20240229_112233"
        ) { it == "photo.jpg" })
    }

    @Test fun completedLastPhotoRemainsAtEndAfterRestart() {
        val ordered = listOf(SortKey(300, 3), SortKey(200, 2))
        assertEquals(2, SortCursor.nextIndex(ordered, SortCursor.END))
        assertEquals(0, SortCursor.nextIndex(ordered, null))
        val newMedia = listOf(SortKey(400, 4), ordered[0])
        assertEquals(0, SortCursor.nextIndex(newMedia, SortCursor.reopenedAnchor(SortCursor.END, ordinary = true)))
        assertEquals(0, SortCursor.nextIndex(emptyList(), SortCursor.reopenedAnchor(SortCursor.END, ordinary = true)))
        assertEquals(newMedia.size, SortCursor.nextIndex(newMedia, SortCursor.reopenedAnchor(SortCursor.END, ordinary = false)))
        assertEquals(1, SortCursor.nextIndex(newMedia, SortCursor.reopenedAnchor(ordered[0], ordinary = true)))
        // After the final decision was queued, existing older photos must not reappear.
        assertEquals(1, SortCursor.nextIndex(listOf(ordered[0]), ordered[1]))
        // Missing and exhausted anchors reopen only on a fresh ordinary visit.
        val removedAnchor = ordered[1]
        assertNull(SortCursor.reopenedAnchor(removedAnchor, ordinary = true, ordered = newMedia))
        assertEquals(removedAnchor, SortCursor.reopenedAnchor(removedAnchor, ordinary = false, ordered = newMedia))
        assertEquals(removedAnchor, SortCursor.reopenedAnchor(removedAnchor, ordinary = true, ordered = emptyList()))
        assertEquals(ordered[0], SortCursor.reopenedAnchor(ordered[0], ordinary = true, ordered = newMedia))
        val olderAvailable = listOf(SortKey(100, 1))
        assertEquals(removedAnchor, SortCursor.reopenedAnchor(removedAnchor, ordinary = true, ordered = olderAvailable))
    }

    @Test fun volumeDisambiguatesTiedRowsAndLegacyCursorResumesConservatively() {
        val primary = SortKey(300, 7, "external_primary")
        val removable = SortKey(300, 7, "0123-4567")
        val older = SortKey(300, 6, "external_primary")
        val ordered = listOf(primary, removable, older)
        assertEquals(1, SortCursor.nextIndex(ordered, removable))
        assertEquals(0, SortCursor.nextIndex(ordered, SortKey(300, 7)))
        assertEquals(0, SortCursor.nextIndex(listOf(removable, older), primary))
        assertEquals(1, SortCursor.nextIndex(listOf(primary, older), removable))
        assertEquals(3, SortCursor.nextIndex(ordered, SortCursor.END))
    }

    @Test fun missingAnchorResumesAtNextOlderPhoto() {
        val ordered = listOf(SortKey(300, 3), SortKey(200, 2), SortKey(100, 1))
        assertEquals(1, SortCursor.nextIndex(ordered, SortKey(250, 99)))
        assertEquals(2, SortCursor.nextIndex(ordered, SortKey(100, 1)))
        assertEquals(3, SortCursor.nextIndex(ordered, SortKey(50, 5)))
    }
}
