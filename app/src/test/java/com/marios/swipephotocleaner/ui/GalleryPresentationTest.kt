package com.marios.swipephotocleaner.ui

import android.net.Uri
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
import com.marios.swipephotocleaner.data.selectionFingerprint
import com.marios.swipephotocleaner.data.decisionFingerprint
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GalleryPresentationTest {
    private val left = "Pictures/Left/"
    private val right = "Pictures/Right/"
    private val other = "Pictures/Other/"
    private fun photo(id: Long, path: String = other) = GalleryPhoto(
        id, Uri.parse("content://media/external_primary/images/media/$id"),
        "external_primary", path, "$id.jpg", id, id, 100, databaseVersion = "test-db", addedGeneration = id
    )
    private fun queued(photo: GalleryPhoto, path: String?, target: String = "folder") =
        PendingDecision(photo.uri.toString(), path, target, photo.path, photo.volume,
            photo.name, photo.captureMs, photo.modifiedMs, sourceSize = photo.size, queuedAt = photo.id, sourceVersion = photo.databaseVersion,
            sourceAddedGeneration = photo.addedGeneration)

    @Test fun progressLabelsAndDerivedDestinationNamesDoNotConflatePairsOrGroups() {
        val pair = com.marios.swipephotocleaner.data.FolderPair(leftPath = left, rightPath = right)
        assertEquals("Left / Right", pair.displayName())
        assertEquals("Other / Right", pair.copy(leftPath = other).displayName())
        assertEquals("My pair", pair.copy(name = "My pair").displayName())
        assertEquals("Start sorting", sortActionLabel("pair:1", setOf("pair:10", "pair:1:similar:g")))
        assertEquals("Continue sorting", sortActionLabel("pair:1", setOf("pair:1:scope:filter")))
        assertEquals("Start sorting", sortActionLabel("pair:1", setOf("pair:1:scope:filter:similar:g")))
        assertEquals("Continue sorting", sortActionLabel("keep-trash", setOf("keep-trash")))
    }

    @Test fun sharedAliasUsesWholeDirectoryAndNotPairOrLeafIdentity() {
        val pair = com.marios.swipephotocleaner.data.FolderPair(leftPath = left, rightPath = right, name = "Legacy")
        val aliases = mapOf("pictures/left/" to "Shared")
        assertEquals("Shared / Right", pairDisplayName(pair, aliases))
        assertEquals("Right / Shared", pairDisplayName(pair.copy(leftPath = right, rightPath = "pictures/LEFT/"), aliases))
        assertEquals("Left", folderDisplayName("DCIM/Left/", aliases))
        assertEquals("Legacy", pair.name)
    }

    @Test fun coversFollowPendingMembershipGalleryRefreshAndActualExactFolder() {
        val actual = photo(10, left)
        val nested = photo(11, left + "Nested/")
        val older = photo(12)
        val newer = photo(13)
        val rightPhoto = photo(14)
        val unavailable = photo(15)
        val gallery = listOf(rightPhoto, newer, older, nested, actual)
        val pending = listOf(queued(older, left), queued(newer, left),
            queued(rightPhoto, right), queued(unavailable, left))
        fun covers(rows: List<PendingDecision>, images: List<GalleryPhoto>) =
            destinationPreviews(setOf(left, right), rows, images)
        assertEquals(newer, covers(pending, gallery)[left])
        assertEquals(rightPhoto, covers(pending, gallery)[right])
        assertEquals(older, covers(pending.filterNot { it.photoUri == newer.uri.toString() }, gallery)[left])
        val changed = newer.copy(modifiedMs = 100L, size = 300L)
        assertEquals(older, covers(pending, gallery.map { if (it == newer) changed else it })[left])
        assertEquals(actual, covers(emptyList(), gallery)[left])
        assertNull(covers(emptyList(), gallery - actual)[left])
        assertNull(covers(pending, emptyList())[left])
        assertNull(covers(pending, emptyList())[right])
    }

    @Test fun reviewAndAlbumRetainExactOrderAndMembershipIncludingUnavailableEntries() {
        val first = queued(photo(1), left)
        val second = queued(photo(2), right)
        val third = queued(photo(3), left)
        val trash = queued(photo(4), null, "trash")
        val entries = listOf(first, second, third, trash)
        assertEquals(listOf(first, third), reviewQueue(entries, left, false))
        assertEquals(listOf(second), reviewQueue(entries, right, false))
        assertEquals(listOf(trash), reviewQueue(entries, null, true))
        assertEquals(listOf(first, third, second, trash), reviewQueue(entries, null, false))
        assertTrue(reviewQueue(entries, other, false).isEmpty())
    }

    @Test fun sourceCardsKeepExactDirectoryVolumeCoverAndRemainingCount() {
        val camera = photo(1, "DCIM/Camera/")
        val screenshots = photo(2, "Pictures/Screenshots/")
        val older = photo(3, screenshots.path)
        val sd = photo(4, screenshots.path).copy(volume = "abcd-1234")
        val nested = photo(5, screenshots.path + "Nested/")
        val albums = sourceAlbums(listOf(nested, sd, screenshots, older, camera), listOf(older, camera))
        assertEquals(4, albums.size)
        val primary = albums.single { it.key == SortScope.folderKey(screenshots.volume, screenshots.path) }
        assertEquals(screenshots, primary.cover)
        assertEquals(1, primary.remaining)
        assertEquals(0, albums.single { it.volume == sd.volume }.remaining)
        assertEquals(primary, matchingTreeAlbum(Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3APictures%2FScreenshots"), albums))
        assertEquals(sd.volume, matchingTreeAlbum(Uri.parse(
            "content://com.android.externalstorage.documents/tree/ABCD-1234%3APictures%2FScreenshots"), albums)?.volume)
        assertNull(matchingTreeAlbum(Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3APictures"), albums))
        assertNull(matchingTreeAlbum(Uri.parse(
            "content://other.provider/tree/primary%3APictures%2FScreenshots"), albums))
        assertNull(matchingTreeAlbum(Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3APictures%2FScreenshots"), emptyList()))
    }
    @Test fun subtreeSourceCardsIncludeVirtualParentsAndVolumeSpecificCounts() {
        val first = photo(1, "Pictures/Parent/Child/")
        val second = photo(2, "Pictures/Parent/Other/")
        val sd = first.copy(volume = "abcd-1234")
        val albums = sourceAlbums(listOf(first, second, sd), listOf(first, second, sd), true)
        val parent = albums.single { it.volume == first.volume && it.path == "Pictures/Parent/" }
        assertEquals(2, parent.remaining)
        assertEquals(first, parent.cover)
        assertEquals(1, albums.single { it.volume == sd.volume && it.path == parent.path }.remaining)
        assertEquals(parent, matchingTreeAlbum(Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3APictures%2FParent"), albums))
        assertFalse(sourceAlbums(listOf(first, second), listOf(first, second)).any { it.path == parent.path })
    }
    @Test fun pendingPresentationRejectsReusedUriAndFiltersExactDestination() {
        val media = photo(1)
        val row = queued(media, left)
        assertEquals(media, pendingPhoto(row, mapOf(row.photoUri to media)))
        assertNull(pendingPhoto(row, mapOf(row.photoUri to media.copy(name = "replacement.jpg"))))
        assertNull(pendingPhoto(row, emptyMap()))
        val failed = row.copy(operationState = "failed", errorMessage = "Retry review")
        assertEquals(row.selectionFingerprint(), failed.selectionFingerprint())
        assertNotEquals(row.decisionFingerprint(), failed.decisionFingerprint())
        assertNotEquals(row.selectionFingerprint(), row.copy(destinationPath = right).selectionFingerprint())
        assertNotEquals(row.selectionFingerprint(), row.copy(sourceVersion = "rebuilt-db").selectionFingerprint())
        val otherRow = queued(photo(2), right)
        val trash = queued(photo(3), null, "trash")
        assertEquals(listOf(row), ReviewFilter(destination = left).apply(listOf(row, otherRow, trash)))
        val archived = otherRow.copy(operationState = "quarantined")
        assertEquals(listOf(row, trash), ReviewFilter().apply(listOf(row, archived, trash)))
        assertEquals(listOf(archived), ReviewFilter(state = "quarantined").apply(listOf(row, archived, trash)))
    }
}
