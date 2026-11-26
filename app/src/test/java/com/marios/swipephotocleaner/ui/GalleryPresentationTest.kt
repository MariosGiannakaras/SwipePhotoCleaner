package com.marios.swipephotocleaner.ui

import android.net.Uri
import com.marios.swipephotocleaner.data.GalleryPhoto
import com.marios.swipephotocleaner.data.PendingDecision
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
        "external_primary", path, "$id.jpg", id, id, 100
    )
    private fun queued(photo: GalleryPhoto, path: String?, target: String = "folder") =
        PendingDecision(photo.uri.toString(), path, target, photo.path, photo.volume,
            photo.name, photo.captureMs, photo.modifiedMs, sourceSize = photo.size, queuedAt = photo.id)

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
        assertEquals(changed, covers(pending, gallery.map { if (it == newer) changed else it })[left])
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
        assertTrue(reviewQueue(entries, other, false).isEmpty())
    }
}
