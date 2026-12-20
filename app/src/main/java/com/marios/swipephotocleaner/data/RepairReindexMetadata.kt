package com.marios.swipephotocleaner.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.RepairFileEvidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Exact reviewed publication and scanner-controlled row fields.
 * In-memory observation, not consent or persisted recovery evidence.
 * Missing owner, unpublished/trashed/expiring item or query failure refuses.
 * Capture date and generation are independently checked by RepairEvidenceReader. */
internal data class RepairReindexMetadata(val uri: String, val values: Map<String, String?>) {
    fun valid(): Boolean = values.keys == columns.toSet() &&
        !values[MediaStore.MediaColumns.OWNER_PACKAGE_NAME].isNullOrBlank() &&
        values[MediaStore.MediaColumns.IS_PENDING] == "0" &&
        values[MediaStore.MediaColumns.IS_TRASHED] == "0" &&
        values[MediaStore.MediaColumns.IS_FAVORITE] in setOf("0", "1") &&
        values[MediaStore.MediaColumns.DATE_EXPIRES] == null

    fun matchesFile(file: RepairFileEvidence): Boolean =
        valid() && uri == file.uri &&
            values[MediaStore.MediaColumns.DISPLAY_NAME] == file.name &&
            values[MediaStore.MediaColumns.RELATIVE_PATH] == file.folder &&
            values[MediaStore.MediaColumns.MIME_TYPE] == file.mime &&
            values[MediaStore.MediaColumns.SIZE]?.toLongOrNull() == file.size &&
            values[MediaStore.MediaColumns.DATE_ADDED]?.toLongOrNull() == file.addedMs / 1000L &&
            values[MediaStore.MediaColumns.DATE_MODIFIED]?.toLongOrNull() == file.modifiedMs / 1000L

    /** Only the reviewed filename and its provider-derived title may change.
     * Owner/publication and all other observed columns must remain exact. */
    fun matchesRename(after: RepairReindexMetadata, oldName: String, newName: String): Boolean {
        val name = MediaStore.MediaColumns.DISPLAY_NAME
        val title = MediaStore.MediaColumns.TITLE
        if (!valid() || !after.valid() || uri != after.uri || oldName == newName ||
            values[name] != oldName || after.values[name] != newName) return false
        val oldTitle = values[title]
        val newTitle = after.values[title]
        return (newTitle == oldTitle || (oldTitle == oldName.substringBeforeLast('.') &&
            newTitle == newName.substringBeforeLast('.'))) &&
            values - setOf(name, title) == after.values - setOf(name, title)
    }

    companion object {
        private val columns = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.IS_FAVORITE, MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.ORIENTATION, MediaStore.MediaColumns.TITLE,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_MODIFIED)

        /** Read exactly the bounded protected row set, independently of selection/grant. */
        suspend fun readFiles(context: Context, files: Map<String, RepairFileEvidence>): Map<String, RepairReindexMetadata>? {
            if (files.size > 128) return null
            val result = linkedMapOf<String, RepairReindexMetadata>()
            for ((key, file) in files) {
                if (key != file.uri) return null
                val metadata = read(context, Uri.parse(key)) ?: return null
                if (!metadata.matchesFile(file)) return null
                result[key] = metadata
            }
            return result.toMap()
        }

        suspend fun stillExact(context: Context, expected: Map<String, RepairReindexMetadata>): Boolean {
            if (expected.size > 128) return false
            for ((key, metadata) in expected) {
                if (key != metadata.uri || !metadata.valid() || read(context, Uri.parse(key)) != metadata)
                    return false
            }
            return true
        }

        suspend fun read(context: Context, uri: Uri): RepairReindexMetadata? = withContext(Dispatchers.IO) {
            // A special manager grant must not silently restore a repair
            // metadata read after scoped access was revoked.
            if (android.os.Environment.isExternalStorageManager() &&
                mediaReadAccess(context, com.marios.swipephotocleaner.core.MediaKind.PHOTO) != MediaAccess.FULL)
                return@withContext null
            try {
                context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val values = columns.mapIndexed { index, name ->
                        name to if (cursor.isNull(index)) null else cursor.getString(index)
                    }.toMap()
                    if (cursor.moveToNext()) return@use null
                    RepairReindexMetadata(uri.toString(), values).takeIf { it.valid() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
}
