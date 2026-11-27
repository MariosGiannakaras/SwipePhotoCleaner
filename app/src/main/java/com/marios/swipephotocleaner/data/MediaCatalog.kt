package com.marios.swipephotocleaner.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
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
    val generation: Long? = null
) {
    val chronologicalMs: Long get() = captureMs ?: modifiedMs ?: 0L
}

class MediaCatalog(private val context: Context) {
    suspend fun loadPhotos(): List<GalleryPhoto> = withContext(Dispatchers.IO) {
        val scanContext = currentCoroutineContext()
        scanContext.ensureActive()
        val result = mutableListOf<GalleryPhoto>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.GENERATION_MODIFIED
        )
        val cursor = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            MediaStore.MediaColumns.IS_TRASHED + " = 0 AND " + MediaStore.MediaColumns.IS_PENDING + " = 0",
            null,
            MediaStore.Images.Media.DATE_TAKEN + " DESC, " + MediaStore.Images.Media._ID + " DESC"
        ) ?: error("Gallery provider unavailable; photo access may have changed.")
        cursor.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val volumeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
            val folderCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val generationCol = cursor.getColumnIndex(MediaStore.MediaColumns.GENERATION_MODIFIED)
            while (true) {
                scanContext.ensureActive()
                if (!cursor.moveToNext()) break
                val id = cursor.getLong(idCol)
                val volume = cursor.getString(volumeCol) ?: continue
                val path = cursor.getString(folderCol) ?: continue
                val name = cursor.getString(nameCol) ?: continue
                val taken = if (cursor.isNull(takenCol)) null else cursor.getLong(takenCol).takeIf { it > 0L }
                val modified = if (cursor.isNull(modifiedCol)) null else cursor.getLong(modifiedCol) * 1000L
                result += GalleryPhoto(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volume), id),
                    volume = volume,
                    path = path,
                    name = name,
                    captureMs = taken,
                    modifiedMs = modified,
                    size = cursor.getLong(sizeCol),
                    generation = if (generationCol >= 0 && !cursor.isNull(generationCol))
                        cursor.getLong(generationCol).takeIf { it > 0L } else null
                )
            }
        }
        scanContext.ensureActive()
        result.sortedWith(compareByDescending<GalleryPhoto> { it.chronologicalMs }.thenByDescending { it.id }.thenByDescending { it.volume })
    }
}
