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
            "createVideo" -> {
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME,
                            "m06_foreign_video_${System.nanoTime()}.mp4")
                        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                        // Shared with the existing positive-scope test, never
                        // supplied by an untrusted caller.
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/000ScopeAlbum/")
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
