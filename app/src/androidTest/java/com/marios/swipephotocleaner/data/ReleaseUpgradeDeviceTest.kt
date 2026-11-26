package com.marios.swipephotocleaner.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/**
 * Only the post-audit release emulator invokes the two stages. The same
 * certificate signs both release APKs and the temporary instrumentation APK.
 * No release APK includes instrumentation code or synthetic fixture images.
 */
@RunWith(AndroidJUnit4::class)
class ReleaseUpgradeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val pref = context.getSharedPreferences("spc_release_upgrade_fixture", Context.MODE_PRIVATE)
    private val origin = "Pictures/SwipePhotoCleanerUpgradeFixture/"
    private val destination = "Pictures/SwipePhotoCleanerUpgradeSorted/"

    @Test fun signedUpgradePreservesPairAndPendingPhoto() = runBlocking {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        val dao = AppDatabase.get(context).dao()
        when (InstrumentationRegistry.getArguments().getString("spc_release_upgrade")) {
            "stage" -> {
                assertEquals(2L, version)
                assertFalse(pref.contains("uri"))
                assertTrue(dao.observePairs().first().isEmpty())
                assertTrue(dao.allPending().isEmpty())
                val uri = requireNotNull(resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "spc_upgrade_fixture.jpg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, origin)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                ))
                val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    requireNotNull(resolver.openOutputStream(uri, "w")).use {
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                    }
                } finally { bitmap.recycle() }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null))
                val meta = metadata(uri)
                assertEquals(origin, meta.path)
                val pairId = dao.savePair(FolderPair(leftPath = origin, rightPath = destination,
                    showLeftSource = true))
                dao.savePending(PendingDecision(photoUri = uri.toString(),
                    destinationPath = destination, target = "folder", originalPath = meta.path,
                    sourceVolume = MediaStore.VOLUME_EXTERNAL_PRIMARY, originalName = meta.name,
                    captureMs = null, modifiedMs = meta.modifiedMs, sourceSize = meta.size))
                assertEquals(1, dao.allPending().size)
                assertTrue(pref.edit().putString("uri", uri.toString()).putString("hash", hash(uri))
                    .putLong("pairId", pairId).putString("name", meta.name)
                    .putLong("size", meta.size).putLong("modified", meta.modifiedMs).commit())
            }
            "verify" -> {
                assertEquals(3L, version)
                val uri = Uri.parse(requireNotNull(pref.getString("uri", null)))
                val pairId = pref.getLong("pairId", -1)
                val pair = dao.observePairs().first().single()
                assertEquals(pairId, pair.id)
                assertEquals(origin, pair.leftPath)
                assertEquals(destination, pair.rightPath)
                assertTrue(pair.showLeftSource)
                assertFalse(pair.showRightSource)
                val pending = dao.allPending().single()
                assertEquals(uri.toString(), pending.photoUri)
                assertEquals(destination, pending.destinationPath)
                assertEquals(origin, pending.originalPath)
                assertEquals("folder", pending.target)
                assertEquals("pending", pending.operationState)
                assertEquals(MediaStore.VOLUME_EXTERNAL_PRIMARY, pending.sourceVolume)
                val meta = metadata(uri)
                assertEquals(origin, meta.path)
                assertEquals(pref.getString("name", null), meta.name)
                assertEquals(pref.getLong("size", -1), meta.size)
                assertEquals(pref.getLong("modified", -1), meta.modifiedMs)
                assertEquals(meta.name, pending.originalName)
                assertEquals(meta.size, pending.sourceSize)
                assertEquals(meta.modifiedMs, pending.modifiedMs)
                assertEquals(pref.getString("hash", null), hash(uri))
                // Only this fixture exists in the disposable emulator; leave
                // its unchanged state for final release launch evidence.
            }
            else -> error("Release-upgrade test requires explicit stage or verify")
        }
    }

    private data class Metadata(val path: String, val name: String, val size: Long, val modifiedMs: Long)

    private fun metadata(uri: Uri): Metadata {
        val fields = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        return requireNotNull(resolver.query(uri, fields, null, null, null)).use {
            check(it.moveToFirst())
            Metadata(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3) * 1000L)
        }
    }

    private fun hash(uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        requireNotNull(resolver.openInputStream(uri)).use { stream ->
            val buf = ByteArray(8192)
            while (true) {
                val count = stream.read(buf)
                if (count < 0) break
                digest.update(buf, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
