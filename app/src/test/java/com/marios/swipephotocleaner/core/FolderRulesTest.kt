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

    @Test fun collisionRenamesOnlyIncomingFile() {
        val existing = setOf("photo.jpg")
        val name = CollisionNames.pick("photo.jpg", 1000, null) { it in existing }
        assertNotEquals("photo.jpg", name)
        assertTrue(name.endsWith(".jpg"))
        assertEquals("unique.jpg", CollisionNames.pick("unique.jpg", null, null) { it in existing })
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
        // After the final decision was queued, existing older photos must not reappear.
        assertEquals(1, SortCursor.nextIndex(listOf(ordered[0]), ordered[1]))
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
