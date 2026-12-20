package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.effectiveGalleryDate
import com.marios.swipephotocleaner.core.mediaStoreSecondsToMillis
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class GalleryPhoto(
    val id: Long,
    val uri: Uri,
    val volume: String,
    val path: String,
    val name: String,
    val captureMs: Long?,
    val modifiedMs: Long?,
    val size: Long,
    val generation: Long? = null,
    val kind: MediaKind = MediaKind.PHOTO,
    val durationMs: Long? = null,
    val sizeKnown: Boolean = size > 0,
    val addedMs: Long? = null,
    val databaseVersion: String? = null,
    val addedGeneration: Long? = null
) {
    val chronologicalMs: Long get() = effectiveGalleryDate(captureMs, modifiedMs) ?: 0L
}

enum class MediaAccess { FULL, LIMITED, DENIED }

fun mediaReadAccess(context: Context, kind: MediaKind): MediaAccess {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val permission = when {
        Build.VERSION.SDK_INT < 33 -> Manifest.permission.READ_EXTERNAL_STORAGE
        kind == MediaKind.VIDEO -> Manifest.permission.READ_MEDIA_VIDEO
        else -> Manifest.permission.READ_MEDIA_IMAGES
    }
    return when {
        granted(permission) -> MediaAccess.FULL
        // A manager grant can make MediaStore ignore the selected-photo subset.
        // Do not expose a broader gallery when the user has not granted full
        // access to this media kind. Disabling the optional grant restores the
        // ordinary selected-only behavior.
        android.os.Environment.isExternalStorageManager() -> MediaAccess.DENIED
        Build.VERSION.SDK_INT >= 34 &&
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.LIMITED
        else -> MediaAccess.DENIED
    }
}

/** Only canonical per-volume MediaStore image/video row URIs are actionable. */
fun mediaKindForUri(uri: Uri): MediaKind? {
    val segments = uri.pathSegments
    if (uri.scheme != "content" || uri.authority != "media" || segments.size != 4 ||
        segments[0].isBlank() || segments[2] != "media") return null
    val id = segments[3].toLongOrNull()?.takeIf { it >= 0L } ?: return null
    val kind = when (segments[1]) {
        "images" -> MediaKind.PHOTO
        "video" -> MediaKind.VIDEO
        else -> return null
    }
    // Decoded pathSegments alone accept aliases, query/fragment and encoded
    // alternatives. The exact URI is also a durable decision/journal key.
    return kind.takeIf { uri == ContentUris.withAppendedId(mediaCollection(it, segments[0]), id) }
}

internal fun mediaCollection(kind: MediaKind, volume: String): Uri =
    if (kind == MediaKind.VIDEO) MediaStore.Video.Media.getContentUri(volume)
    else MediaStore.Images.Media.getContentUri(volume)

fun GalleryPhoto.sortKey(order: com.marios.swipephotocleaner.core.SortOrder) =
    com.marios.swipephotocleaner.core.SortKey(order.value(chronologicalMs, size), id, volume)

internal fun sortGallery(items: List<GalleryPhoto>): List<GalleryPhoto> =
    items.sortedWith(compareByDescending<GalleryPhoto> { it.chronologicalMs }
        .thenByDescending { it.id }.thenByDescending { it.volume })

/** Generation numbers are only comparable within one MediaStore database version. */
internal fun mediaDatabaseVersion(context: Context, volume: String): String? =
    runCatching { MediaStore.getVersion(context, volume).takeIf { it.isNotBlank() } }.getOrNull()

class MediaCatalog(private val context: Context,
                   private val versionFor: (String) -> String? = { mediaDatabaseVersion(context, it) },
                   private val volumesFor: () -> Set<String> = { MediaStore.getExternalVolumeNames(context) }) {
    suspend fun loadPhotos(): List<GalleryPhoto> = load(MediaKind.PHOTO)
    suspend fun loadVideos(): List<GalleryPhoto> = load(MediaKind.VIDEO)

    /** Fresh provider metadata for the exact selected URI, not merely a cached catalog row. */
    suspend fun matchesCurrent(photo: GalleryPhoto): Boolean = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (!photo.hasDecisionIdentity() || mediaReadAccess(context, photo.kind) == MediaAccess.DENIED ||
            photo.id < 0 || photo.volume.isBlank() || mediaKindForUri(photo.uri) != photo.kind ||
            photo.uri != ContentUris.withAppendedId(mediaCollection(photo.kind, photo.volume), photo.id) ||
            versionFor(photo.volume) != photo.databaseVersion) return@withContext false
        val fields = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.IS_TRASHED, MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.GENERATION_ADDED, MediaStore.MediaColumns.DATE_ADDED) +
            if (photo.kind == MediaKind.VIDEO) arrayOf(MediaStore.Video.Media.DURATION) else emptyArray()
        context.contentResolver.query(photo.uri, fields, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use false
            fun value(column: Int) = if (cursor.isNull(column)) null else cursor.getLong(column)
            !cursor.isNull(0) && cursor.getLong(0) == photo.id && cursor.getString(1) == photo.volume &&
                cursor.getString(2) == photo.path && cursor.getString(3) == photo.name &&
                value(4)?.takeIf { it > 0L } == photo.captureMs &&
                mediaStoreSecondsToMillis(value(5)) == photo.modifiedMs &&
                cursor.getLong(6) == photo.size &&
                (value(6)?.let { it >= 0L } == true) == photo.sizeKnown &&
                value(7)?.takeIf { it > 0L } == photo.generation &&
                value(8) == 0L && value(9) == 0L &&
                value(10)?.takeIf { it > 0L } == photo.addedGeneration &&
                mediaStoreSecondsToMillis(value(11)) == photo.addedMs &&
                (photo.kind != MediaKind.VIDEO || value(12)?.takeIf { it > 0L } == photo.durationMs) &&
                !cursor.moveToNext() && versionFor(photo.volume) == photo.databaseVersion
        } ?: false
    }

    private suspend fun load(kind: MediaKind): List<GalleryPhoto> = withContext(Dispatchers.IO) {
        val scanContext = currentCoroutineContext()
        scanContext.ensureActive()
        check(!android.os.Environment.isExternalStorageManager() ||
            mediaReadAccess(context, kind) == MediaAccess.FULL) {
            "Turn off All files access to use selected-only gallery access."
        }
        val result = mutableListOf<GalleryPhoto>()
        val seenUris = HashSet<Uri>()
        val versions = volumesFor().associateWith(versionFor)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.GENERATION_ADDED
        ) + if (kind == MediaKind.VIDEO) arrayOf(MediaStore.Video.Media.DURATION) else emptyArray()
        val cursor = context.contentResolver.query(
            mediaCollection(kind, MediaStore.VOLUME_EXTERNAL),
            projection,
            MediaStore.MediaColumns.IS_TRASHED + " = 0 AND " + MediaStore.MediaColumns.IS_PENDING + " = 0",
            null,
            MediaStore.Images.Media.DATE_TAKEN + " DESC, " + MediaStore.Images.Media._ID + " DESC"
        ) ?: error("Gallery provider unavailable; ${if (kind == MediaKind.VIDEO) "video" else "photo"} access may have changed.")
        cursor.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val volumeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
            val folderCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val generationCol = cursor.getColumnIndex(MediaStore.MediaColumns.GENERATION_MODIFIED)
            val durationCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
            val addedCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
            val addedGenerationCol = cursor.getColumnIndex(MediaStore.MediaColumns.GENERATION_ADDED)
            while (true) {
                scanContext.ensureActive()
                if (!cursor.moveToNext()) break
                // A missing ID can otherwise become numeric zero. A volume
                // appearing after the initial inventory has no verified scan
                // incarnation. Fail the collection rather than publish an
                // authoritative partial snapshot (including missing decisions).
                check(!cursor.isNull(idCol)) { "Gallery row has no media ID; refresh." }
                val id = cursor.getLong(idCol)
                val volume = cursor.getString(volumeCol)
                check(id >= 0 && !volume.isNullOrBlank() && volume in versions) {
                    "Gallery row has an invalid media identity; refresh."
                }
                val uri = ContentUris.withAppendedId(mediaCollection(kind, volume), id)
                // A repeated canonical row is an incoherent collection, even
                // if its metadata matches or one row lacks display metadata.
                // Do not publish duplicate keys or a partial authoritative view.
                check(seenUris.add(uri)) { "Gallery returned a duplicate media identity; refresh." }
                val version = versions[volume]
                val path = cursor.getString(folderCol) ?: continue
                val name = cursor.getString(nameCol) ?: continue
                val taken = if (cursor.isNull(takenCol)) null else cursor.getLong(takenCol).takeIf { it > 0L }
                val modified = mediaStoreSecondsToMillis(if (cursor.isNull(modifiedCol)) null else cursor.getLong(modifiedCol))
                result += GalleryPhoto(
                    id = id,
                    uri = uri,
                    volume = volume,
                    path = path,
                    name = name,
                    captureMs = taken,
                    modifiedMs = modified,
                    size = cursor.getLong(sizeCol),
                    generation = if (generationCol >= 0 && !cursor.isNull(generationCol))
                        cursor.getLong(generationCol).takeIf { it > 0L } else null,
                    kind = kind,
                    durationMs = if (durationCol >= 0 && !cursor.isNull(durationCol))
                        cursor.getLong(durationCol).takeIf { it > 0L } else null,
                    sizeKnown = !cursor.isNull(sizeCol) && cursor.getLong(sizeCol) >= 0L,
                    addedMs = if (addedCol >= 0 && !cursor.isNull(addedCol))
                        mediaStoreSecondsToMillis(cursor.getLong(addedCol)) else null,
                    databaseVersion = version,
                    addedGeneration = if (addedGenerationCol >= 0 && !cursor.isNull(addedGenerationCol))
                        cursor.getLong(addedGenerationCol).takeIf { it > 0L } else null
                )
            }
        }
        scanContext.ensureActive()
        val changed = versions.filter { (volume, version) -> versionFor(volume) != version }.keys
        if (changed.isNotEmpty()) error("MediaStore database changed during gallery scan; refresh.")
        check(!android.os.Environment.isExternalStorageManager() ||
            mediaReadAccess(context, kind) == MediaAccess.FULL) {
            "Turn off All files access to use selected-only gallery access."
        }
        sortGallery(result)
    }
}
