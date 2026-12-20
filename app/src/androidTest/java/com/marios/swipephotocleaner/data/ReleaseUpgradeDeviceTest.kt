package com.marios.swipephotocleaner.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

/**
 * Only runs on the signed v0.1.26 candidate after in-place upgrade.
 * The legacy Java test stages v0.1.25 without candidate dependencies.
 * No release APK includes instrumentation code or synthetic fixture images.
 */
@RunWith(AndroidJUnit4::class)
class ReleaseUpgradeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val pref = context.getSharedPreferences("spc_release_upgrade_fixture", Context.MODE_PRIVATE)
    private val origin = "Pictures/SwipePhotoCleanerUpgradeFixture/"
    private val destination = "Pictures/SwipePhotoCleanerUpgradeSorted/"

    @Test fun signedUpgradePreservesPairAndPendingPhoto() {
        assertEquals("verify", InstrumentationRegistry.getArguments().getString("spc_release_upgrade"))
        assertEquals(27L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertTrue(pref.contains("uri"))
        runBlocking {
            val database = AppDatabase.get(context)
            assertEquals(20, database.openHelper.writableDatabase.version)
            val cache = SimilarityCache.get(context)
            assertEquals(4, cache.openHelper.writableDatabase.version)
            val fingerprint = requireNotNull(cache.fingerprints().get("release-upgrade-cache-sentinel"))
            assertEquals(123L, fingerprint.hash)
            assertEquals(2304L, fingerprint.sourcePixels)
            assertEquals(5, fingerprint.red)
            assertTrue(fingerprint.centerChecked)
            assertEquals(pref.getLong("createdAt", -1), fingerprint.touched)
            val original = requireNotNull(cache.originals().get("release-upgrade-cache-sentinel"))
            assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", original.sha256)
            assertEquals(pref.getLong("createdAt", -1), original.touched)
            val dao = database.dao()
            val uri = Uri.parse(requireNotNull(pref.getString("uri", null)))
            // The actual v0.1.25 baseline already has schema 20. Require
            // exact preservation of its synthetic terminal attempt; no
            // fabricated successful repair or new actionable journal.
            val createdAt = pref.getLong("createdAt", -1)
            assertEquals(listOf(RepairHistoryItem(
                "batch:upgrade-fixture-repair:0", "upgrade-fixture-repair", 0, "BURST",
                uri.toString(), requireNotNull(pref.getString("name", null)), origin,
                null, null, "spc_upgrade_not_attempted.jpg", "FINAL", "NOT_ATTEMPTED",
                null, createdAt, createdAt)), dao.allRepairHistory())
            assertNull(dao.moveDateEvidenceFor(uri.toString()))
            assertNull(dao.duplicateDateEvidenceFor(uri.toString()))
            assertFalse(dao.hasUnresolvedRepairJournal())
            assertTrue(dao.unresolvedRepairJournals().isEmpty())
            val pairId = pref.getLong("pairId", -1)
            assertTrue(pairId > 0)
            val pair = dao.observePairs().first().single()
            assertEquals(pairId, pair.id)
            assertEquals(origin, pair.leftPath)
            assertEquals(destination, pair.rightPath)
            assertTrue(pair.showLeftSource)
            assertFalse(pair.showRightSource)
            assertEquals("Upgrade preserved pair", pair.name)
            assertEquals(7L, pair.sortOrder)
            assertEquals(pref.getLong("createdAt", -1), pair.createdAt)
            assertEquals(mapOf("Pictures/UpgradeExcluded/" to true, "Pictures/UpgradeExcluded/Included/" to false), dao.allExclusions().asFolderRules())
            assertEquals(SortProgress("pair:$pairId", 123L, 7L, MediaStore.VOLUME_EXTERNAL_PRIMARY),
                dao.progressFor("pair:$pairId"))
            assertEquals(BatchReceipt(batchId = "upgrade-fixture-receipt", isTrash = false, total = 2,
                processed = 2, verified = 1, status = "completed", updatedAt = pref.getLong("createdAt", -1)),
                dao.lastBatchReceipt())
            assertEquals(OperationReceipt(batchId = "upgrade-fixture-receipt", isTrash = false,
                destinationPath = destination, total = 2, processed = 2, verified = 1,
                status = "completed", updatedAt = pref.getLong("createdAt", -1)),
                dao.observeOperationHistory().first().single())
            assertTrue(dao.observeUndoEvent().first().isEmpty())
            val journalId = pref.getLong("journalId", -1)
            assertTrue(journalId > 0)
            val historical = requireNotNull(dao.eventFor(journalId))
            assertEquals(uri.toString(), historical.photoUri)
            assertEquals("legacy-upgrade-journal", historical.identity)
            assertEquals("folder", historical.action)
            assertEquals("pair:$pairId", historical.modeKey)
            assertEquals(pref.getLong("createdAt", -1), historical.createdAt)
            assertEquals("undone", historical.state)
            assertNull(historical.decisionBatchId)
            assertNull(historical.undoOrderId)
            val pending = dao.allPending().single()
            assertEquals(uri.toString(), pending.photoUri)
            assertEquals(destination, pending.destinationPath)
            assertEquals(origin, pending.originalPath)
            assertEquals("folder", pending.target)
            assertEquals("pending", pending.operationState)
            assertEquals(pref.getLong("createdAt", -1), pending.queuedAt)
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
        Log.i("SPC_RELEASE_UPGRADE", "RELEASE_UPGRADE_VERIFY_PASS version=27 fixture=preserved")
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
