package com.marios.swipephotocleaner.m06fixture

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import java.io.File
import java.security.MessageDigest
import java.security.DigestInputStream
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

/**
 * Separate-UID disposable CI-only package. Creates ONLY synthetic JPEG/MP4 fixtures,
 * so the real app must obtain Android consent for third-party-owned media.
 * This provider is NOT included in the SwipePhotoCleaner release application.
 */
class SyntheticMediaFixtureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val resolver = requireNotNull(context).contentResolver
        return when (method) {
            "create" -> {
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME,
                            "m06_foreign_${System.nanoTime()}.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH,
                            "Pictures/SwipePhotoCleanerM06Foreign/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                )) { "Fixture app cannot create synthetic JPEG" }
                try {
                    val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.GREEN)
                        resolver.openOutputStream(uri, "w")!!.use { output ->
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
                        }
                    } finally {
                        bitmap.recycle()
                    }
                    check(resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null) == 1)
                    Bundle().apply { putString("uri", uri.toString()) }
                } catch (failure: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw failure
                }
            }
            "createOriginalDuplicate" -> {
                // Only two deterministic synthetic metadata variants are
                // accepted. No caller-supplied location or real photo bytes.
                require(arg == "a" || arg == "b")
                val temporary = File.createTempFile("spc-original-", ".jpg", requireNotNull(context).cacheDir)
                val bytes = try {
                    val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.MAGENTA)
                        temporary.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                    } finally { bitmap.recycle() }
                    ExifInterface(temporary.absolutePath).apply {
                        setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                        setAttribute(ExifInterface.TAG_GPS_LATITUDE, if (arg == "a") "1/1,0/1,0/1" else "2/1,0/1,0/1")
                        setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
                        setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "3/1,0/1,0/1")
                        saveAttributes()
                    }
                    temporary.readBytes()
                } finally { temporary.delete() }
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "spc_original_${System.nanoTime()}.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SwipePhotoCleanerExactOriginal/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                try {
                    requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
                    check(resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null) == 1)
                    Bundle().apply {
                        putString("uri", uri.toString())
                        putLong("size", bytes.size.toLong())
                        putString("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
                    }
                } catch (failure: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw failure
                }
            }
            "createViewport" -> {
                // Three fixed synthetic shapes, same bytes for both app builds.
                // Corner marks independently distinguish fit from a zoomed crop.
                val (width, height) = when (arg) {
                    "portrait" -> 400 to 600
                    "landscape" -> 600 to 400
                    "square" -> 400 to 400
                    else -> throw IllegalArgumentException("Unknown viewport fixture shape")
                }
                val path = "Pictures/SPCViewport_$arg/"
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val bytes = try {
                    bitmap.eraseColor(Color.rgb(228, 24, 183))
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { isAntiAlias = false }
                    fun mark(color: Int, x: Float, y: Float) {
                        paint.color = color
                        canvas.drawRect(x * width, y * height,
                            (x + .12f) * width, (y + .12f) * height, paint)
                    }
                    mark(Color.rgb(20, 210, 65), .08f, .08f)
                    mark(Color.rgb(28, 55, 225), .80f, .08f)
                    mark(Color.rgb(244, 206, 25), .08f, .80f)
                    mark(Color.rgb(30, 220, 225), .80f, .80f)
                    java.io.ByteArrayOutputStream().use { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out))
                        out.toByteArray()
                    }
                } finally { bitmap.recycle() }
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "spc_viewport_$arg.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                try {
                    requireNotNull(resolver.openOutputStream(uri, "w")).use { it.write(bytes) }
                    check(resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null) == 1)
                    val actual = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                    check(actual.contentEquals(bytes))
                    Bundle().apply {
                        putString("uri", uri.toString())
                        putString("path", path)
                        putInt("width", width)
                        putInt("height", height)
                        putString("pattern", "corners-v1")
                        putString("sha256", MessageDigest.getInstance("SHA-256").digest(actual)
                            .joinToString("") { "%02x".format(it) })
                    }
                } catch (failure: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw failure
                }
            }
            "createVideo", "createViewportVideo" -> {
                val viewport = method == "createViewportVideo"
                if (viewport) require(arg in setOf("portrait", "landscape", "square"))
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME,
                            if (viewport) "spc_viewport_$arg.mp4" else "m06_foreign_video_${System.nanoTime()}.mp4")
                        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                        // Shared with the existing positive-scope test, never
                        // supplied by an untrusted caller.
                        put(MediaStore.MediaColumns.RELATIVE_PATH,
                            if (viewport) "Pictures/SPCViewport_$arg/" else "DCIM/000ScopeAlbum/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                )) { "Fixture app cannot create synthetic MP4" }
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val length = requireNotNull(context).assets.open("synthetic_clip.mp4").use { input ->
                        requireNotNull(resolver.openOutputStream(uri, "w")).use { output ->
                            DigestInputStream(input, digest).copyTo(output)
                        }
                    }
                    check(resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null) == 1)
                    Bundle().apply {
                        putString("uri", uri.toString())
                        putLong("size", length)
                        putString("sha256", digest.digest().joinToString("") { "%02x".format(it) })
                    }
                } catch (failure: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw failure
                }
            }
            "verifyViewport" -> {
                // Return actual original bytes' hash and provider identity,
                // only for our six fixed synthetic viewport fixture rows.
                val uri = Uri.parse(requireNotNull(arg))
                val segments = uri.pathSegments
                require(uri.scheme == "content" && uri.authority == "media" &&
                    segments.size == 4 && segments[0] == MediaStore.VOLUME_EXTERNAL_PRIMARY &&
                    segments[1] in setOf("images", "video") && segments[2] == "media")
                val id = requireNotNull(segments[3].toLongOrNull())
                require(id >= 0)
                val image = segments[1] == "images"
                val collection = if (image) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                require(uri == android.content.ContentUris.withAppendedId(collection, id))
                val columns = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.GENERATION_MODIFIED,
                    MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED)
                val state = requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
                    check(cursor.moveToFirst() && cursor.count == 1)
                    check(cursor.getString(0) == requireNotNull(context).packageName)
                    val path = cursor.getString(1)
                    val shape = setOf("portrait", "landscape", "square").singleOrNull {
                        path == "Pictures/SPCViewport_$it/"
                    } ?: error("Not a viewport fixture folder")
                    check(cursor.getString(2) == "spc_viewport_$shape." + if (image) "jpg" else "mp4")
                    check(cursor.getString(3) == if (image) "image/jpeg" else "video/mp4")
                    check(cursor.getInt(9) == 0 && cursor.getInt(10) == 0)
                    Bundle().apply {
                        putString("uri", uri.toString())
                        putString("path", path)
                        putString("name", cursor.getString(2))
                        putLong("size", cursor.getLong(4))
                        for ((index, key) in listOf(5 to "taken", 6 to "added", 7 to "modified", 8 to "generation"))
                            putString(key, if (cursor.isNull(index)) "unknown" else cursor.getLong(index).toString())
                        if (image) {
                            putInt("width", if (shape == "landscape") 600 else 400)
                            putInt("height", if (shape == "portrait") 600 else 400)
                            putString("pattern", "corners-v1")
                        }
                    }
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val length = requireNotNull(resolver.openInputStream(uri)).use { input ->
                    DigestInputStream(input, digest).use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            check(count > 0)
                            total += count
                        }
                        total
                    }
                }
                check(length > 0 && length == state.getLong("size"))
                state.putString("sha256", digest.digest().joinToString("") { "%02x".format(it) })
                state
            }
            "cleanup" -> {
                // Delete only fixture-owned synthetic items, using this separate
                // package's UID; the app under test does not permanently delete.
                val uri = Uri.parse(requireNotNull(arg) { "Missing fixture URI" })
                require(uri.authority == "media") { "Not a MediaStore URI" }
                val owner = resolver.query(uri,
                    arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                    Bundle().apply {
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    }, null
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
                require(owner == requireNotNull(context).packageName) {
                    "Refusing to delete media not owned by the test fixture"
                }
                Bundle().apply { putInt("deleted", resolver.delete(uri, null, null)) }
            }
            else -> throw IllegalArgumentException("Unsupported synthetic fixture method")
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = 0
}
