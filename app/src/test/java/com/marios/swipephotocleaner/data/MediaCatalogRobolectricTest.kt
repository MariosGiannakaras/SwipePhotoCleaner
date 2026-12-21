package com.marios.swipephotocleaner.data

import android.Manifest
import org.robolectric.Shadows.shadowOf
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.MediaKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Synthetic in-memory provider tests; these are not emulator/real MediaStore evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [StorageManagerPermissionShadow::class])
class MediaCatalogRobolectricTest {
    private val provider = FakeGalleryProvider()
    private var version = "synthetic-db-1"
    private fun catalog(context: android.content.Context) = MediaCatalog(context, { version },
        { setOf("external_primary", "0123-4567") })

    @Before fun register() {
        StorageManagerPermissionShadow.managerGranted = false
        ShadowContentResolver.registerProviderInternal("media", provider)
    }

    @Test fun indexedGalleryMembershipRejectsReplacementAcrossLargeGallery() {
        val photos = (1L..10_000L).map { id ->
            GalleryPhoto(id, Uri.parse("content://media/external_primary/images/media/$id"),
                "external_primary", "DCIM/Camera/", "$id.jpg", 1000L, 1000L, 100L,
                generation = 1L, databaseVersion = "version", addedGeneration = id)
        }
        val snapshot = com.marios.swipephotocleaner.ui.GallerySnapshot(1, photos)
        for (photo in photos.takeLast(2000)) {
            assertTrue(snapshot.contains(photo.copy()))
            assertFalse(snapshot.contains(photo.copy(generation = 2L)))
            assertFalse(snapshot.contains(photo.copy(databaseVersion = "replacement")))
        }
    }

    @Test fun storageSummarizesOneSnapshotWithoutDoubleCountingOrQueryingVideos() = runBlocking {
        val primary = GalleryPhoto(1, Uri.parse("content://media/external_primary/images/media/1"),
            "external_primary", "DCIM/Camera/", "photo.jpg", null, null, 100)
        val screenshot = primary.copy(id = 2, path = "Pictures/Screenshots/", name = "s.png", size = 20)
        val video = primary.copy(id = 3, kind = MediaKind.VIDEO, size = 30)
        val removable = primary.copy(id = 4, volume = "1234-5678", size = 900)
        val unknown = primary.copy(id = 5, size = 0, sizeKnown = false)
        val zero = primary.copy(id = 6, size = 0, sizeKnown = true)
        val usage = StorageUsageReader(RuntimeEnvironment.getApplication())
            .read(listOf(primary, screenshot, video, removable, unknown, zero))
        assertEquals(MediaUsage(4, 1000, 1), usage.all.images)
        assertEquals(MediaUsage(3, 100, 1), usage.primary.images)
        assertEquals(MediaUsage(1, 20), usage.primary.screenshots)
        assertEquals(MediaUsage(1, 30), usage.primary.videos)
    }

    @Test fun sortingUsesActualCaptureOrModificationTimeAndStableIdTieBreaker() = runBlocking {
        provider.photos = listOf(
            photo(1L, null, 1730000000L),
            photo(2L, 1730000001000L, 1720000000L),
            photo(3L, 1730000001000L, 1720000000L),
            photo(4L, 0L, 1740000000L),
            photo(5L, -1L, Long.MAX_VALUE) + (MediaStore.MediaColumns.DATE_ADDED to Long.MAX_VALUE),
            photo(6L, null, 0L),
            photo(7L, null, -1L)
        )
        val photos = catalog(RuntimeEnvironment.getApplication()).loadPhotos()
        assertEquals(listOf(4L, 3L, 2L, 1L, 7L, 6L, 5L), photos.map { it.id })
        assertTrue(photos.takeLast(3).all { it.chronologicalMs == 0L && it.modifiedMs == null && it.addedMs == null })
        assertEquals(1740000000000L, photos.first().chronologicalMs)
        assertEquals("external_primary", photos.first().volume)
        assertEquals("DCIM/Camera/", photos.first().path)
        assertTrue(provider.lastSelection.orEmpty().contains("is_trashed"))
    }

    @Test fun multipleVolumesRetainIndividualMediaStoreUris() = runBlocking {
        provider.photos = listOf(
            photo(13L, 1700000000000L, 1700000000L, "external_primary"),
            photo(15L, 1700000000100L, 1700000000L, "0123-4567")
        )
        val photos = catalog(RuntimeEnvironment.getApplication()).loadPhotos()
        assertEquals(2, photos.size)
        assertEquals("content://media/0123-4567/images/media/15", photos[0].uri.toString())
        assertEquals("content://media/external_primary/images/media/13", photos[1].uri.toString())
        val valid = photo(13L, 1700000000000L, 1700000000L)
        val invalidRows = listOf(
            valid + (MediaStore.MediaColumns._ID to null),
            valid + (MediaStore.MediaColumns._ID to -1L),
            valid + (MediaStore.MediaColumns.VOLUME_NAME to null),
            valid + (MediaStore.MediaColumns.VOLUME_NAME to ""),
            valid + (MediaStore.MediaColumns.VOLUME_NAME to "newly-mounted"),
            valid, // identical duplicate
            valid + (MediaStore.MediaColumns.DISPLAY_NAME to "contradictory.jpg"),
            valid + (MediaStore.MediaColumns.RELATIVE_PATH to null),
            valid + (MediaStore.MediaColumns.DISPLAY_NAME to null)
        )
        val reader = catalog(RuntimeEnvironment.getApplication())
        for (invalid in invalidRows) {
            provider.photos = listOf(valid, invalid)
            provider.videos = listOf(valid, invalid)
            assertTrue(runCatching { reader.loadPhotos() }.exceptionOrNull() is IllegalStateException)
            assertTrue(provider.cursorClosed)
            assertTrue(runCatching { reader.loadVideos() }.exceptionOrNull() is IllegalStateException)
            assertTrue(provider.cursorClosed)
        }
        // A malformed display row must not hide an earlier duplicate identity.
        provider.photos = listOf(valid + (MediaStore.MediaColumns.DISPLAY_NAME to null), valid)
        provider.videos = listOf(valid + (MediaStore.MediaColumns.RELATIVE_PATH to null), valid)
        assertTrue(runCatching { reader.loadPhotos() }.exceptionOrNull() is IllegalStateException)
        assertTrue(provider.cursorClosed)
        assertTrue(runCatching { reader.loadVideos() }.exceptionOrNull() is IllegalStateException)
        assertTrue(provider.cursorClosed)
        // The same numeric ID on different volumes or in separate kind
        // collections remains legitimate and is not deduplicated.
        val removable = valid + (MediaStore.MediaColumns.VOLUME_NAME to "0123-4567")
        provider.photos = listOf(valid, removable)
        provider.videos = listOf(valid, removable)
        assertEquals(2, reader.loadPhotos().map { it.uri }.toSet().size)
        assertEquals(2, reader.loadVideos().map { it.uri }.toSet().size)
        provider.photos = listOf(valid)
        provider.videos = listOf(valid)
        assertEquals(13L, reader.loadPhotos().single().id)
        assertEquals(13L, reader.loadVideos().single().id)
    }

    @Test fun tiedVolumeRowsHaveStableOrderIndependentOfProviderOrder() = runBlocking {
        val primary = photo(7L, 1700000000000L, 1700000000L, "external_primary")
        val removable = photo(7L, 1700000000000L, 1700000000L, "0123-4567")
        val catalog = catalog(RuntimeEnvironment.getApplication())
        provider.photos = listOf(removable, primary)
        val first = catalog.loadPhotos().map { it.uri }
        provider.photos = listOf(primary, removable)
        assertEquals(first, catalog.loadPhotos().map { it.uri })
        assertEquals(listOf(
            "content://media/external_primary/images/media/7",
            "content://media/0123-4567/images/media/7"
        ), first.map { it.toString() })
    }

    @Test fun largeSyntheticCatalogRetainsAllIdentitiesAndOrder() = runBlocking {
        provider.photos = (1L..20_000L).map { id ->
            photo(id, 1700000000000L, 1700000000L)
        }
        val photos = catalog(RuntimeEnvironment.getApplication()).loadPhotos()
        assertEquals(20_000, photos.size)
        assertEquals((20_000L downTo 1L).toList(), photos.map { it.id })
        assertEquals(20_000, photos.map { it.uri }.toSet().size)
        assertTrue(provider.cursorClosed)
    }

    @Test fun cancelledScanClosesCursorWithoutReadingRemainingRows() = runBlocking {
        provider.photos = (1L..1_000L).map { photo(it, null, 1700000000L) }
        val scan = async(start = CoroutineStart.LAZY) {
            catalog(RuntimeEnvironment.getApplication()).loadPhotos()
        }
        provider.onRow = { position -> if (position == 99) scan.cancel() }
        scan.start()
        scan.join()
        assertTrue(scan.isCancelled)
        assertEquals(100, provider.rowsVisited)
        assertTrue(provider.cursorClosed)
    }

    @Test fun exactRevalidationRejectsChangedGenerationAndUnknownSizeDespiteSameNumericValue() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        val original = photo(77L, 1700000000000L, 1700000000L) + mapOf(
            MediaStore.MediaColumns.SIZE to 0L,
            MediaStore.MediaColumns.DATE_ADDED to 1700000000L,
            MediaStore.MediaColumns.GENERATION_MODIFIED to 9L,
            MediaStore.MediaColumns.GENERATION_ADDED to 2L,
            MediaStore.MediaColumns.IS_TRASHED to 0L,
            MediaStore.MediaColumns.IS_PENDING to 0L
        )
        provider.photos = listOf(original)
        val catalog = catalog(context)
        val snapshot = catalog.loadPhotos().single()
        assertTrue(snapshot.sizeKnown)
        assertEquals(1700000000000L, snapshot.addedMs)
        assertTrue(catalog.matchesCurrent(snapshot))
        provider.photos = listOf(original + (MediaStore.MediaColumns.DATE_ADDED to 1700000001L))
        assertFalse(catalog.matchesCurrent(snapshot))
        provider.photos = listOf(original, original)
        assertFalse(catalog.matchesCurrent(snapshot))
        assertTrue(provider.cursorClosed)
        provider.photos = listOf(original)
        // The metadata must describe the URI actually requested even if a
        // synthetic provider ignores the path and returns a matching row.
        assertFalse(catalog.matchesCurrent(snapshot.copy(uri = Uri.parse("content://media/external_primary/images/media/78"))))
        assertFalse(catalog.matchesCurrent(snapshot.copy(uri = Uri.parse("content://media/0123-4567/images/media/77"))))
        assertFalse(catalog.matchesCurrent(snapshot.copy(uri = Uri.parse("content://media/external_primary/images/media/77?extra=1"))))
        val zeroId = original + (MediaStore.MediaColumns._ID to 0L)
        provider.photos = listOf(zeroId)
        val zeroSnapshot = catalog.loadPhotos().single()
        assertTrue(catalog.matchesCurrent(zeroSnapshot))
        provider.photos = listOf(zeroId + (MediaStore.MediaColumns._ID to null))
        assertFalse(catalog.matchesCurrent(zeroSnapshot))
        provider.photos = listOf(original + (MediaStore.MediaColumns.SIZE to null))
        assertFalse(catalog.matchesCurrent(snapshot))
        provider.photos = listOf(original + (MediaStore.MediaColumns.GENERATION_MODIFIED to 10L))
        assertFalse(catalog.matchesCurrent(snapshot))
        provider.photos = listOf(original + (MediaStore.MediaColumns.DISPLAY_NAME to "renamed.jpg"))
        assertFalse(catalog.matchesCurrent(snapshot))
        provider.photos = listOf(original)
        assertTrue(catalog.matchesCurrent(snapshot))
        version = "synthetic-db-2"
        assertFalse(catalog.matchesCurrent(snapshot))
        version = "synthetic-db-1"
        provider.photos = listOf(original + (MediaStore.MediaColumns.GENERATION_ADDED to 3L))
        assertFalse(catalog.matchesCurrent(snapshot))
    }

    @Test fun emptyButAccessibleGalleryIsNotAnError() = runBlocking {
        // All combinations of broad and scoped permission states: neither
        // a manager grant nor selected-only access alone grants full access.
        for (full in listOf(false, true)) for (selected in listOf(false, true))
            for (manager in listOf(false, true)) {
                val expected = when {
                    full -> MediaAccess.FULL
                    selected && !manager -> MediaAccess.LIMITED
                    else -> MediaAccess.DENIED
                }
                assertEquals(expected, scopedMediaAccess(full, selected, manager))
            }
        provider.photos = emptyList()
        val context = RuntimeEnvironment.getApplication()
        val reader = catalog(context)
        assertTrue(reader.loadPhotos().isEmpty())

        // Exercise the real scoped policy and collection fence with both
        // synthetic special-grant states, not only the pure truth table.
        val app = shadowOf(context)
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        assertEquals(MediaAccess.LIMITED, mediaReadAccess(context, MediaKind.PHOTO))
        StorageManagerPermissionShadow.managerGranted = true
        try {
            assertTrue(android.os.Environment.isExternalStorageManager())
            assertEquals(MediaAccess.DENIED, mediaReadAccess(context, MediaKind.PHOTO))
            assertEquals(MediaAccess.DENIED, mediaReadAccess(context, MediaKind.VIDEO))
            assertTrue(runCatching { reader.loadPhotos() }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { reader.loadVideos() }.exceptionOrNull() is IllegalStateException)
            app.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
            assertEquals(MediaAccess.FULL, mediaReadAccess(context, MediaKind.PHOTO))
            assertEquals(MediaAccess.DENIED, mediaReadAccess(context, MediaKind.VIDEO))
            assertTrue(reader.loadPhotos().isEmpty())
            assertTrue(runCatching { reader.loadVideos() }.exceptionOrNull() is IllegalStateException)
        } finally {
            StorageManagerPermissionShadow.managerGranted = false
        }
    }

    @Test fun nullProviderCursorMustNotSilentlyClearGallery() = runBlocking {
        provider.returnNull = true
        try {
            catalog(RuntimeEnvironment.getApplication()).loadPhotos()
            fail("A null provider cursor must throw")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("provider unavailable"))
        }
    }

    @Test fun photoAndVideoCatalogsKeepSeparateUrisAndStableMixedChronology() = runBlocking {
        provider.photos = listOf(photo(11L, 1700000000000L, 1700000000L))
        provider.videos = listOf(photo(12L, 1710000000000L, 1710000000L) + mapOf(
            MediaStore.MediaColumns.DISPLAY_NAME to "synthetic.mp4",
            MediaStore.Video.Media.DURATION to 2500L
        ))
        val catalog = catalog(RuntimeEnvironment.getApplication())
        val video = catalog.loadVideos().single()
        val image = catalog.loadPhotos().single()
        assertEquals(MediaKind.VIDEO, video.kind)
        assertEquals(2500L, video.durationMs)
        assertEquals("content://media/external_primary/video/media/12", video.uri.toString())
        assertEquals(MediaKind.PHOTO, image.kind)
        assertNull(image.durationMs)
        assertEquals(listOf(video, image), sortGallery(listOf(image, video)))
        // Separate queries may race a type conversion. An overlapping
        // volume/id must withdraw the combined snapshot, not make pending
        // rows appear missing. Different volumes with the same ID are valid.
        fun merged(images: List<GalleryPhoto>, videos: List<GalleryPhoto>,
            photoFailed: Boolean = false, videoFailed: Boolean = false) =
            com.marios.swipephotocleaner.ui.mergeGallerySnapshot(7, 9L, images, videos,
                MediaAccess.FULL, MediaAccess.FULL, photoFailed, videoFailed)
        val ordinary = merged(listOf(image), listOf(video))
        assertEquals(listOf(video, image), ordinary.photos)
        assertFalse(ordinary.failed)
        val conflicting = video.copy(id = image.id,
            uri = Uri.parse("content://media/external_primary/video/media/${image.id}"))
        val conflict = merged(listOf(image), listOf(conflicting))
        assertTrue(conflict.failed)
        assertTrue(conflict.photoFailed)
        assertTrue(conflict.videoFailed)
        assertTrue(conflict.photos.isEmpty())
        assertFalse(conflict.contains(image))
        assertEquals(7, conflict.permissionRevision)
        assertEquals(9L, conflict.batchRevision)
        val pending = PendingDecision(image.uri.toString(), null, "trash", image.path,
            image.volume, image.name, image.captureMs, image.modifiedMs)
        assertEquals(com.marios.swipephotocleaner.ui.ReviewAvailability.UNCHECKED,
            com.marios.swipephotocleaner.ui.reviewAvailability(pending, MediaAccess.FULL,
                true, conflict.photoFailed, conflict.contains(image)))
        val removable = conflicting.copy(volume = "0123-4567",
            uri = Uri.parse("content://media/0123-4567/video/media/${image.id}"))
        assertEquals(2, merged(listOf(image), listOf(removable)).photos.size)
        val partial = merged(emptyList(), listOf(video), photoFailed = true)
        assertFalse(partial.failed)
        assertTrue(partial.photoFailed)
        assertFalse(partial.videoFailed)
        assertEquals(listOf(video), partial.photos)
        assertEquals(ordinary, merged(listOf(image), listOf(video)))
        assertEquals(MediaKind.VIDEO, mediaKindForUri(video.uri))
        assertEquals(MediaKind.PHOTO, mediaKindForUri(image.uri))
        assertNull(mediaKindForUri(Uri.parse("content://media/external_primary/file/12")))
        assertNull(mediaKindForUri(Uri.parse("content://other/external_primary/video/media/12")))
        for (suffix in listOf("?extra=1", "#fragment", "/")) {
            assertNull(mediaKindForUri(Uri.parse(video.uri.toString() + suffix)))
            assertNull(mediaKindForUri(Uri.parse(image.uri.toString() + suffix)))
        }
        assertNull(mediaKindForUri(Uri.parse("content://media/external_primary/video/media/012")))
        assertNull(mediaKindForUri(Uri.parse("content://media/external_primary/images/media/%31%31")))
        assertEquals(MediaKind.PHOTO, mediaKindForUri(Uri.parse("content://media/0123-4567/images/media/0")))
    }

    private fun photo(id: Long, captured: Long?, modified: Long?, volume: String = "external_primary") =
        mapOf<String, Any?>(
            MediaStore.Images.Media._ID to id,
            MediaStore.MediaColumns.VOLUME_NAME to volume,
            MediaStore.MediaColumns.RELATIVE_PATH to "DCIM/Camera/",
            MediaStore.MediaColumns.DISPLAY_NAME to "synthetic_$id.jpg",
            MediaStore.Images.Media.DATE_TAKEN to captured,
            MediaStore.MediaColumns.DATE_MODIFIED to modified,
            MediaStore.MediaColumns.SIZE to 100L
        )

    private class FakeGalleryProvider : ContentProvider() {
        var photos: List<Map<String, Any?>> = emptyList()
        var videos: List<Map<String, Any?>> = emptyList()
        var returnNull = false
        var lastSelection: String? = null
        var cursorClosed = false
        var rowsVisited = 0
        var onRow: ((Int) -> Unit)? = null

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
        ): Int = 0
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor? {
            lastSelection = selection
            if (returnNull) return null
            val columns = projection ?: return null
            cursorClosed = false
            rowsVisited = 0
            return object : MatrixCursor(columns) {
                override fun onMove(oldPosition: Int, newPosition: Int): Boolean {
                    rowsVisited++
                    onRow?.invoke(newPosition)
                    return super.onMove(oldPosition, newPosition)
                }

                override fun close() {
                    cursorClosed = true
                    super.close()
                }
            }.apply {
                (if ("video" in uri.pathSegments) videos else photos).forEach { photo -> addRow(columns.map { photo[it] }.toTypedArray()) }
            }
        }
    }
}
