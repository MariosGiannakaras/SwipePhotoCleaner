package com.marios.swipephotocleaner.m06fixture

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import android.system.Os
import android.system.OsConstants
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
            "createRepairFixtures" -> createRepairFixtures(requireNotNull(arg))
            "createHiddenOwnerRepairFixtures" -> {
                // Invoked only by the disposable host shell. The target app
                // never contacts this unqueried fixture package.
                require(requireNotNull(context).packageName == HIDDEN_OWNER && arg in setOf("reindex", "owner-burst"))
                val created = createRepairFixtures(if (arg == "reindex") "reindex" else "owner-burst")
                val uris = requireNotNull(created.getStringArrayList("uris")).map(Uri::parse)
                check(uris.size == 2 && uris.toSet().size == 2)
                val evidence = uris.associateWith(::hiddenOwnerIdentity)
                val selectedName = if (arg == "reindex") "date_probe.jpg" else "20200701_223000_001.jpg"
                val peerName = if (arg == "reindex") "reindex_peer.jpg" else "20200701_223000_002.jpg"
                val selected = evidence.entries.single { it.value.getString("name") == selectedName }
                val peer = evidence.entries.single { it.value.getString("name") == peerName }
                val folder = requireNotNull(created.getString("folder"))
                check(evidence.values.all { it.getString("folder") == folder })
                Bundle().apply {
                    putString("selected", selected.key.toString())
                    putString("peer", peer.key.toString())
                    putString("folder", folder)
                    putString("owner", HIDDEN_OWNER)
                }
            }
            "verifyHiddenOwnerRepairFixture" -> hiddenOwnerIdentity(Uri.parse(requireNotNull(arg)))
            "create", "createOwnedPath" -> {
                // App-owned shared Android/media, not private Android/data.
                // No caller-controlled path or file contents.
                val folder = if (method == "createOwnedPath")
                    "Android/media/${requireNotNull(context).packageName}/SPCForeignMove/"
                else "Pictures/SwipePhotoCleanerM06Foreign/"
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME,
                            "m06_foreign_${System.nanoTime()}.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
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


    /** Host-side independent owner proof, limited to synthetic reindex rows. */
    private fun hiddenOwnerIdentity(uri: Uri): Bundle {
        val ctx = requireNotNull(context)
        require(ctx.packageName == HIDDEN_OWNER)
        val segments = uri.pathSegments
        require(segments.size == 4 && segments[0] == MediaStore.VOLUME_EXTERNAL_PRIMARY &&
            segments[1] == "images" && segments[2] == "media")
        val id = requireNotNull(segments[3].toLongOrNull())
        require(id > 0 && uri == android.content.ContentUris.withAppendedId(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id))
        return requireNotNull(ctx.contentResolver.query(uri, arrayOf(
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.IS_TRASHED), null, null, null)).use { cursor ->
            check(cursor.moveToFirst() && cursor.count == 1)
            check(cursor.getString(0) == HIDDEN_OWNER)
            val folder = cursor.getString(1)
            val name = cursor.getString(2)
            check(folder.matches(Regex("Pictures/SPCD24Foreign_[0-9]+/")))
            check(name in setOf("date_probe.jpg", "reindex_peer.jpg", "20200701_223000_001.jpg",
                "20200701_223000_002.jpg", "20200701_223000_001_saved.jpg"))
            check(cursor.getInt(3) == 0 && cursor.getInt(4) == 0)
            Bundle().apply {
                putString("owner", HIDDEN_OWNER)
                putString("uri", uri.toString())
                putString("folder", folder)
                putString("name", name)
            }
        }
    }

    private companion object {
        const val HIDDEN_OWNER = "com.marios.swipephotocleaner.d24hiddenowner"
    }

    /** Fixed nonpersonal D24 JPEG fixtures, created only by this foreign UID.
     * Caller cannot supply a path, timestamp, payload or arbitrary filename. */
    private fun createRepairFixtures(mode: String): Bundle {
        require(mode in setOf("burst", "date", "reindex", "owner-burst"))
        val resolver = requireNotNull(context).contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val folder = "Pictures/SPCD24Foreign_" + System.nanoTime() + "/"
        val created = arrayListOf<Uri>()
        var stage = "initialization"
        fun create(name: String, color: Int, capture: String): Uri {
            stage = "insert:$name"
            val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            created += uri
            stage = "encode:$name"
            val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                requireNotNull(resolver.openOutputStream(uri, "w")).use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                }
            } finally { bitmap.recycle() }
            stage = "write-exif:$name"
            requireNotNull(resolver.openFileDescriptor(uri, "rw")).use {
                ExifInterface(it.fileDescriptor).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, capture)
                    setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                    setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "125")
                    saveAttributes()
                }
            }
            stage = "publish:$name"
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            return uri
        }
        try {
            if (mode == "burst" || mode == "owner-burst") {
                create("20200701_223000_001.jpg", Color.RED, "2020:07:01 22:30:00")
                create("20200701_223000_002.jpg", Color.GREEN, "2020:07:01 22:30:00")
                if (mode == "burst") create("20200701_223000_001_saved.jpg", Color.BLUE, "2020:07:01 22:30:00")
            } else {
                if (mode == "reindex") create("reindex_peer.jpg", Color.CYAN, "2020:07:01 22:30:00")
                val uri = create("date_probe.jpg", Color.MAGENTA, "2021:07:01 22:30:00")
                val stale = Instant.parse("2021-07-01T22:30:00.125Z").toEpochMilli()
                fun row(): Pair<String, Long> = requireNotNull(resolver.query(uri,
                    arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_TAKEN,
                        MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                    null, null, null)).use { cursor ->
                    check(cursor.moveToFirst() && !cursor.isNull(1))
                    check(cursor.getString(2) == requireNotNull(context).packageName && cursor.getString(3) == folder)
                    val result = cursor.getString(0) to cursor.getLong(1)
                    check(!cursor.moveToNext())
                    result
                }
                stage = "read-initial-index"
                val initial = row()
                check(initial.second == stale) { "initial DATE_TAKEN=${initial.second}, expected=$stale" }
                stage = "inspect-owned-file"
                val file = File(initial.first)
                check(file.isFile && file.canonicalPath == file.path && file.length() in 1L..65536L) {
                    "regular=${file.isFile}, canonical=${file.canonicalPath == file.path}, bytes=${file.length()}"
                }
                val originalMtime = file.lastModified()
                val original = file.readBytes()
                val stat = Os.stat(file.path)
                val old = "2021:07:01 22:30:00".toByteArray(Charsets.US_ASCII)
                val replacement = "2020:07:01 22:30:00".toByteArray(Charsets.US_ASCII)
                stage = "locate-original-exif"
                val range = requireNotNull(ExifInterface(file.path).getAttributeRange(ExifInterface.TAG_DATETIME_ORIGINAL))
                check(range.size == 2 && range[0] >= 0L && range[1] in old.size.toLong()..(old.size + 1).toLong() &&
                    range[0] <= original.size - range[1])
                val offset = range[0].toInt()
                check(original.copyOfRange(offset, offset + old.size).contentEquals(old))
                val expected = original.copyOf().also { replacement.copyInto(it, offset) }
                stage = "open-owned-file"
                RandomAccessFile(file, "rw").use { handle ->
                    val actual = Os.fstat(handle.fd)
                    check(OsConstants.S_ISREG(actual.st_mode) && actual.st_dev == stat.st_dev &&
                        actual.st_ino == stat.st_ino && actual.st_size == original.size.toLong())
                    stage = "verify-before-patch"
                    val readback = ByteArray(original.size)
                    handle.readFully(readback)
                    check(readback.contentEquals(original))
                    stage = "patch-synthetic-exif"
                    handle.seek(range[0])
                    handle.write(replacement)
                    handle.fd.sync()
                    stage = "restore-fixture-mtime"
                    check(handle.length() == original.size.toLong()) { "patched length differs" }
                    check(file.setLastModified(originalMtime)) { "setLastModified refused" }
                    check(file.lastModified() == originalMtime) {
                        "mtime=${file.lastModified()}, expected=$originalMtime"
                    }
                }
                stage = "verify-patched-fixture"
                check(file.readBytes().contentEquals(expected)) { "patched bytes differ" }
                check(file.lastModified() == originalMtime) { "closed-file mtime differs" }
                stage = "verify-stale-index"
                check(row() == initial) { "Foreign fixture was eagerly indexed; no stale correction established" }
            }
            return Bundle().apply {
                putStringArrayList("uris", ArrayList(created.map(Uri::toString)))
                putString("folder", folder)
            }
        } catch (failure: Exception) {
            created.forEach { runCatching { resolver.delete(it, null, null) } }
            // The caller is a different UID and receives only the marshalled
            // exception, not the fixture provider's Kotlin stack. Retain the
            // failed boundary without retrying any insert, publish or write.
            throw IllegalStateException("Foreign synthetic fixture mode=$mode stage=$stage: " +
                "${failure.javaClass.simpleName}: ${failure.message}", failure)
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
