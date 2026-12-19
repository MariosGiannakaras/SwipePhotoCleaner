package com.marios.swipephotocleaner.ui

import android.net.Uri
import com.marios.swipephotocleaner.core.SortScope
import com.marios.swipephotocleaner.core.SortRange
import com.marios.swipephotocleaner.core.MediaTypeFilter
import com.marios.swipephotocleaner.data.DecisionEvent
import com.marios.swipephotocleaner.data.decisionIdentity
import com.marios.swipephotocleaner.data.ComparisonCompletion
import com.marios.swipephotocleaner.data.ComparisonStageEvidence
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
    @Test fun rootBackRemainsAvailableWhenCompareIsReplacedByReadinessGate() {
        for (access in listOf(false, true)) {
            for (ready in listOf(false, true)) {
                assertFalse(rootBackEnabled("home", access, ready))
                assertEquals(!(access && ready), rootBackEnabled("compare", access, ready))
                for (route in listOf("sort", "editor", "settings", "review", "preview")) {
                    assertTrue(rootBackEnabled(route, access, ready))
                }
            }
        }
        // A storage fault after entering Compare returns ownership to the
        // root; recovering must return ownership to the nested stack.
        assertFalse(rootBackEnabled("compare", true, true))
        assertTrue(rootBackEnabled("compare", true, false))
        assertFalse(rootBackEnabled("compare", true, true))
        // Repair access controls must be determined even before a scan or
        // when there are no actionable rows; original access alone is insufficient.
        for (access in com.marios.swipephotocleaner.data.MediaAccess.entries) {
            for (original in listOf(false, true)) {
                val expected = when {
                    access != com.marios.swipephotocleaner.data.MediaAccess.FULL ->
                        DateRepairAccessRequirement.FULL_PHOTOS
                    !original -> DateRepairAccessRequirement.ORIGINAL
                    else -> null
                }
                assertEquals(expected, dateRepairAccessRequirement(access, original))
            }
        }
    }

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
        val group = listOf(photo(1), photo(2), photo(3))
        assertEquals(1, maxEligibleGroupMembers(group, group.map { setOf(it) }))
        assertEquals(2, maxEligibleGroupMembers(group, listOf(setOf(group[0], group[1]), setOf(group[2]))))
        assertEquals(0, maxEligibleGroupMembers(group, emptyList()))
        assertEquals("At most 0 eligible in one sorting mode · need 2", groupSortEligibilityLabel(0))
        assertEquals("At most 1 eligible in one sorting mode · need 2", groupSortEligibilityLabel(1))
        assertEquals("Up to 2 eligible in one sorting mode", groupSortEligibilityLabel(2))
        val expectedLabels = mapOf(
            ComparisonCompletion.COMPLETE to "Visual (0)",
            ComparisonCompletion.PARTIAL to "Visual (0) · Incomplete",
            ComparisonCompletion.FAILED to "Visual · Failed",
            ComparisonCompletion.NOT_APPLICABLE to "Visual · Not applicable",
            ComparisonCompletion.NOT_RUN to "Visual · Not scanned")
        assertEquals(ComparisonCompletion.entries.toSet(), expectedLabels.keys)
        expectedLabels.forEach { (state, expected) ->
            assertEquals(expected, comparisonCategoryLabel("Visual", ComparisonStageEvidence(state)))
        }
        assertEquals(0, maxEligibleGroupMembers(group, listOf(setOf(group[0].copy(name = "edited.jpg")))))
        assertFalse(sortGroupContextLost(null, null))
        assertFalse(sortGroupContextLost(null, "group"))
        assertFalse(sortGroupContextLost("group", "group"))
        assertTrue(sortGroupContextLost("group", null))
        assertTrue(sortGroupContextLost("group", "different"))
    }

    @Test fun sharedAliasUsesWholeDirectoryAndNotPairOrLeafIdentity() {
        val pair = com.marios.swipephotocleaner.data.FolderPair(leftPath = left, rightPath = right, name = "Legacy")
        val aliases = mapOf("pictures/left/" to "Shared")
        assertEquals("Shared / Right", pairDisplayName(pair, aliases))
        assertEquals("Right / Shared", pairDisplayName(pair.copy(leftPath = right, rightPath = "pictures/LEFT/"), aliases))
        assertEquals("Left", folderDisplayName("DCIM/Left/", aliases))
        assertEquals("Legacy", pair.name)
        val single = pair.copy(rightPath = "pictures/LEFT/", name = null)
        assertTrue(single.isSingleDestination())
        assertEquals(listOf(left), single.destinationPaths())
        assertEquals(left, single.destinationForSwipe(false))
        assertEquals(left, single.destinationForSwipe(true))
        assertEquals("Left", single.displayName())
        assertEquals("Shared", pairDisplayName(single, aliases))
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
        val archived = queued(photo(5), other).copy(operationState = "quarantined")
        val locked = queued(photo(6), left).copy(operationState = "in_flight")
        val all = entries + archived + locked
        val base = ReviewFilter()
        val groups = reviewDestinationGroups(all, base)
        assertEquals(5, groups.single { it.target == "all" }.count)
        assertEquals(4, groups.single { it.target == "folder" && it.destination == null }.count)
        val leftGroup = groups.single { it.destination == left }
        assertEquals(3, leftGroup.count)
        assertEquals(listOf(first, third, locked), leftGroup.applyTo(base).apply(all))
        val trashGroup = groups.single { it.target == "trash" }
        assertEquals(listOf(trash), trashGroup.applyTo(base).apply(all))
        val withOtherFilters = ReviewFilter(query = "1.jpg", size = "small", target = "trash")
        val filtered = reviewDestinationGroups(all, withOtherFilters)
        assertEquals(1, filtered.single { it.target == "all" }.count)
        assertEquals(0, filtered.single { it.target == "trash" }.count)
        assertEquals(withOtherFilters.copy(target = "folder", destination = left),
            filtered.single { it.destination == left }.applyTo(withOtherFilters))
        assertEquals(1, reviewDestinationGroups(all, ReviewFilter(state = "quarantined"))
            .single { it.destination == other }.count)
        val aliases = mapOf("pictures/left/" to "Personal label")
        val leftContext = ReviewQueueContext("Personal label", left)
        assertEquals(leftContext, reviewQueueContext(left, false, base, aliases))
        assertEquals(leftContext, reviewQueueContext(null, false, leftGroup.applyTo(base), aliases))
        assertEquals(ReviewQueueContext("Pending trash", null),
            reviewQueueContext(null, true, base, aliases))
        assertEquals(ReviewQueueContext("Pending trash", null),
            reviewQueueContext(null, false, trashGroup.applyTo(base), aliases))
        assertEquals(ReviewQueueContext("Pending moves", null),
            reviewQueueContext(null, false, base.copy(target = "folder"), aliases))
        assertEquals(ReviewQueueContext("All pending", null),
            reviewQueueContext(null, false, base, aliases))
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
    @Test fun previewReanchorsOnExactUriThenSurvivingNeighborAndSavedOrdinal() {
        val old = listOf("a", "b", "c", "d", "e")
        assertEquals(2, previewPageIndex(old, listOf("e", "a", "c", "b"), "c", 2))
        assertEquals(1, previewPageIndex(old, listOf("a", "e", "b"), "c", 2))
        assertEquals(2, previewPageIndex(old, listOf("a", "b", "c"), "e", 4))
        assertEquals(1, previewPageIndex(emptyList(), listOf("a", "b", "c"), "removed", 1))
        assertEquals(2, previewPageIndex(emptyList(), listOf("a", "b", "c"), "removed", 99))
        assertEquals(0, previewPageIndex(old, emptyList(), "c", 2))
        assertEquals(0, previewPageIndex(old, listOf("a"), "e", 4))
    }

    @Test fun previewCorrectionLabelsDistinguishExactTargetsAndRefuseNoOps() {
        val row = queued(photo(1), "Pictures/Work/Shared/")
        val aliases = mapOf("pictures/work/shared/" to "Personal label")
        assertEquals("Pending folder: Personal label · Pictures/Work/Shared/", previewPendingLabel(row, aliases))
        assertEquals("Queue folder: Shared · Pictures/Other/Shared/",
            previewCorrectionLabel("folder", "Pictures/Other/Shared/", aliases))
        assertEquals("Pending trash", previewPendingLabel(row.copy(target = "trash", destinationPath = null), aliases))
        assertNotNull(previewCorrectionIssue(row.copy(target = "trash", destinationPath = null), "trash", null))
        assertNotNull(previewCorrectionIssue(row, "folder", "pictures/WORK/shared"))
        assertNotNull(previewCorrectionIssue(row, "folder", row.originalPath))
        assertNull(previewCorrectionIssue(row, "folder", "Pictures/Other/Shared/"))
        assertNull(previewCorrectionIssue(row, "trash", null))
        assertNull(previewCorrectionIssue(row, "keep", null))
        assertEquals("Undo decision (restore any previous Keep)", previewCorrectionLabel("remove", null, aliases))
        assertEquals("Keep", previewCorrectionLabel("keep", null, aliases))
        assertNull(previewCorrectionIssue(row, "remove", null))
    }

    @Test fun scopeAccountingUsesOnePassAndPreservesExactClassificationPrecedence() {
        val photos = (1L..10_000L).map { photo(it) }
        val uris = photos.take(7).map { it.uri.toString() }
        val pending = listOf(queued(photos[0], left), queued(photos[1], left).copy(operationState = "in_flight"),
            queued(photos[2], left).copy(originalName = "replaced.jpg")).associateBy { it.photoUri }
        fun review(index: Int, action: String) = DecisionEvent(
            photoUri = uris[index], identity = photos[index].decisionIdentity(), action = action,
            expectedQueue = null, modeKey = "keep-trash", previousCaptureMs = null, previousId = null,
            previousVolume = null, expectedCaptureMs = null, expectedId = null, expectedVolume = null, createdAt = 1L)
        val reviews = listOf(review(0, "keep"), review(4, "keep"), review(5, "defer")).associateBy { it.photoUri }
        val reviewed = reviews.keys
        val processed = setOf(uris[0], uris[1], uris[3], uris[4], uris[5])
        var visits = 0
        val measured = Iterable { photos.asSequence().onEach { visits++ }.iterator() }
        assertEquals(SortScopeCounts(pending = 1, blocked = 2, processed = 1, kept = 1, deferred = 1),
            sortScopeCounts(measured, pending, reviewed, processed, reviews))
        assertEquals(photos.size, visits)
        // The same reviewed Keep is not a classification in a folder pair.
        assertEquals(SortScopeCounts(pending = 1, blocked = 2, processed = 2, deferred = 1),
            sortScopeCounts(photos, pending, setOf(uris[5]), processed, reviews))
    }

    @Test fun emptySortPresentationSeparatesMatchingWorkFromMissingSources() {
        val filtered = SortScope(folders = setOf("album"), range = SortRange.WEEK)
        fun status(size: Int, eligible: Int, counts: SortScopeCounts = SortScopeCounts(), group: Boolean = false) =
            sortEmptyPresentation(size, eligible, counts, filtered, group)
        assertEquals("No photos match these filters", status(0, 0).message)
        val moved = sortEmptyPresentation(0, 0, SortScopeCounts(), filtered, false, 3)
        assertEquals("No current photos remaining", moved.message)
        assertEquals("3 previously processed in this scope", moved.detail)
        assertEquals("No current photos in this group", status(0, 0, group = true).message)
        assertEquals(SortEmptyReason.CURSOR_END, status(3, 2).reason)
        assertNull(status(2, 2).detail)
        val deferredEnd = status(2, 1, SortScopeCounts(deferred = 1))
        assertEquals(SortEmptyReason.CURSOR_END, deferredEnd.reason)
        assertEquals("End of session · 1 unclassified", deferredEnd.message)
        assertEquals("1 deferred", deferredEnd.detail)
        assertEquals("1 pending · 1 kept · 1 deferred · 1 blocked",
            status(5, 1, SortScopeCounts(pending = 1, kept = 1, deferred = 1, blocked = 1)).detail)
        assertEquals(SortEmptyReason.WAITING_FOR_DECISION, status(3, 0, SortScopeCounts(pending = 2)).reason)
        val done = status(3, 0, SortScopeCounts(pending = 1, kept = 1, processed = 1))
        assertEquals("Sorting completed", done.message)
        assertEquals("1 pending · 1 kept · 1 processed", done.detail)
        assertTrue(done.review && done.revisit)
        val blocked = status(3, 0, SortScopeCounts(pending = 1, blocked = 1, deferred = 1))
        assertEquals("No eligible media remaining", blocked.message)
        assertEquals("1 pending · 1 deferred · 1 blocked", blocked.detail)
        assertTrue(blocked.review && blocked.revisit)
        assertTrue(status(1, 0, SortScopeCounts(processed = 1)).revisitProcessed)
        assertEquals("Group sorting completed", status(1, 0, SortScopeCounts(kept = 1), group = true).message)
        assertEquals(SortEmptyReason.NO_ALBUMS, sortEmptyPresentation(0, 0, SortScopeCounts(),
            filtered.copy(noAlbumsSelected = true), false).reason)
        assertEquals("No media match these filters", sortEmptyPresentation(0, 0, SortScopeCounts(),
            filtered.copy(mediaType = MediaTypeFilter.ALL), false).message)
    }

}
