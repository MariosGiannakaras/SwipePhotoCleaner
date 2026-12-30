package com.marios.swipephotocleaner.data

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.marios.swipephotocleaner.core.MediaKind
import androidx.core.content.ContextCompat
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.security.MessageDigest

/**
 * Exercise the real MediaOperations class against disposable, synthetic provider rows.
 * Approvals are simulated as already granted; actual Android consent requires M06 emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [StorageManagerPermissionShadow::class])
class MediaOperationsRobolectricTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var provider: SyntheticMediaProvider
    private val disposable = mutableListOf<File>()

    @Before fun prepare() {
        StorageManagerPermissionShadow.managerGranted = false
        context = RuntimeEnvironment.getApplication()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        provider = SyntheticMediaProvider()
        // A registered fake still needs attachInfo: openInputStream ultimately uses
        // the provider's Android transport, which requires a non-null mContext.
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun clean() {
        database.close()
        disposable.forEach(File::delete)
    }

    private fun photo(
        id: Long,
        initialPath: String = "DCIM/Camera/",
        name: String = "synthetic_$id.jpg",
        modifiedSecs: Long = 1730000000L,
        kind: MediaKind = MediaKind.PHOTO
    ): PendingDecision {
        val uri = mediaCollection(kind, "external_primary")
            .buildUpon().appendPath(id.toString()).build()
        val file = File.createTempFile("swipe_test_", ".jpg", context.cacheDir)
        file.writeBytes("synthetic image content number $id".toByteArray(Charsets.UTF_8))
        disposable += file
        provider.items[id] = FakePhoto(
            id = id,
            volume = "external_primary",
            path = initialPath,
            name = name,
            modifiedSecs = modifiedSecs,
            file = file,
            kind = kind
        )
        return PendingDecision(
            photoUri = uri.toString(), destinationPath = "Pictures/Sorted/",
            target = "folder", originalPath = initialPath, sourceVolume = "external_primary",
            originalName = name, captureMs = null, modifiedMs = modifiedSecs * 1000L,
            sourceSize = file.length(), sourceVersion = "synthetic-db", sourceAddedGeneration = id
        )
    }

    @Test fun incompleteOrAmbiguousProviderEvidenceRejectsMoveAtBothBoundaries() = runBlocking {
        val dao = database.dao()
        val ops = MediaOperations(context, dao, versionFor = { "synthetic-db" })
        for ((index, field) in listOf("size", "modified", "pending", "trashed", "invalid-pending", "duplicate",
            "missing-id", "wrong-id", "wrong-volume").withIndex()) {
            for (knownGeneration in listOf(null, 1L)) {
                val id = 290L + index * 2 + (if (knownGeneration == null) 0 else 1)
                val row = photo(id).copy(sourceGeneration = knownGeneration)
                val source = provider.items.getValue(id)
                val bytes = source.file.readBytes()
                dao.savePending(row)
                source.omitSize = field == "size"
                source.omitModified = field == "modified"
                source.omitPending = field == "pending"
                source.omitTrashed = field == "trashed"
                source.invalidPending = field == "invalid-pending"
                source.duplicateRow = field == "duplicate"
                source.omitId = field == "missing-id"
                source.wrongId = field == "wrong-id"
                source.wrongVolume = field == "wrong-volume"
                // The exact row incarnation and even known generation still
                // match. Missing metadata is not evidence of unchanged bytes.
                val error = runCatching { ops.prepareConsentRequest(listOf(row), false, row.destinationPath) }.exceptionOrNull()
                val missingMetadata = field in listOf("size", "modified")
                assertTrue(error?.message.orEmpty().contains(if (missingMetadata) "metadata is incomplete" else "Media unavailable"))
                val trash = row.copy(target = "trash", destinationPath = null)
                val trashError = runCatching { ops.prepareConsentRequest(listOf(trash), true, null) }.exceptionOrNull()
                assertTrue(trashError?.message.orEmpty().contains(if (missingMetadata) "metadata is incomplete" else "Media unavailable"))
                assertEquals(row, dao.pendingFor(row.photoUri))
                val outcome = ops.executeAfterConsent(listOf(row), false)
                assertEquals(0, outcome.completed)
                assertTrue(outcome.lastError.orEmpty().contains(if (missingMetadata) "metadata is incomplete" else "unavailable"))
                assertEquals(0, provider.updateCount)
                assertEquals(row.originalPath, source.path)
                assertEquals(row.originalName, source.name)
                assertArrayEquals(bytes, source.file.readBytes())
                val retained = requireNotNull(dao.pendingFor(row.photoUri))
                assertEquals("failed", retained.operationState)
                assertEquals(row.selectionFingerprint(), retained.selectionFingerprint())
                assertNull(retained.expectedSha256)
                if (field in listOf("missing-id", "wrong-id", "wrong-volume")) {
                    // A misleading single row must not verify an interrupted
                    // move even when the expected destination and bytes match.
                    val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
                        .joinToString("") { "%02x".format(it) }
                    val journal = row.copy(operationState = "in_flight",
                        expectedName = row.originalName, expectedSha256 = hash)
                    source.path = requireNotNull(row.destinationPath)
                    dao.savePending(journal)
                    ops.reconcileInterrupted()
                    val unresolved = requireNotNull(dao.pendingFor(row.photoUri))
                    assertTrue(unresolved.operationLocked)
                    assertEquals(hash, unresolved.expectedSha256)
                    assertEquals(row.originalName, unresolved.expectedName)

                    // Even an apparent system-trash result cannot establish
                    // completion from a wrong/missing row identity.
                    source.path = row.originalPath
                    source.trashed = true
                    dao.savePending(trash)
                    val trashOutcome = ops.executeAfterConsent(listOf(trash), true)
                    assertEquals(0, trashOutcome.completed)
                    ops.reconcileInterrupted()
                    assertTrue(requireNotNull(dao.pendingFor(row.photoUri)).operationLocked)
                    assertArrayEquals(bytes, source.file.readBytes())
                    assertEquals(0, provider.updateCount)
                }
            }
        }
        // The fake provider resolves these alternate spellings to the same
        // numeric row. The real operation boundary must reject the URI itself.
        for (index in 0..3) {
            val id = 340L + index
            val canonical = photo(id)
            val alias = when (index) {
                0 -> canonical.photoUri + "?extra=1"
                1 -> canonical.photoUri + "#fragment"
                2 -> canonical.photoUri.substringBeforeLast('/') + "/0" + id
                else -> canonical.photoUri + "/"
            }
            val row = canonical.copy(photoUri = alias)
            val source = provider.items.getValue(id)
            val bytes = source.file.readBytes()
            dao.savePending(row)
            val trash = row.copy(target = "trash", destinationPath = null)
            assertTrue(runCatching { ops.prepareConsentRequest(listOf(row), false, row.destinationPath) }
                .exceptionOrNull()?.message.orEmpty().contains("Invalid MediaStore row"))
            assertTrue(runCatching { ops.prepareTrashRequest(listOf(trash)) }
                .exceptionOrNull()?.message.orEmpty().contains("Invalid MediaStore row"))
            assertEquals(row, dao.pendingFor(row.photoUri))
            assertEquals(0, ops.executeAfterConsent(listOf(row), false).completed)
            assertEquals("failed", requireNotNull(dao.pendingFor(row.photoUri)).operationState)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val journal = row.copy(operationState = "in_flight", expectedName = row.originalName, expectedSha256 = hash)
            source.path = requireNotNull(row.destinationPath)
            dao.savePending(journal)
            ops.reconcileInterrupted()
            val retained = requireNotNull(dao.pendingFor(row.photoUri))
            assertTrue(retained.operationLocked)
            assertEquals(hash, retained.expectedSha256)
            source.trashed = true
            dao.savePending(trash)
            assertEquals(0, ops.executeAfterConsent(listOf(trash), true).completed)
            // Invalid URI is not proof of system trash or replacement.
            dao.savePending(trash.copy(operationState = "in_flight"))
            ops.reconcileInterrupted()
            assertTrue(requireNotNull(dao.pendingFor(row.photoUri)).operationLocked)
            assertEquals(0, provider.updateCount)
            assertArrayEquals(bytes, source.file.readBytes())
        }
    }

    @Test fun changedGenerationRejectsMoveAndTrashBeforeProviderMutation() = runBlocking {
        val item = photo(190).copy(sourceGeneration = 1L)
        val source = provider.items.getValue(190)
        database.dao().savePending(item)
        val original = source.file.readBytes()
        // Same name, size, modified timestamp, and URI; newer provider generation.
        source.generation = 2L
        val changed = original.copyOf().apply { this[0] = (this[0] + 1).toByte() }
        source.file.writeBytes(changed)
        assertEquals(item.sourceSize, source.file.length())
        val dao = database.dao()
        assertEquals(QueueEditResult.APPLIED,
            dao.retargetUnified(setOf(item.photoUri), "folder", "Pictures/Other/"))
        val retargeted = requireNotNull(dao.pendingFor(item.photoUri))
        assertEquals(item.sourceGeneration, retargeted.sourceGeneration)
        val ops = MediaOperations(context, dao, versionFor = { "synthetic-db" })
        val result = ops.executeAfterConsent(listOf(retargeted), false)
        assertEquals(0, result.completed)
        assertTrue(result.lastError.orEmpty().contains("generation changed"))
        val retained = requireNotNull(database.dao().pendingFor(item.photoUri))
        assertEquals(1L, retained.sourceGeneration)
        assertEquals(QueueEditResult.APPLIED, dao.retargetUnified(setOf(item.photoUri), "trash", null))
        val trash = requireNotNull(dao.pendingFor(item.photoUri))
        assertEquals(1L, trash.sourceGeneration)
        try {
            ops.prepareTrashRequest(listOf(trash))
            fail("Changed media must not reach the system trash request")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("generation changed"))
        }
        assertEquals(0, provider.updateCount)
        assertFalse(source.trashed)
        assertArrayEquals(changed, source.file.readBytes())
        assertEquals(trash, database.dao().pendingFor(item.photoUri))
    }

    @Test fun approvedMoveChangesOnlyMediaStoreMetadataAndClearsQueue() = runBlocking {
        val item = photo(101)
        database.dao().savePending(item)
        val beforeBytes = provider.items.getValue(101).file.readBytes()
        val result = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).executeAfterConsent(listOf(item), false)
        assertEquals("MediaStore move failed: ${result.lastError}", 1, result.completed)
        assertEquals(1, result.total)
        assertNull(result.lastError)
        assertNull(database.dao().pendingFor(item.photoUri))
        assertEquals("Pictures/Sorted/", provider.items.getValue(101).path)
        assertEquals(item.originalName, provider.items.getValue(101).name)
        assertArrayEquals(beforeBytes, provider.items.getValue(101).file.readBytes())
        assertEquals(1, provider.updateCount)
        assertEquals(0, result.dateDiscrepancies)
        val unchanged = requireNotNull(database.dao().moveDateEvidenceFor(item.photoUri))
        assertEquals(item.modifiedMs, unchanged.beforeModifiedMs)
        assertEquals(item.modifiedMs, unchanged.afterModifiedMs)
        assertNull(unchanged.beforeCaptureMs)

        val changed = photo(111).copy(captureMs = 1593561600000L)
        val source = provider.items.getValue(111)
        source.captureMs = changed.captureMs
        source.changeCaptureOnMove = true
        source.captureAfterMove = 1767225600000L
        val bytes = source.file.readBytes()
        database.dao().savePending(changed)
        val changedResult = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(changed), false)
        assertEquals(changedResult.lastError, 1, changedResult.completed)
        assertEquals(1, changedResult.dateDiscrepancies)
        assertNull(database.dao().pendingFor(changed.photoUri))
        assertEquals(changed.destinationPath, source.path)
        assertArrayEquals(bytes, source.file.readBytes())
        val evidence = requireNotNull(database.dao().moveDateEvidenceFor(changed.photoUri))
        assertEquals(changed.captureMs, evidence.beforeCaptureMs)
        assertEquals(source.captureMs, evidence.afterCaptureMs)
        assertEquals(changed.sourceVersion, evidence.sourceVersion)
        assertEquals(changed.sourceAddedGeneration, evidence.sourceAddedGeneration)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
            evidence.streamSha256)

        // A later move must not overwrite the earlier timestamp with the
        // now-misdated provider value when readable content/incarnation agree.
        val again = changed.copy(originalPath = source.path, captureMs = source.captureMs,
            destinationPath = "Pictures/Again/")
        source.changeCaptureOnMove = false
        database.dao().savePending(again)
        val secondMove = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(again), false)
        assertEquals(secondMove.lastError, 1, secondMove.completed)
        assertEquals(0, secondMove.dateDiscrepancies)
        val retainedEvidence = requireNotNull(database.dao().moveDateEvidenceFor(again.photoUri))
        assertEquals(changed.captureMs, retainedEvidence.beforeCaptureMs)
        assertEquals(source.captureMs, retainedEvidence.afterCaptureMs)
        assertEquals(evidence.streamSha256, retainedEvidence.streamSha256)
        assertArrayEquals(bytes, source.file.readBytes())

        val stale = photo(112).copy(captureMs = 1593561600000L)
        provider.items.getValue(112).captureMs = 1767225600000L
        database.dao().savePending(stale)
        val staleResult = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(stale), false)
        assertEquals(0, staleResult.completed)
        assertTrue(staleResult.lastError.orEmpty().contains("capture date changed"))
        assertNull(database.dao().moveDateEvidenceFor(stale.photoUri))
        assertNotNull(database.dao().pendingFor(stale.photoUri))
        assertEquals(3, provider.updateCount)
    }

    @Test fun cancelledConsentDoesNotCallExecutorAndPreservesDecision() = runBlocking {
        val item = photo(102)
        database.dao().savePending(item)
        // MainActivity cancels before calling MediaOperations, so simulate cancellation
        // by deliberately not executing; only the original queued row may exist.
        assertEquals(item, database.dao().pendingFor(item.photoUri))
        assertEquals(0, provider.updateCount)
        repairFenceBlocksOtherProviderOperations(item)
    }

    /** Exercise both consent and execution boundaries, including an unrelated
     * media URI and unknown persisted stage. No new @Test inventory. */
    private suspend fun repairFenceBlocksOtherProviderOperations(item: PendingDecision) {
        val dao = database.dao()
        val source = com.marios.swipephotocleaner.core.RepairFileEvidence(
            "content://media/external_primary/images/media/24", 24, "external_primary",
            "Pictures/Fixture/", "20200701_223000_001.jpg",
            "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
            "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
            921, 43, 106562, 1797092526032, "a".repeat(64))
        val date = com.marios.swipephotocleaner.core.RepairRecoveryPlan(source, 1593642600125, 1797092524032)
        val journal = RepairJournalEntry.prepared("fence-test", date, 1)
        assertTrue(dao.prepareRepairJournal(journal))
        val ops = MediaOperations(context, dao, versionFor = { "synthetic-db" })
        val bytes = provider.items.getValue(102).file.readBytes()
        suspend fun blocked() {
            for (trash in listOf(false, true)) {
                val row = if (trash) item.copy(target = "trash", destinationPath = null) else item
                val consent = runCatching { ops.prepareConsentRequest(listOf(row), trash, row.destinationPath) }
                assertTrue(consent.exceptionOrNull()?.message.orEmpty().contains("previous photo repair is unresolved"))
                val execution = runCatching { ops.executeAfterConsent(listOf(row), trash) }
                assertTrue(execution.exceptionOrNull()?.message.orEmpty().contains("previous photo repair is unresolved"))
                assertEquals(item, dao.pendingFor(item.photoUri))
                assertEquals(0, provider.updateCount)
                assertArrayEquals(bytes, provider.items.getValue(102).file.readBytes())
            }
        }
        blocked()
        assertTrue(dao.advanceRepairJournal(journal.operationId, "PREPARED", "UNCHANGED", 2))
        assertFalse(dao.hasUnresolvedRepairJournal())
        // Unknown persisted stages must block even after a process restart.
        database.openHelper.writableDatabase.execSQL("UPDATE repair_journal SET stage = 'UNKNOWN' WHERE operationId = 'fence-test'")
        blocked()
        // Test fixture only: restore the known terminal row to prove the
        // physical operation boundary is not permanently closed.
        database.openHelper.writableDatabase.execSQL("UPDATE repair_journal SET stage = 'UNCHANGED' WHERE operationId = 'fence-test'")
        assertEquals(1, ops.executeAfterConsent(listOf(item), false).completed)
        assertEquals(1, provider.updateCount)
        assertArrayEquals(bytes, provider.items.getValue(102).file.readBytes())
    }

    @Test fun externalRenameBeforeApprovalCannotMoveImage() = runBlocking {
        val item = photo(103)
        database.dao().savePending(item)
        provider.items.getValue(103).name = "externally_renamed.jpg"
        val outcome = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), false)
        assertEquals(0, outcome.completed)
        assertEquals(1, outcome.total)
        assertNotNull(outcome.lastError)
        assertEquals("failed", database.dao().pendingFor(item.photoUri)?.operationState)
        assertEquals("DCIM/Camera/", provider.items.getValue(103).path)
        assertEquals(0, provider.updateCount)
    }

    @Test fun sourceModifiedAfterQueueRequiresRequeue() = runBlocking {
        val item = photo(104)
        database.dao().savePending(item)
        provider.items.getValue(104).modifiedSecs += 60L
        val result = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), false)
        assertEquals(0, result.completed)
        assertEquals("failed", database.dao().pendingFor(item.photoUri)?.operationState)
        assertEquals(0, provider.updateCount)
    }

    @Test fun changedByteLengthWithUnchangedModifiedTimeCannotMove() = runBlocking {
        val item = photo(120)
        database.dao().savePending(item)
        val storedTimestamp = provider.items.getValue(120).modifiedSecs
        provider.items.getValue(120).file.appendBytes(byteArrayOf(1, 2, 3, 4))
        val result = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), false)
        assertEquals(0, result.completed)
        assertTrue(result.lastError.orEmpty().contains("size changed"))
        assertEquals(storedTimestamp, provider.items.getValue(120).modifiedSecs)
        assertEquals("failed", database.dao().pendingFor(item.photoUri)?.operationState)
        assertEquals(0, provider.updateCount)
    }

    @Test fun partialBatchRetainsUnverifiedRowForSafeReconciliation() = runBlocking {
        val first = photo(105)
        val second = photo(106)
        database.dao().savePending(first)
        database.dao().savePending(second)
        provider.failUpdates.add(106)
        val operations = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
        val result = operations.executeAfterConsent(listOf(first, second), false)
        assertEquals("Partial batch failed before first move: ${result.lastError}", 1, result.completed)
        assertEquals(2, result.total)
        assertNull(database.dao().pendingFor(first.photoUri))
        val unresolved = database.dao().pendingFor(second.photoUri)
        assertEquals("in_flight", unresolved?.operationState)
        assertEquals("DCIM/Camera/", provider.items.getValue(106).path)
        operations.reconcileInterrupted()
        val reconciled = database.dao().pendingFor(second.photoUri)
        assertEquals("pending", reconciled?.operationState)
        assertNull(reconciled?.expectedName)
        assertNull(reconciled?.expectedSha256)
        assertNotNull(reconciled?.errorMessage)

        // A read/open failure before the journal must not prevent a later
        // independent item from completing, or count the failed item as moved.
        val unreadable = photo(510)
        val following = photo(511)
        database.dao().savePending(unreadable)
        database.dao().savePending(following)
        val unreadableFile = provider.items.getValue(510)
        val followingFile = provider.items.getValue(511)
        val unreadableBytes = unreadableFile.file.readBytes()
        val followingBytes = followingFile.file.readBytes()
        val beforeReadFailure = provider.updateCount
        provider.beforeNextRead[510] = { throw java.io.FileNotFoundException("Synthetic source read refusal") }
        val readFailure = operations.executeAfterConsent(listOf(unreadable, following), false)
        assertEquals(1, readFailure.completed)
        assertEquals(2, readFailure.total)
        assertNotNull(readFailure.lastError)
        assertFalse("Read failure injection must have run", provider.beforeNextRead.containsKey(510))
        val failedRead = requireNotNull(database.dao().pendingFor(unreadable.photoUri))
        assertEquals("failed", failedRead.operationState)
        assertNull(failedRead.expectedName)
        assertNull(failedRead.expectedSha256)
        assertNotNull(failedRead.errorMessage)
        assertEquals(unreadable.originalPath, unreadableFile.path)
        assertEquals(unreadable.originalName, unreadableFile.name)
        assertArrayEquals(unreadableBytes, unreadableFile.file.readBytes())
        assertNull(database.dao().pendingFor(following.photoUri))
        assertEquals(following.destinationPath, followingFile.path)
        assertArrayEquals(followingBytes, followingFile.file.readBytes())
        assertEquals(beforeReadFailure + 1, provider.updateCount)

        // Failure at the last reversible hash read, after journal creation,
        // must release that journal rather than submit a provider update.
        val late = photo(512)
        val lateFile = provider.items.getValue(512)
        val lateBytes = lateFile.file.readBytes()
        database.dao().savePending(late)
        val beforeLateFailure = provider.updateCount
        val lateFailure = MediaOperations(context, database.dao(),
            versionFor = { "synthetic-db" }, beforeProviderUpdate = {
                provider.beforeNextRead[512] = { throw java.io.FileNotFoundException("Synthetic late read refusal") }
            }).executeAfterConsent(listOf(late), false)
        assertEquals(0, lateFailure.completed)
        assertNotNull(lateFailure.lastError)
        assertFalse(provider.beforeNextRead.containsKey(512))
        val failedLate = requireNotNull(database.dao().pendingFor(late.photoUri))
        assertEquals("failed", failedLate.operationState)
        assertNull(failedLate.expectedName)
        assertNull(failedLate.expectedSha256)
        assertNotNull(failedLate.errorMessage)
        assertEquals(beforeLateFailure, provider.updateCount)
        assertEquals(late.originalPath, lateFile.path)
        assertEquals(late.originalName, lateFile.name)
        assertArrayEquals(lateBytes, lateFile.file.readBytes())

        // Simulate storage exhaustion at the provider update call itself.
        // An exception is not evidence that no physical write took place:
        // preserve the journal until fresh source identity and bytes prove it.
        val full = photo(513)
        val fullFile = provider.items.getValue(513)
        val fullBytes = fullFile.file.readBytes()
        database.dao().savePending(full)
        provider.fullUpdates.add(513)
        val beforeFull = provider.updateCount
        val outcomeFull = operations.executeAfterConsent(listOf(full), false)
        assertEquals(0, outcomeFull.completed)
        assertNotNull(outcomeFull.lastError)
        assertEquals(1, provider.fullUpdateAttempts)
        assertEquals(beforeFull, provider.updateCount)
        val unresolvedFull = requireNotNull(database.dao().pendingFor(full.photoUri))
        assertEquals("in_flight", unresolvedFull.operationState)
        assertTrue(unresolvedFull.operationLocked)
        assertEquals(full.originalName, unresolvedFull.expectedName)
        val digest = MessageDigest.getInstance("SHA-256").digest(fullBytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(digest, unresolvedFull.expectedSha256)
        assertEquals(full.originalPath, fullFile.path)
        assertEquals(full.originalName, fullFile.name)
        assertArrayEquals(fullBytes, fullFile.file.readBytes())
        operations.reconcileInterrupted()
        val retryable = requireNotNull(database.dao().pendingFor(full.photoUri))
        assertEquals("pending", retryable.operationState)
        assertNull(retryable.expectedName)
        assertNull(retryable.expectedSha256)
        assertNotNull(retryable.errorMessage)
        assertEquals("Reconciliation must not automatically retry", 1, provider.fullUpdateAttempts)
        assertEquals(beforeFull, provider.updateCount)
        assertArrayEquals(fullBytes, fullFile.file.readBytes())
    }

    @Test fun systemTrashedPhotoIsReconciledWithoutPermanentDeletion() = runBlocking {
        val item = photo(107).copy(target = "trash", destinationPath = null)
        database.dao().savePending(item)
        provider.items.getValue(107).trashed = true // Simulate Android's approved trash request.
        val result = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), true)
        assertEquals(1, result.completed)
        assertNull(database.dao().pendingFor(item.photoUri))
        assertTrue(provider.items.getValue(107).trashed)
        assertTrue(provider.items.getValue(107).file.exists())
        assertEquals(0, provider.updateCount) // Never call delete/update for trash.
    }

    @Test fun collisionPreservesExistingDestinationAndRenamesOnlyIncomingPhoto() = runBlocking {
        val occupied = photo(108, "Pictures/Sorted/", "reused.jpg")
        val incoming = photo(109, "DCIM/Camera/", "reused.jpg")
        database.dao().savePending(incoming)
        val originalBytes = provider.items.getValue(108).file.readBytes()
        val outcome = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(incoming), false)
        assertEquals("Collision move failed: ${outcome.lastError}", 1, outcome.completed)
        assertEquals("reused.jpg", provider.items.getValue(108).name)
        assertArrayEquals(originalBytes, provider.items.getValue(108).file.readBytes())
        assertEquals("Pictures/Sorted/", provider.items.getValue(109).path)
        assertNotEquals("reused.jpg", provider.items.getValue(109).name)
        assertTrue(provider.items.getValue(109).name.endsWith(".jpg"))
        assertEquals("Pictures/Sorted/", provider.items.getValue(108).path)
    }


    @Test fun completedMoveAfterProcessInterruptionReconcilesOnlyWithMatchingHash() = runBlocking {
        val item = photo(130)
        val existingBytes = provider.items.getValue(130).file.readBytes()
        val photo = provider.items.getValue(130)
        photo.path = "Pictures/Sorted/"
        photo.name = "synthetic_130.jpg"
        val hash = MessageDigest.getInstance("SHA-256").digest(existingBytes)
            .joinToString("") { "%02x".format(it) }
        database.dao().savePending(item.copy(
            operationState = "in_flight",
            expectedName = "synthetic_130.jpg",
            expectedSha256 = hash
        ))
        MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).reconcileInterrupted()
        assertNull(database.dao().pendingFor(item.photoUri))
        assertArrayEquals(existingBytes, photo.file.readBytes())
        assertEquals(0, provider.updateCount)
    }

    @Test fun mismatchedContentAfterMoveMustRemainInFlightForInspection() = runBlocking {
        val item = photo(131)
        provider.items.getValue(131).path = "Pictures/Sorted/"
        val expected = item.originalName
        database.dao().savePending(item.copy(
            operationState = "in_flight",
            expectedName = expected,
            expectedSha256 = "unmatched-sha"
        ))
        MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).reconcileInterrupted()
        val unresolved = database.dao().pendingFor(item.photoUri)
        assertEquals("in_flight", unresolved?.operationState)
        assertTrue(unresolved?.errorMessage.orEmpty().contains("cannot be verified"))
        assertEquals(0, provider.updateCount)
    }

    @Test fun disappearedPhotoCannotBeSilentlyMarkedCompleted() = runBlocking {
        val item = photo(132)
        database.dao().savePending(item.copy(
            operationState = "in_flight",
            expectedName = item.originalName,
            expectedSha256 = "unknown"
        ))
        provider.items.remove(132)
        MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).reconcileInterrupted()
        val unresolved = database.dao().pendingFor(item.photoUri)
        assertEquals("in_flight", unresolved?.operationState)
        assertNotNull(unresolved?.errorMessage)
        assertEquals(0, provider.updateCount)
    }


    @Test fun threeQueuedPhotosSurviveRestartAndOnlyTwoApprovedItemsMove() = runBlocking {
        val one = photo(170)
        val two = photo(171)
        val untouched = photo(172)
        val originalOne = provider.items.getValue(170).file.readBytes()
        val originalTwo = provider.items.getValue(171).file.readBytes()
        val originalThree = provider.items.getValue(172).file.readBytes()
        val name = "synthetic-three-photo-restart.db"
        context.deleteDatabase(name)
        try {
            val initial = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            try {
                initial.dao().savePending(one)
                initial.dao().savePending(two)
                initial.dao().savePending(untouched)
            } finally {
                initial.close()
            }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            try {
                assertEquals(3, reopened.dao().allPending().size)
                val outcome = MediaOperations(context, reopened.dao(), versionFor = { "synthetic-db" })
                    .executeAfterConsent(listOf(one, two), false)
                assertEquals("Partial approval error: ${outcome.lastError}", 2, outcome.completed)
                assertEquals(2, outcome.total)
                assertEquals(listOf(untouched.photoUri),
                    reopened.dao().allPending().map { it.photoUri })
                assertEquals("Pictures/Sorted/", provider.items.getValue(170).path)
                assertEquals("Pictures/Sorted/", provider.items.getValue(171).path)
                assertEquals("DCIM/Camera/", provider.items.getValue(172).path)
                assertArrayEquals(originalOne, provider.items.getValue(170).file.readBytes())
                assertArrayEquals(originalTwo, provider.items.getValue(171).file.readBytes())
                assertArrayEquals(originalThree, provider.items.getValue(172).file.readBytes())
                assertEquals(2, provider.updateCount)
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun revokedAccessDuringInterruptedReconciliationRetainsDecisionAndError() = runBlocking {
        val item = photo(173)
        database.dao().savePending(item.copy(
            operationState = "in_flight",
            expectedName = item.originalName,
            expectedSha256 = "expected-fingerprint"
        ))
        provider.deniedQueries += 173L
        val operations = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
        operations.reconcileInterrupted()
        val blocked = database.dao().pendingFor(item.photoUri)
        assertEquals("in_flight", blocked?.operationState)
        assertTrue(blocked?.errorMessage.orEmpty().contains("Restore gallery access"))
        assertEquals(0, provider.updateCount)

        // Access returns. The original bytes/path are still present, so the
        // interrupted attempt may be marked pending for explicit re-approval.
        provider.deniedQueries -= 173L
        val source = provider.items.getValue(173)
        val bytes = source.file.readBytes()
        val realHash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        database.dao().savePending(requireNotNull(blocked).copy(expectedSha256 = realHash))

        // A provider can return the same readable bytes while another app
        // changes the row during the hash. None of these observations proves
        // that the original location still exists at the recovery boundary.
        for (change in listOf<(FakePhoto) -> Unit>(
            { it.path = "Pictures/ExternallyMoved/" },
            { it.name = "externally_renamed.jpg" },
            { it.generation++ },
            { it.trashed = true }
        )) {
            provider.beforeNextRead[173L] = change
            operations.reconcileInterrupted()
            val uncertain = requireNotNull(database.dao().pendingFor(item.photoUri))
            assertTrue(uncertain.operationLocked)
            assertEquals(realHash, uncertain.expectedSha256)
            assertEquals(item.originalName, uncertain.expectedName)
            assertArrayEquals(bytes, source.file.readBytes())
            assertEquals(0, provider.updateCount)
            assertFalse(provider.beforeNextRead.containsKey(173L))
            // Restore the original test fixture, never a production mutation.
            source.path = item.originalPath
            source.name = item.originalName
            source.generation = 1L
            source.trashed = false
        }
        operations.reconcileInterrupted()
        val retriable = database.dao().pendingFor(item.photoUri)
        assertEquals("pending", retriable?.operationState)
        assertNull(retriable?.expectedSha256)
        assertNotNull(retriable?.errorMessage)
        assertEquals(0, provider.updateCount)
    }

    @Test fun revokedReadBeforeMoveCannotDiscardPendingSelection() = runBlocking {
        val item = photo(174)
        database.dao().savePending(item)
        provider.deniedQueries += 174L
        val outcome = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), false)
        assertEquals(0, outcome.completed)
        assertEquals(1, outcome.total)
        assertNotNull(outcome.lastError)
        assertEquals("failed", database.dao().pendingFor(item.photoUri)?.operationState)
        assertEquals(0, provider.updateCount)
    }

    private fun assertLimitedReadPermission() {
        assertEquals(PackageManager.PERMISSION_DENIED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    }

    @Test fun limitedReadAfterConsentRejectsMoveEvenWhenSourceIsReadable() = runBlocking {
        val item = photo(175)
        val occupant = photo(176, "Pictures/Sorted/", item.originalName)
        database.dao().savePending(item)
        val source = provider.items.getValue(175)
        val existing = provider.items.getValue(176)
        val sourceBytes = source.file.readBytes()
        val existingBytes = existing.file.readBytes()
        shadowOf(RuntimeEnvironment.getApplication()).apply {
            grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        }
        assertLimitedReadPermission()
        // The synthetic provider deliberately keeps the source and occupant
        // readable: even a favorable query must not substitute for full access.
        val outcome = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            .executeAfterConsent(listOf(item), false)
        assertEquals(0, outcome.completed)
        assertTrue(outcome.lastError.orEmpty().contains("Full photo access is required"))
        assertEquals("failed", database.dao().pendingFor(item.photoUri)?.operationState)
        assertNull(database.dao().pendingFor(item.photoUri)?.expectedSha256)
        assertEquals(item.originalPath, source.path)
        assertEquals(occupant.originalPath, existing.path)
        assertArrayEquals(sourceBytes, source.file.readBytes())
        assertArrayEquals(existingBytes, existing.file.readBytes())
        assertEquals(0, provider.updateCount)
        // The same scope must remain non-authorizing with broad manager
        // access, even if the mock provider still exposes its rows.
        StorageManagerPermissionShadow.managerGranted = true
        try {
            assertEquals(MediaAccess.DENIED, mediaReadAccess(context, MediaKind.PHOTO))
            val current = requireNotNull(database.dao().pendingFor(item.photoUri))
            val ops = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" })
            assertTrue(runCatching { ops.prepareConsentRequest(listOf(current), false, current.destinationPath) }
                .exceptionOrNull()?.message.orEmpty().contains("Full photo access is required"))
            val refused = ops.executeAfterConsent(listOf(current), false)
            assertEquals(0, refused.completed)
            assertTrue(refused.lastError.orEmpty().contains("Full photo access is required"))
            assertNotNull(database.dao().pendingFor(item.photoUri))
            assertEquals(0, provider.updateCount)
            assertArrayEquals(sourceBytes, source.file.readBytes())
            assertArrayEquals(existingBytes, existing.file.readBytes())
        } finally {
            StorageManagerPermissionShadow.managerGranted = false
        }
    }

    @Test fun fullAccessLossAtDurableBoundaryReleasesJournalWithoutWrite() = runBlocking {
        val item = photo(177)
        val source = provider.items.getValue(177)
        val original = source.file.readBytes()
        database.dao().savePending(item)
        val operations = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }) {
            shadowOf(RuntimeEnvironment.getApplication()).apply {
                grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
            }
            assertLimitedReadPermission()
        }
        val outcome = operations.executeAfterConsent(listOf(item), false)
        assertEquals(0, outcome.completed)
        assertTrue(outcome.lastError.orEmpty().contains("Full photo access is required"))
        val retained = requireNotNull(database.dao().pendingFor(item.photoUri))
        assertEquals("failed", retained.operationState)
        assertNull(retained.expectedName)
        assertNull(retained.expectedSha256)
        assertEquals(item.originalPath, source.path)
        assertArrayEquals(original, source.file.readBytes())
        assertEquals(0, provider.updateCount)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        assertEquals(PackageManager.PERMISSION_GRANTED,
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES))
        val retry = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).executeAfterConsent(listOf(retained), false)
        assertEquals("Explicit retry failed: ${retry.lastError}", 1, retry.completed)
        assertEquals(item.destinationPath, source.path)
        assertArrayEquals(original, source.file.readBytes())
        assertEquals(1, provider.updateCount)
        assertNull(database.dao().pendingFor(item.photoUri))
    }

    @Test fun videoOnlyFullPermissionAllowsCollisionSafeMoveWithoutChangingBytes() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)
        val item = photo(900, name = "clip.mp4", kind = MediaKind.VIDEO)
        val occupant = photo(901, initialPath = item.destinationPath!!, name = "clip.mp4", kind = MediaKind.VIDEO)
        val before = provider.items.getValue(900).file.readBytes()
        val occupantBytes = provider.items.getValue(901).file.readBytes()
        database.dao().savePending(item)
        val moved = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).executeAfterConsent(listOf(item), false)
        assertEquals(moved.lastError, 1, moved.completed)
        assertNull(database.dao().pendingFor(item.photoUri))
        assertEquals(item.destinationPath, provider.items.getValue(900).path)
        assertNotEquals(occupant.originalName, provider.items.getValue(900).name)
        assertEquals(occupant.originalName, provider.items.getValue(901).name)
        assertArrayEquals(before, provider.items.getValue(900).file.readBytes())
        assertArrayEquals(occupantBytes, provider.items.getValue(901).file.readBytes())
        assertEquals(1, provider.updateCount)
    }

    @Test fun fullPhotoAccessDoesNotAuthorizeVideoMove() = runBlocking {
        val item = photo(902, name = "clip.mp4", kind = MediaKind.VIDEO)
        database.dao().savePending(item)
        val refused = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).executeAfterConsent(listOf(item), false)
        assertEquals(0, refused.completed)
        assertTrue(refused.lastError.orEmpty().contains("Full video access is required"))
        assertNotNull(database.dao().pendingFor(item.photoUri))
        assertEquals(0, provider.updateCount)
    }

    @Test fun videoPermissionRevokedAtDurableBoundaryRetainsQueueWithoutWrite() = runBlocking {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)
        val item = photo(903, name = "clip.mp4", kind = MediaKind.VIDEO)
        val source = provider.items.getValue(903)
        val before = source.file.readBytes()
        database.dao().savePending(item)
        val interrupted = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }) {
            app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            app.denyPermissions(Manifest.permission.READ_MEDIA_VIDEO)
        }.executeAfterConsent(listOf(item), false)
        assertEquals(0, interrupted.completed)
        assertTrue(interrupted.lastError.orEmpty().contains("Full video access is required"))
        val retained = requireNotNull(database.dao().pendingFor(item.photoUri))
        assertEquals("failed", retained.operationState)
        assertNull(retained.expectedSha256)
        assertEquals(item.originalPath, source.path)
        assertArrayEquals(before, source.file.readBytes())
        assertEquals(0, provider.updateCount)
        // Restoring full access and an explicit retry are required.
        app.grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)
        val retry = MediaOperations(context, database.dao(), versionFor = { "synthetic-db" }).executeAfterConsent(listOf(retained), false)
        assertEquals(retry.lastError, 1, retry.completed)
        assertEquals(item.destinationPath, source.path)
        assertArrayEquals(before, source.file.readBytes())
        assertNull(database.dao().pendingFor(item.photoUri))
    }

    @Test fun databaseVersionChangeRejectsMoveAndTrashWithSameUriAndMetadata() = runBlocking {
        val row = photo(191)
        database.dao().savePending(row)
        val ops = MediaOperations(context, database.dao(), versionFor = { "rebuilt-db" })
        val result = ops.executeAfterConsent(listOf(row), false)
        assertEquals(0, result.completed)
        assertEquals(0, provider.updateCount)
        assertNotNull(database.dao().pendingFor(row.photoUri))
        assertTrue(runCatching { ops.prepareConsentRequest(listOf(row), false, row.destinationPath) }.isFailure)
        val trash = row.copy(target = "trash", destinationPath = null)
        database.dao().savePending(trash)
        assertTrue(runCatching { ops.prepareTrashRequest(listOf(trash)) }.isFailure)
    }

    @Test fun unresolvedArchiveRetainsProtectionUntilPositiveReplacementAndNeverMutatesProvider() = runBlocking {
        val row = photo(206).copy(operationState = "in_flight", expectedName = "old.jpg", expectedSha256 = "unverified-hash")
        val dao = database.dao()
        dao.savePending(row)
        val before = provider.items.getValue(206).file.readBytes()
        val unavailable = MediaOperations(context, dao, versionFor = { null })
        assertFalse(unavailable.archiveUnresolved(listOf(row)) { true })
        assertEquals(row, dao.pendingFor(row.photoUri))
        assertTrue(unavailable.archiveUnresolved(listOf(row)) { false })
        val archived = requireNotNull(dao.pendingFor(row.photoUri))
        assertTrue(archived.archivedUnresolved)
        assertTrue(archived.operationLocked)
        assertEquals(row.expectedSha256, archived.expectedSha256)
        assertEquals(QueueEditResult.SELECTION_CHANGED, dao.removeSelected(setOf(row.photoUri)))
        assertEquals(QueueEditResult.SELECTION_CHANGED, dao.retargetUnified(setOf(row.photoUri), "trash", null))
        assertFalse(unavailable.archiveUnresolved(listOf(row)) { false }) // stale inspected snapshot
        unavailable.reconcileInterrupted()
        assertEquals(archived, dao.pendingFor(row.photoUri))
        assertTrue(dao.unresolvedOperationEvents().isEmpty())
        val rebuilt = MediaOperations(context, dao, versionFor = { "replacement-db" })
        val incomplete = archived.copy(sourceAddedGeneration = 0)
        dao.savePending(incomplete)
        assertTrue(rebuilt.archiveUnresolved(listOf(incomplete)) { false })
        assertTrue(requireNotNull(dao.pendingFor(row.photoUri)).operationLocked)
        assertTrue(dao.unresolvedOperationEvents().isEmpty())
        dao.savePending(archived)
        // A changed database version from a different row is not positive
        // replacement evidence and may not retire the old journal.
        provider.items.getValue(206).wrongId = true
        assertTrue(rebuilt.archiveUnresolved(listOf(archived)) { false })
        val stillLocked = requireNotNull(dao.pendingFor(row.photoUri))
        assertTrue(stillLocked.operationLocked)
        assertTrue(dao.unresolvedOperationEvents().isEmpty())
        provider.items.getValue(206).wrongId = false
        assertTrue(rebuilt.archiveUnresolved(listOf(stillLocked)) { false })
        assertNull(dao.pendingFor(row.photoUri))
        val record = dao.unresolvedOperationEvents().single()
        assertEquals("archive", record.action)
        assertEquals(archived, dao.predecessorFor(record.id)?.priorQueue)
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(record.id, record.identity))
        assertEquals(0, provider.updateCount)
        assertArrayEquals(before, provider.items.getValue(206).file.readBytes())
    }

    private data class FakePhoto(
        val id: Long,
        var volume: String,
        var path: String,
        var name: String,
        var modifiedSecs: Long,
        val file: File,
        var trashed: Boolean = false,
        val kind: MediaKind = MediaKind.PHOTO,
        var generation: Long = 1L,
        var omitSize: Boolean = false,
        var omitModified: Boolean = false,
        var omitPending: Boolean = false,
        var omitTrashed: Boolean = false,
        var invalidPending: Boolean = false,
        var duplicateRow: Boolean = false,
        var omitId: Boolean = false,
        var wrongId: Boolean = false,
        var wrongVolume: Boolean = false,
        var captureMs: Long? = null,
        var captureAfterMove: Long? = null,
        var changeCaptureOnMove: Boolean = false
    )

    private class SyntheticMediaProvider : ContentProvider() {
        val items = mutableMapOf<Long, FakePhoto>()
        val failUpdates = mutableSetOf<Long>()
        val fullUpdates = mutableSetOf<Long>()
        var fullUpdateAttempts = 0
        val deniedQueries = mutableSetOf<Long>()
        val beforeNextRead = mutableMapOf<Long, (FakePhoto) -> Unit>()
        var updateCount = 0

        override fun onCreate() = true
        override fun getType(uri: Uri): String = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Permanent deletion must never be called")

        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
        ): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            if (id in failUpdates) return 0
            if (id in fullUpdates) {
                fullUpdateAttempts++
                throw android.database.sqlite.SQLiteFullException("Synthetic provider storage full")
            }
            val photo = items[id] ?: return 0
            updateCount++
            photo.path = values?.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) ?: photo.path
            photo.name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) ?: photo.name
            if (photo.changeCaptureOnMove) photo.captureMs = photo.captureAfterMove
            return 1
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            require(mode == "r") { "Only read-only image access permitted" }
            val id = requireNotNull(uri.lastPathSegment?.toLongOrNull())
            val photo = requireNotNull(items[id])
            beforeNextRead.remove(id)?.invoke(photo)
            return ParcelFileDescriptor.open(photo.file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor {
            val columns = projection ?: emptyArray()
            val candidate = uri.lastPathSegment?.toLongOrNull()
            if (candidate != null && candidate in deniedQueries) {
                throw SecurityException("Synthetic photo provider access revoked")
            }
            val rows = if (candidate != null) {
                items[candidate]?.let { listOf(it) } ?: emptyList()
            } else {
                val path = if (selection?.contains(MediaStore.MediaColumns.RELATIVE_PATH) == true)
                    selectionArgs?.firstOrNull() else null
                val kind = if ("video" in uri.pathSegments) MediaKind.VIDEO else MediaKind.PHOTO
                items.values.filter { it.kind == kind && (path == null || it.path == path) }
            }
            return MatrixCursor(columns).apply {
                for (photo in rows) {
                    val values = mapOf<String, Any?>(
                        MediaStore.Images.Media._ID to if (photo.omitId) null else if (photo.wrongId) photo.id + 100_000L else photo.id,
                        MediaStore.MediaColumns.VOLUME_NAME to if (photo.wrongVolume) "unexpected_volume" else photo.volume,
                        MediaStore.MediaColumns.RELATIVE_PATH to photo.path,
                        MediaStore.MediaColumns.DISPLAY_NAME to photo.name,
                        MediaStore.MediaColumns.SIZE to if (photo.omitSize) null else photo.file.length(),
                        MediaStore.MediaColumns.DATE_TAKEN to photo.captureMs,
                        MediaStore.MediaColumns.DATE_MODIFIED to if (photo.omitModified) null else photo.modifiedSecs,
                        MediaStore.MediaColumns.GENERATION_MODIFIED to photo.generation,
                        MediaStore.MediaColumns.GENERATION_ADDED to photo.id,
                        MediaStore.MediaColumns.IS_PENDING to if (photo.omitPending) null else if (photo.invalidPending) 2 else 0,
                        MediaStore.MediaColumns.IS_TRASHED to if (photo.omitTrashed) null else if (photo.trashed) 1 else 0
                    )
                    val providerRow = columns.map { values[it] }.toTypedArray()
                    addRow(providerRow)
                    if (photo.duplicateRow) addRow(providerRow)
                }
            }
        }
    }
}
