package com.marios.swipephotocleaner.data

import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Room tests run under a JVM Android shadow; real MediaStore/emulator flows remain M06. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrganizerDaoRobolectricTest {
    private lateinit var db: AppDatabase
    private val dao: OrganizerDao get() = db.dao()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
    }

    private fun pending(uri: String) = PendingDecision(
        photoUri = uri,
        target = "folder",
        destinationPath = "Pictures/Sorted/",
        originalPath = "DCIM/Camera/",
        sourceVolume = "external_primary",
        originalName = "synthetic.jpg",
        captureMs = 1720000000000L,
        modifiedMs = 1720000000000L
    )

    @Test fun exclusionSubtreeOverridesAreAtomicAndDoNotLeaveOrphanRules() = runBlocking {
        val root = "Pictures/"
        val branch = "Pictures/Family/"
        val nested = "Pictures/Family/Private/"
        val other = "DCIM/"
        dao.setFolderExcluded(root, true)
        dao.setFolderExcluded(other, true)
        dao.setFolderExcluded(branch, false)
        assertEquals(mapOf(root to true, branch to false, other to true),
            dao.allExclusions().asFolderRules())
        dao.setFolderExcluded(nested, true)
        assertEquals(false, dao.allExclusions().asFolderRules()[branch])
        assertEquals(true, dao.allExclusions().asFolderRules()[nested])
        dao.setFolderExcluded("pictures/FAMILY/", true)
        assertEquals(mapOf(root to true, other to true), dao.allExclusions().asFolderRules())
        dao.setFolderExcluded(branch, false)
        dao.setFolderExcluded(root, false)
        assertEquals(mapOf(other to true), dao.allExclusions().asFolderRules())
    }

    @Test fun reviewEditsRejectStaleMixedAndUnsafeSelectionsWithoutPartialChanges() = runBlocking {
        val first = pending("synthetic:first").copy(operationState = "failed",
            errorMessage = "prior failure", expectedName = "old.jpg")
        val second = pending("synthetic:second").copy(originalPath = "Pictures/Already/")
        val flight = pending("synthetic:flight").copy(operationState = "in_flight",
            expectedName = "journal.jpg", expectedSha256 = "dedicated hash")
        val trash = pending("synthetic:trash").copy(target = "trash", destinationPath = null)
        listOf(first, second, flight, trash).forEach { dao.savePending(it) }
        val original = dao.allPending().associateBy { it.photoUri }
        assertEquals(QueueEditResult.SAME_DESTINATION,
            dao.retargetSelected(setOf(first.photoUri, second.photoUri), "Pictures/Already/"))
        assertEquals(QueueEditResult.SELECTION_CHANGED,
            dao.retargetSelected(setOf(first.photoUri, flight.photoUri), "Pictures/New/"))
        assertEquals(QueueEditResult.SELECTION_CHANGED,
            dao.retargetSelected(setOf(first.photoUri, trash.photoUri), "Pictures/New/"))
        assertEquals(QueueEditResult.SELECTION_CHANGED,
            dao.removeSelected(setOf(first.photoUri, flight.photoUri)))
        assertEquals(QueueEditResult.SELECTION_CHANGED,
            dao.removeSelected(setOf(first.photoUri, "synthetic:missing")))
        assertEquals(original, dao.allPending().associateBy { it.photoUri })

        assertEquals(QueueEditResult.APPLIED,
            dao.retargetSelected(setOf(first.photoUri, second.photoUri), "Pictures/New/"))
        val changed = requireNotNull(dao.pendingFor(first.photoUri))
        assertEquals("Pictures/New/", changed.destinationPath)
        assertEquals("pending", changed.operationState)
        assertNull(changed.expectedName)
        assertNull(changed.errorMessage)
        assertEquals(first.originalPath, changed.originalPath)
        assertEquals(first.originalName, changed.originalName)
        assertEquals(flight, dao.pendingFor(flight.photoUri))
        assertEquals(trash, dao.pendingFor(trash.photoUri))
        // A bulk cleanup confirmation must bind exact rows, not just reused URIs.
        assertEquals(QueueEditResult.SELECTION_CHANGED,
            dao.removeSelected(setOf(first.photoUri, second.photoUri), listOf(first, second)))
        assertEquals(changed, dao.pendingFor(first.photoUri))
        assertEquals(QueueEditResult.APPLIED,
            dao.removeSelected(setOf(first.photoUri, second.photoUri),
                listOf(changed, requireNotNull(dao.pendingFor(second.photoUri)))))
        assertNull(dao.pendingFor(first.photoUri))
        assertNull(dao.pendingFor(second.photoUri))
        assertEquals(flight, dao.pendingFor(flight.photoUri))
    }

    /** Same existing test inventory; exercise real Room transitions, not the
     * provider or permission boundary. */
    private suspend fun repairJournalRoundTrip() {
        val source = com.marios.swipephotocleaner.core.RepairFileEvidence(
            "content://media/external_primary/images/media/24", 24, "external_primary",
            "Pictures/Fixture/", "20200701_223000_001.jpg",
            "/storage/emulated/0/Pictures/Fixture/20200701_223000_001.jpg", "image/jpeg",
            "version", 12, 14, 1797092526000, 1625178600125, 1797092526000,
            921, 43, 106562, 1797092526032, "a".repeat(64))
        val date = com.marios.swipephotocleaner.core.RepairRecoveryPlan(source, 1593642600125, 1797092524032)
        val initial = RepairJournalEntry.prepared("repair-date", date, 1)
        observeRepairJournalTransitions(initial)
        prepareRepairJournalBoundary(source, initial)
        verifyUnresolvedRepairFences(source)
        verifyTimestampJournalTransitions(source, date, initial)
        verifyStartupPreparedClosure(initial)
        verifyReindexJournalTransitions(source, date, initial)
        val rename = verifyRenameJournalTransitions(source)
        verifyUncertainRenameFence(source, initial, rename)
    }

    private suspend fun observeRepairJournalTransitions(initial: RepairJournalEntry) {
        // Observe actual Room invalidations, not just independent EXISTS
        // queries. Keep the collector alive through every stage transition.
        coroutineScope {
            val observed = Channel<Boolean>(Channel.UNLIMITED)
            val subscription = launch(Dispatchers.IO) {
                dao.observeUnresolvedRepairJournal().distinctUntilChanged().collect { observed.send(it) }
            }
            suspend fun expect(value: Boolean) {
                assertEquals(value, withTimeout(10_000) { observed.receive() })
                assertEquals(value, dao.hasUnresolvedRepairJournal())
            }
            val probe = initial.copy(operationId = "repair-observer-prepared")
            val unknown = initial.copy(operationId = "repair-observer-unknown", stage = "UNKNOWN")
            try {
                expect(false)
                assertTrue(dao.prepareRepairJournal(probe))
                expect(true)
                assertTrue(dao.closeObservedUnstartedRepair(probe, 2))
                expect(false)
                assertTrue(dao.insertRepairJournal(unknown) != -1L)
                expect(true)
                assertFalse(dao.closeObservedUnstartedRepair(unknown, 3))
                assertEquals(unknown, dao.repairJournalFor(unknown.operationId))
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = ?",
                        arrayOf(unknown.operationId))
                }
                expect(false)
            } finally {
                subscription.cancelAndJoin()
                observed.close()
            }
        }
    }

    private suspend fun prepareRepairJournalBoundary(source: com.marios.swipephotocleaner.core.RepairFileEvidence, initial: RepairJournalEntry) {
        assertFalse(dao.prepareRepairJournal(initial.copy(sha256 = "bad")))
        dao.savePending(pending(source.uri))
        assertFalse(dao.prepareRepairJournal(initial))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.prepareRepairJournal(initial))
        assertEquals(initial, dao.repairJournalFor(initial.operationId))
        assertFalse(dao.advanceRepairJournal(initial.operationId, "PREPARED", "TOUCH_INTENT", 2,
            expectedRow = initial.copy(createdAtMs = 2L, updatedAtMs = 2L)))
        assertEquals(initial, dao.repairJournalFor(initial.operationId))
        assertTrue(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.prepareRepairJournal(initial.copy(operationId = "other")))
    }

    private suspend fun verifyUnresolvedRepairFences(source: com.marios.swipephotocleaner.core.RepairFileEvidence) {
        val protectedRow = pending(source.uri)
        val protectedAnchor = SortProgress("pair:repair-protected", 200L, source.rowId, source.volume)
        val unrelatedAnchor = protectedAnchor.copy(anchorId = source.rowId + 1)
        val unrelatedUri = "synthetic:repair-fence-unrelated"
        val protectedEvent = event(source.uri, "keep")
        val unrelatedEvent = event(unrelatedUri, "keep")
        assertTrue(dao.hasUnresolvedRepairFor(source.uri))
        assertTrue(dao.hasUnresolvedRepairAnchor(source.rowId, null))
        assertTrue(dao.hasUnresolvedRepairAnchor(source.rowId, source.volume))
        assertFalse(dao.hasUnresolvedRepairAnchor(source.rowId, "other"))
        assertEquals(listOf(source.uri), dao.dateRefreshProtectedUris(listOf(source.uri, unrelatedUri)))
        assertFalse(dao.queueAndAdvance(protectedRow, unrelatedAnchor))
        assertFalse(dao.keepAndAdvance(KeepReview(source.uri), unrelatedAnchor))
        assertFalse(dao.recordDecision(protectedEvent, null))
        assertFalse(dao.recordDecisionSet(listOf(unrelatedEvent, protectedEvent), emptyList()))
        assertFalse(dao.correctDecisionSet(listOf(protectedEvent), emptyList(), emptyMap(), emptyMap()))
        assertFalse(dao.correctDecisionSet(listOf(unrelatedEvent), emptyList(), emptyMap(), emptyMap(),
            includedSourcePaths = mapOf(unrelatedUri to "Pictures/Fixture/"),
            requiredOutsideSurvivors = listOf(mapOf(source.uri to source.folder))))
        assertTrue(runCatching { dao.saveProgress(protectedAnchor) }.isFailure)
        assertTrue(runCatching { dao.saveProgress(protectedAnchor.copy(anchorVolume = null)) }.isFailure)
        assertNull(dao.progressFor(protectedAnchor.modeKey))
        assertNull(dao.activeEventFor(unrelatedUri))
        assertNull(dao.pendingFor(source.uri))
        assertNull(dao.keptFor(source.uri))
        // Unaffected local work need not be discarded or blocked.
        dao.saveProgress(unrelatedAnchor)
        assertEquals(unrelatedAnchor, dao.progressFor(unrelatedAnchor.modeKey))
        assertTrue(dao.recordDecision(unrelatedEvent, null))
        val unrelatedActive = requireNotNull(dao.activeEventFor(unrelatedUri))
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(unrelatedActive.id, unrelatedActive.identity))
        assertNull(dao.keptFor(unrelatedUri))
        assertNull(dao.activeEventFor(unrelatedUri))
    }

    private suspend fun verifyTimestampJournalTransitions(source: com.marios.swipephotocleaner.core.RepairFileEvidence, date: com.marios.swipephotocleaner.core.RepairRecoveryPlan, initial: RepairJournalEntry) {
        assertFalse(dao.advanceRepairJournal(initial.operationId, "PREPARED", "VERIFIED", 2))
        assertFalse(dao.advanceRepairJournal(initial.operationId, "PREPARED", "RENAME_INTENT", 2))
        // Low-level writes simulate a stale/concurrent or legacy local state;
        // the journal transaction itself must refuse each forward boundary.
        val rogue = initial.copy(operationId = "unexpected-second-repair")
        assertTrue(dao.insertRepairJournal(rogue) != -1L)
        assertFalse(dao.advanceRepairJournal(initial.operationId, "PREPARED", "TOUCH_INTENT", 2))
        assertEquals(initial, dao.repairJournalFor(initial.operationId))
        db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = 'unexpected-second-repair'")
        val stages = listOf("PREPARED", "TOUCH_INTENT", "FIRST_SCAN_INTENT", "FIRST_SCAN_RETURNED",
            "RESTORE_INTENT", "RESTORE_SCAN_INTENT", "RESTORE_SCAN_RETURNED", "VERIFIED")
        for (index in 0 until stages.lastIndex) {
            val from = stages[index]
            val to = stages[index + 1]
            val now = index + 2L
            val unchangedJournal = dao.repairJournalFor(initial.operationId)
            val conflicting = pending(source.uri)
            dao.savePending(conflicting)
            assertFalse(dao.advanceRepairJournal(initial.operationId, from, to, now))
            assertEquals(unchangedJournal, dao.repairJournalFor(initial.operationId))
            assertEquals(conflicting, dao.pendingFor(source.uri))
            dao.removePending(listOf(source.uri))
            assertTrue(dao.advanceRepairJournal(initial.operationId, from, to, now))
            assertFalse(dao.advanceRepairJournal(initial.operationId, from, to, now))
            val observed = requireNotNull(dao.repairJournalFor(initial.operationId))
            assertEquals(initial.copy(stage = to, updatedAtMs = now), observed)
            assertEquals(date, observed.plan())
        }
        assertFalse(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.hasUnresolvedRepairFor(source.uri))
        assertFalse(dao.hasUnresolvedRepairAnchor(source.rowId, source.volume))
        assertFalse(dao.prepareRepairJournal(initial))
    }

    private suspend fun verifyStartupPreparedClosure(initial: RepairJournalEntry) {
        // Startup closure is a separate exact singleton transaction, not
        // the general active-attempt UNCHANGED transition.
        val unstarted = initial.copy(operationId = "startup-prepared", createdAtMs = 10, updatedAtMs = 10)
        assertTrue(dao.prepareRepairJournal(unstarted))
        assertFalse(dao.closeObservedUnstartedRepair(unstarted.copy(updatedAtMs = 11), 12))
        assertFalse(dao.closeObservedUnstartedRepair(unstarted, 9))
        val secondPrepared = unstarted.copy(operationId = "startup-second")
        assertTrue(dao.insertRepairJournal(secondPrepared) != -1L)
        assertFalse(dao.closeObservedUnstartedRepair(unstarted, 11))
        assertEquals(unstarted, dao.repairJournalFor(unstarted.operationId))
        assertEquals(secondPrepared, dao.repairJournalFor(secondPrepared.operationId))
        db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = 'startup-second'")
        val otherIntent = secondPrepared.copy(stage = "TOUCH_INTENT", updatedAtMs = 11)
        assertTrue(dao.insertRepairJournal(otherIntent) != -1L)
        assertFalse(dao.closeObservedUnstartedRepair(unstarted, 12))
        assertFalse(dao.closeObservedUnstartedRepair(otherIntent, 12))
        assertEquals(unstarted, dao.repairJournalFor(unstarted.operationId))
        assertEquals(otherIntent, dao.repairJournalFor(otherIntent.operationId))
        db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = 'startup-second'")
        assertTrue(dao.closeObservedUnstartedRepair(unstarted, 11))
        assertEquals(unstarted.copy(stage = "UNCHANGED", updatedAtMs = 11),
            dao.repairJournalFor(unstarted.operationId))
        assertFalse(dao.closeObservedUnstartedRepair(unstarted, 12))
        assertFalse(dao.hasUnresolvedRepairJournal())

    }

    private suspend fun verifyReindexJournalTransitions(source: com.marios.swipephotocleaner.core.RepairFileEvidence, date: com.marios.swipephotocleaner.core.RepairRecoveryPlan, initial: RepairJournalEntry) {
        val reindex = date.copy(temporaryMtimeMs = null)
        val fingerprint = "v1:" + "a".repeat(64)
        // A legacy PREPARED row can still close without making a write claim.
        val legacyPrepared = RepairJournalEntry.prepared("startup-legacy-prepared", reindex, 10)
        assertTrue(dao.insertRepairJournal(legacyPrepared) != -1L)
        assertTrue(dao.closeObservedUnstartedRepair(legacyPrepared, 11))
        assertEquals(legacyPrepared.copy(stage = "UNCHANGED", updatedAtMs = 11),
            dao.repairJournalFor(legacyPrepared.operationId))
        assertFalse(dao.hasUnresolvedRepairJournal())
        val refresh = RepairJournalEntry.prepared("repair-reindex", reindex, 10, fingerprint)
        assertFalse(dao.prepareRepairJournal(refresh.copy(reindexReturnedGeneration = 15)))
        assertFalse(dao.prepareRepairJournal(refresh.copy(reindexEvidenceFingerprint = null)))
        assertFalse(dao.prepareRepairJournal(refresh.copy(reindexEvidenceFingerprint = "v2:" + "a".repeat(64))))
        assertFalse(dao.prepareRepairJournal(initial.copy(operationId = "wrong-strategy", reindexEvidenceFingerprint = fingerprint)))
        val legacy = refresh.copy(operationId = "legacy-reindex-returned", stage = "REINDEX_RETURNED",
            reindexEvidenceFingerprint = null)
        assertTrue(dao.insertRepairJournal(legacy) != -1L)
        assertFalse(dao.advanceRepairJournal(legacy.operationId, "REINDEX_RETURNED", "VERIFIED", 11))
        assertTrue(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.prepareRepairJournal(refresh))
        // Remove only this deliberately inserted test row.
        db.openHelper.writableDatabase.execSQL("DELETE FROM repair_journal WHERE operationId = 'legacy-reindex-returned'")
        assertTrue(dao.prepareRepairJournal(refresh))
        assertEquals(refresh, dao.repairJournalFor(refresh.operationId))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "PREPARED", "TOUCH_INTENT", 11))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "PREPARED", "RENAME_INTENT", 11))
        dao.savePending(pending(source.uri))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "PREPARED", "REINDEX_INTENT", 11))
        assertEquals(refresh, dao.repairJournalFor(refresh.operationId))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.advanceRepairJournal(refresh.operationId, "PREPARED", "REINDEX_INTENT", 11))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "VERIFIED", 12))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "FIRST_SCAN_INTENT", 12))
        assertTrue(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "REINDEX_RETURNED", 12))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "REINDEX_RETURNED", 12, 13))
        val intent = requireNotNull(dao.repairJournalFor(refresh.operationId))
        assertNull(intent.reindexReturnedGeneration)
        assertFalse(dao.closeObservedReturnedReindex(intent, 12))
        dao.savePending(pending(source.uri))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "REINDEX_RETURNED", 12, 15))
        assertEquals(intent, dao.repairJournalFor(refresh.operationId))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.advanceRepairJournal(refresh.operationId, "REINDEX_INTENT", "REINDEX_RETURNED", 12, 15))
        assertTrue(dao.hasUnresolvedRepairJournal())
        val returned = requireNotNull(dao.repairJournalFor(refresh.operationId))
        assertEquals(reindex, returned.plan())
        assertEquals(15L, returned.reindexReturnedGeneration)
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_RETURNED", "VERIFIED", 13, 16))
        assertFalse(dao.closeObservedReturnedReindex(returned.copy(reindexReturnedGeneration = null), 13))
        assertFalse(dao.closeObservedReturnedReindex(returned.copy(reindexReturnedGeneration = 16), 13))
        assertFalse(dao.closeObservedReturnedReindex(returned.copy(reindexEvidenceFingerprint = "v1:" + "b".repeat(64)), 13))
        assertFalse(dao.closeObservedReturnedReindex(returned, 11))
        // A legacy or concurrent local decision cannot be silently invalidated.
        dao.savePending(pending(source.uri))
        assertFalse(dao.closeObservedReturnedReindex(returned, 13))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_RETURNED", "VERIFIED", 13))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.closeObservedReturnedReindex(returned, 13))
        assertEquals(returned.copy(stage = "VERIFIED", updatedAtMs = 13), dao.repairJournalFor(refresh.operationId))
        assertFalse(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.closeObservedReturnedReindex(returned, 14))
        assertFalse(dao.advanceRepairJournal(refresh.operationId, "REINDEX_RETURNED", "VERIFIED", 14))
    }

    private suspend fun verifyRenameJournalTransitions(source: com.marios.swipephotocleaner.core.RepairFileEvidence): RepairJournalEntry {
        val burst = com.marios.swipephotocleaner.core.RepairRecoveryPlan(source,
            targetName = "20200701_223000_001_saved.jpg")
        val rename = RepairJournalEntry.prepared("repair-burst", burst, 10)
        assertTrue(dao.prepareRepairJournal(rename))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "PREPARED", "TOUCH_INTENT", 11))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "PREPARED", "RENAME_INTENT", 9))
        dao.savePending(pending(source.uri))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "PREPARED", "RENAME_INTENT", 11))
        assertEquals(rename, dao.repairJournalFor(rename.operationId))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.advanceRepairJournal(rename.operationId, "PREPARED", "RENAME_INTENT", 11))
        val renameIntent = requireNotNull(dao.repairJournalFor(rename.operationId))
        val renameProof = "rename-v1:" + "a".repeat(64) + ":" + (source.rowId + 1)
        assertFalse(dao.advanceRepairJournal(rename.operationId, "RENAME_INTENT", "VERIFIED", 12))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "RENAME_INTENT", "RENAME_RETURNED", 12))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "RENAME_INTENT", "RENAME_RETURNED", 12,
            returnedRenameEvidence = "invalid"))
        assertFalse(dao.closeObservedReturnedRename(renameIntent, 12))
        dao.savePending(pending(source.uri))
        assertFalse(dao.advanceRepairJournal(rename.operationId, "RENAME_INTENT", "RENAME_RETURNED", 12,
            returnedRenameEvidence = renameProof))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.advanceRepairJournal(rename.operationId, "RENAME_INTENT", "RENAME_RETURNED", 12,
            returnedRenameEvidence = renameProof))
        val returnedRename = requireNotNull(dao.repairJournalFor(rename.operationId))
        assertEquals(renameIntent.copy(stage = "RENAME_RETURNED", updatedAtMs = 12, renameReturnedEvidence = renameProof), returnedRename)
        assertFalse(dao.closeObservedReturnedRename(returnedRename.copy(renameReturnedEvidence = null), 13))
        assertFalse(dao.closeObservedReturnedRename(returnedRename.copy(renameReturnedEvidence = renameProof.replace("a", "b")), 13))
        dao.savePending(pending(source.uri))
        assertFalse(dao.closeObservedReturnedRename(returnedRename, 13))
        dao.removePending(listOf(source.uri))
        assertTrue(dao.closeObservedReturnedRename(returnedRename, 13))
        assertEquals(returnedRename.copy(stage = "VERIFIED", updatedAtMs = 13), dao.repairJournalFor(rename.operationId))
        assertFalse(dao.closeObservedReturnedRename(returnedRename, 14))
        return rename
    }

    private suspend fun verifyUncertainRenameFence(source: com.marios.swipephotocleaner.core.RepairFileEvidence, initial: RepairJournalEntry, rename: RepairJournalEntry) {
        val protectedAnchor = SortProgress("pair:repair-protected", 200L, source.rowId, source.volume)
        val unrelatedAnchor = protectedAnchor.copy(anchorId = source.rowId + 1)
        val protectedEvent = event(source.uri, "keep")
        // Separately retain an intent-only attempt as unresolved, even with a conflict.
        val uncertainRename = rename.copy(operationId = "repair-burst-uncertain")
        assertTrue(dao.prepareRepairJournal(uncertainRename))
        assertTrue(dao.advanceRepairJournal(uncertainRename.operationId, "PREPARED", "RENAME_INTENT", 11))
        val uncertainIntent = dao.repairJournalFor(uncertainRename.operationId)
        dao.savePending(pending(source.uri))
        assertFalse(dao.advanceRepairJournal(uncertainRename.operationId, "RENAME_INTENT", "VERIFIED", 12))
        assertEquals(uncertainIntent, dao.repairJournalFor(uncertainRename.operationId))
        // Even in conflict, retaining uncertainty must not require a grant
        // or modify an unrelated or conflicting local decision.
        assertTrue(dao.advanceRepairJournal(uncertainRename.operationId, "RENAME_INTENT", "UNRESOLVED", 12))
        assertNotNull(dao.pendingFor(source.uri))
        dao.removePending(listOf(source.uri))
        assertFalse(dao.advanceRepairJournal(uncertainRename.operationId, "UNRESOLVED", "VERIFIED", 13))
        assertEquals(listOf(uncertainRename.copy(stage = "UNRESOLVED", updatedAtMs = 12)),
            dao.unresolvedRepairJournals())
        assertFalse(dao.prepareRepairJournal(initial.copy(operationId = "third")))
        // An unknown persisted stage must keep the global repair fence closed.
        db.openHelper.writableDatabase.execSQL("UPDATE repair_journal SET stage = 'UNKNOWN' WHERE operationId = 'repair-burst-uncertain'")
        assertTrue(dao.hasUnresolvedRepairJournal())
        assertFalse(dao.prepareRepairJournal(initial.copy(operationId = "fourth")))
        assertTrue(dao.hasUnresolvedRepairFor(source.uri))
        assertFalse(dao.recordDecision(protectedEvent, null))
        assertTrue(runCatching { dao.saveProgress(protectedAnchor) }.isFailure)
        assertEquals(unrelatedAnchor, dao.progressFor(unrelatedAnchor.modeKey))
        assertEquals(initial.copy(stage = "VERIFIED", updatedAtMs = 8), dao.repairJournalFor(initial.operationId))
    }

    @Test fun interruptedReceiptDoesNotAuthorizeOrModifyPendingRows() = runBlocking {
        repairJournalRoundTrip()
        val queued = pending("synthetic:unattempted")
        val flight = pending("synthetic:uncertain").copy(operationState = "in_flight")
        dao.savePending(queued)
        dao.savePending(flight)
        val running = BatchReceipt(batchId = "lost-process", isTrash = false,
            total = 3, processed = 1, verified = 1)
        dao.saveBatchReceipt(running)
        MediaBatchRuntime.markInterruptedIfIdle(dao)
        val receipt = requireNotNull(dao.lastBatchReceipt())
        assertEquals("interrupted", receipt.status)
        assertEquals(1, receipt.verified)
        assertEquals(3, receipt.total)
        assertEquals(queued, dao.pendingFor(queued.photoUri))
        assertEquals(flight, dao.pendingFor(flight.photoUri))
        assertNull(MediaBatchRuntime.consume(null))

        // Date Repair must not invalidate a pending/Keep/event/cursor identity.
        assertTrue(dao.hasDateRefreshConflict(queued.photoUri, 10, "external_primary"))
        assertTrue(dao.hasDateRefreshConflict(flight.photoUri, 11, "external_primary"))
        val keep = "synthetic:kept"
        dao.markKept(KeepReview(keep))
        assertTrue(dao.hasDateRefreshConflict(keep, 12, "external_primary"))
        for (state in listOf("active", "processed", "processed_revisited", "unresolved", "undone", "invalid", "revisited")) {
            val uri = "synthetic:event-$state"
            dao.insertEvent(event(uri, "keep").copy(state = state))
            assertEquals(state in listOf("active", "processed", "processed_revisited", "unresolved"),
                dao.hasDateRefreshConflict(uri, 13, "external_primary"))
        }
        dao.saveProgress(SortProgress("pair:date-a", 123, 14, "external_primary"))
        dao.saveProgress(SortProgress("pair:date-b", 456, 15, null))
        assertTrue(dao.hasDateRefreshConflict("synthetic:anchor", 14, "external_primary"))
        assertFalse(dao.hasDateRefreshConflict("synthetic:anchor", 14, "other"))
        assertTrue(dao.hasDateRefreshConflict("synthetic:legacy-anchor", 15, "other"))
        assertFalse(dao.hasDateRefreshConflict("synthetic:unrelated", 16, "external_primary"))
        val checkedUris = listOf(queued.photoUri, flight.photoUri, keep, "synthetic:unrelated") +
            listOf("active", "processed", "processed_revisited", "unresolved", "undone", "invalid", "revisited")
                .map { "synthetic:event-$it" }
        val protected = dao.dateRefreshProtectedUris(checkedUris).toSet()
        assertEquals(checkedUris.filter { dao.hasDateRefreshConflict(it, 16, "external_primary") }.toSet(), protected)
        assertTrue(dao.dateRefreshProtectedUris(listOf("synthetic:missing")).isEmpty())
        val anchors = dao.dateRefreshProtectedAnchors(listOf(14L, 15L, 16L))
        assertEquals(setOf(dao.progressFor("pair:date-a"), dao.progressFor("pair:date-b")), anchors.toSet())
        for (id in 14L..16L) for (volume in listOf("external_primary", "other"))
            assertEquals(dao.hasDateRefreshConflict("synthetic:unrelated", id, volume),
                anchors.any { it.anchorId == id && (it.anchorVolume == null || it.anchorVolume == volume) })
        val revision = MediaBatchRuntime.mediaRevision.value
        try {
            MediaBatchRuntime.awaitingConsent.value = setOf(queued.photoUri)
            assertNull(MediaBatchRuntime.reserveIndexRefresh())
            MediaBatchRuntime.awaitingConsent.value = emptySet()
            val indexId = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
            try {
                assertTrue(MediaBatchRuntime.busy.value)
                assertNull(MediaBatchRuntime.reserveIndexRefresh())
                assertNull(MediaBatchRuntime.consume(null))
                MediaBatchRuntime.finish("wrong-owner", "ignored")
                assertTrue(MediaBatchRuntime.busy.value)
                assertEquals(revision, MediaBatchRuntime.mediaRevision.value)
            } finally { MediaBatchRuntime.finish(indexId, "test-only outcome") }
            assertFalse(MediaBatchRuntime.busy.value)
            assertEquals(revision + 1, MediaBatchRuntime.mediaRevision.value)
            val lateOwner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
            val lateToken = requireNotNull(MediaBatchRuntime.beginIndexRequest(lateOwner))
            try {
                assertNull(MediaBatchRuntime.beginIndexRequest(lateOwner))
                assertNull(MediaBatchRuntime.beginIndexRequest("wrong-owner"))
                MediaBatchRuntime.finish(lateOwner, "test timeout", success = true)
                assertTrue(MediaBatchRuntime.busy.value)
                assertTrue(MediaBatchRuntime.indexCompletionPending.value)
                assertFalse(requireNotNull(MediaBatchRuntime.result.value).success)
                assertEquals(revision + 2, MediaBatchRuntime.mediaRevision.value)
                assertNull(MediaBatchRuntime.reserveIndexRefresh())
                MediaBatchRuntime.completeIndexRequest(lateOwner, "wrong-token")
                MediaBatchRuntime.finish(lateOwner, "duplicate finish")
                assertTrue(MediaBatchRuntime.busy.value)
                assertEquals(revision + 2, MediaBatchRuntime.mediaRevision.value)
                MediaBatchRuntime.completeIndexRequest(lateOwner, lateToken)
                assertFalse(MediaBatchRuntime.busy.value)
                assertFalse(MediaBatchRuntime.indexCompletionPending.value)
                assertFalse(requireNotNull(MediaBatchRuntime.result.value).success)
                assertEquals(revision + 3, MediaBatchRuntime.mediaRevision.value)
                val nextOwner = requireNotNull(MediaBatchRuntime.reserveIndexRefresh())
                try {
                    MediaBatchRuntime.completeIndexRequest(lateOwner, lateToken)
                    assertTrue(MediaBatchRuntime.busy.value)
                    val token = requireNotNull(MediaBatchRuntime.beginIndexRequest(nextOwner))
                    MediaBatchRuntime.completeIndexRequest(nextOwner, token)
                    assertTrue(MediaBatchRuntime.busy.value)
                    assertFalse(MediaBatchRuntime.indexCompletionPending.value)
                } finally { MediaBatchRuntime.finish(nextOwner, "test completed") }
                assertEquals(revision + 4, MediaBatchRuntime.mediaRevision.value)
            } finally {
                MediaBatchRuntime.completeIndexRequest(lateOwner, lateToken)
                MediaBatchRuntime.finish(lateOwner, "test cleanup")
            }
        } finally { MediaBatchRuntime.awaitingConsent.value = emptySet() }
        assertEquals(queued, dao.pendingFor(queued.photoUri))
        assertEquals(flight, dao.pendingFor(flight.photoUri))
        assertEquals(receipt, dao.lastBatchReceipt())

        val dateUris = listOf("synthetic:date-selected", "synthetic:date-outside")
        val move = dateUris.map { uri -> MoveDateEvidence(uri, "v", 1, "a".repeat(64),
            100L, 200L, 300L, 400L, "UTC", 500L) }
        val duplicate = dateUris.map { uri -> DuplicateDateEvidence(uri, "v", 1, "b".repeat(64),
            "100,200", false, 500L) }
        move.forEach { dao.saveMoveDateEvidence(it) }
        duplicate.forEach { dao.saveDuplicateDateEvidence(it) }
        assertEquals(listOf(move.first()), dao.moveDateEvidenceForUris(listOf(dateUris.first(), "missing")))
        assertEquals(listOf(duplicate.first()), dao.duplicateDateEvidenceForUris(listOf(dateUris.first(), "missing")))
        assertTrue(dao.moveDateEvidenceForUris(listOf("missing")).isEmpty())
        assertTrue(dao.duplicateDateEvidenceForUris(listOf("missing")).isEmpty())
        assertEquals(move.toSet(), dao.allMoveDateEvidence().toSet())
        assertEquals(duplicate.toSet(), dao.allDuplicateDateEvidence().toSet())
    }

    @Test fun largePendingRemovalIsChunkedAndLeavesUnselectedRows() = runBlocking {
        val uris = (1..2201).map { "content://media/external_primary/images/media/$it" }
        val untouched = pending("content://media/external_primary/images/media/9999")
        db.withTransaction {
            uris.forEach { dao.savePending(pending(it)) }
            dao.savePending(untouched)
        }
        dao.removePending(uris)
        assertEquals(listOf(untouched), dao.allPending())
        dao.removePending(emptyList())
        assertEquals(untouched, dao.pendingFor(untouched.photoUri))
    }

    @Test fun queuedPhotoAndCursorCommitTogetherAndDuplicateCannotOverwrite() = runBlocking {
        val item = pending("content://media/external/images/media/1")
        val first = SortProgress("pair:1", 200L, 2L)
        assertTrue(dao.queueAndAdvance(item, first))
        assertEquals(item, dao.pendingFor(item.photoUri))
        assertEquals(first, dao.progressFor(first.modeKey))
        assertFalse(dao.queueAndAdvance(
            item.copy(destinationPath = "Pictures/Elsewhere/"), SortProgress("pair:1", 100L, 1L)
        ))
        assertEquals(item, dao.pendingFor(item.photoUri))
        assertEquals(first, dao.progressFor(first.modeKey))
    }

    @Test fun inFlightUndoNeverRemovesDecisionOrChangesCursor() = runBlocking {
        val item = pending("content://media/external/images/media/2")
        val cursor = SortProgress("pair:1", 200L, 2L)
        assertTrue(dao.queueAndAdvance(item, cursor))
        dao.savePending(item.copy(operationState = "in_flight", expectedSha256 = "test"))
        assertFalse(dao.undoAndRestore(item.photoUri, false, SortProgress("pair:1", 300L, 3L), cursor))
        assertEquals("in_flight", dao.pendingFor(item.photoUri)?.operationState)
        assertEquals(cursor, dao.progressFor("pair:1"))
    }

    @Test fun pendingUndoIsAtomicAndCannotRepeat() = runBlocking {
        val item = pending("content://media/external/images/media/3")
        val committed = SortProgress("pair:1", 100L, 1L)
        assertTrue(dao.queueAndAdvance(item, committed))
        val restored = SortProgress("pair:1", 300L, 3L)
        assertTrue(dao.undoAndRestore(item.photoUri, false, restored, committed))
        assertNull(dao.pendingFor(item.photoUri))
        assertEquals(restored, dao.progressFor("pair:1"))
        assertFalse(dao.undoAndRestore(item.photoUri, false, SortProgress("pair:1", 500L, 5L), committed))
        assertEquals(restored, dao.progressFor("pair:1"))
    }

    @Test fun keepIsIdempotentAndMissingKeepCannotMoveCursor() = runBlocking {
        val review = KeepReview("content://media/external/images/media/4")
        val keptCursor = SortProgress("keep-trash", 200L, 2L)
        assertTrue(dao.keepAndAdvance(review, keptCursor))
        assertFalse(dao.keepAndAdvance(review, SortProgress("keep-trash", 100L, 1L)))
        assertEquals(keptCursor, dao.progressFor("keep-trash"))

        val originalCursor = SortProgress("keep-trash", 300L, 3L)
        assertTrue(dao.undoAndRestore(review.photoUri, true, originalCursor, keptCursor))
        assertNull(dao.keptFor(review.photoUri))
        assertEquals(originalCursor, dao.progressFor("keep-trash"))
        assertFalse(dao.undoAndRestore(review.photoUri, true, SortProgress("keep-trash", 500L, 5L), keptCursor))
        assertEquals(originalCursor, dao.progressFor("keep-trash"))
    }

    @Test fun globalQueueCannotDuplicateAcrossDifferentFolderPairs() = runBlocking {
        val item = pending("content://media/external/images/media/5")
        assertTrue(dao.queueAndAdvance(item, SortProgress("pair:1", 300L, 3L)))
        assertFalse(dao.queueAndAdvance(item.copy(destinationPath = "Pictures/Second/"),
            SortProgress("pair:2", 200L, 2L)))
        assertEquals("Pictures/Sorted/", dao.pendingFor(item.photoUri)?.destinationPath)
        assertNull(dao.progressFor("pair:2"))
    }

    @Test fun queuedDecisionSurvivesClosingAndReopeningDiskDatabase() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "restart-queue-test.db"
        context.deleteDatabase(name)
        try {
            val first = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            val item = pending("content://media/external/images/media/6")
            val cursor = SortProgress("pair:9", 123L, 9L)
            try {
                assertTrue(first.dao().queueAndAdvance(item, cursor))
            } finally {
                first.close()
            }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            try {
                assertEquals(item, reopened.dao().pendingFor(item.photoUri))
                assertEquals(cursor, reopened.dao().progressFor("pair:9"))
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun undoCannotRewindCursorAfterBrowsingElsewhere() = runBlocking {
        val uri = "content://media/external/images/media/7"
        val item = pending(uri)
        val committed = SortProgress("pair:7", 200L, 2L)
        val prior = SortProgress("pair:7", 300L, 3L)
        assertTrue(dao.queueAndAdvance(item, committed))
        val browsed = SortProgress("pair:7", 100L, 1L)
        dao.saveProgress(browsed)
        assertFalse(dao.undoAndRestore(uri, false, prior, committed))
        assertEquals(item, dao.pendingFor(uri))
        assertEquals(browsed, dao.progressFor("pair:7"))
    }

    @Test fun undoCannotAffectAnotherPairCursor() = runBlocking {
        val uri = "content://media/external/images/media/8"
        val item = pending(uri)
        val committed = SortProgress("pair:8", 200L, 2L)
        assertTrue(dao.queueAndAdvance(item, committed))
        val other = SortProgress("pair:10", 100L, 1L)
        assertFalse(dao.undoAndRestore(uri, false, other, committed))
        assertEquals(committed, dao.progressFor("pair:8"))
        assertNull(dao.progressFor("pair:10"))
        assertEquals(item, dao.pendingFor(uri))
    }

    @Test fun keepUndoRejectsCursorChangedAfterDecision() = runBlocking {
        val uri = "content://media/external/images/media/9"
        val committed = SortProgress("keep-trash", 200L, 2L)
        val review = KeepReview(uri)
        assertTrue(dao.keepAndAdvance(review, committed))
        val movedCursor = SortProgress("keep-trash", 100L, 1L)
        dao.saveProgress(movedCursor)
        assertFalse(dao.undoAndRestore(uri, true,
            SortProgress("keep-trash", 300L, 3L), committed))
        assertNotNull(dao.keptFor(uri))
        assertEquals(movedCursor, dao.progressFor("keep-trash"))
    }

    @Test fun renameAndReorderPairsPreserveIdentityDestinationsAndProgress() = runBlocking {
        val a = requireNotNull(dao.savePairWithOrder(FolderPair(leftPath = "Pictures/A/", rightPath = "Pictures/B/")))
        val b = requireNotNull(dao.savePairWithOrder(FolderPair(leftPath = "Pictures/C/", rightPath = "Pictures/D/")))
        val original = requireNotNull(dao.pairFor(a))
        val progress = SortProgress("pair:$a", 100, 6, "external_primary")
        dao.saveProgress(progress)
        val queued = pending("content://media/external_primary/images/media/123").copy(destinationPath = original.rightPath)
        dao.savePending(queued)
        assertEquals(listOf(a, b), dao.orderedPairIds())
        assertTrue(dao.reorderPairs(listOf(b, a)))
        assertFalse(dao.reorderPairs(listOf(a, a)))
        assertFalse(dao.reorderPairs(listOf(a)))
        assertEquals(listOf(b, a), dao.orderedPairIds())
        assertEquals(a, dao.savePairWithOrder(original.copy(name = "Invoices")))
        assertEquals(listOf(b, a), dao.orderedPairIds())
        assertEquals("Invoices", dao.pairFor(a)?.name)
        assertEquals(original.rightPath, dao.pairFor(a)?.rightPath)
        assertEquals(progress, dao.progressFor(progress.modeKey))
        assertEquals(queued, dao.pendingFor(queued.photoUri))
        val c = requireNotNull(dao.savePairWithOrder(FolderPair(leftPath = "Pictures/E/", rightPath = "Pictures/F/")))
        assertEquals(listOf(b, a, c), dao.orderedPairIds())
    }
    @Test fun sharedAliasesFollowWholePathAndSurvivePairRemoval() = runBlocking {
        val shared = "Pictures/Shared/"
        val different = "DCIM/Shared/"
        val firstId = requireNotNull(dao.savePairAndAliases(
            FolderPair(leftPath = shared, rightPath = different), "Common", "Different"))
        val secondId = requireNotNull(dao.savePairAndAliases(
            FolderPair(leftPath = "Pictures/Other/", rightPath = shared), null, null))
        val variantId = requireNotNull(dao.savePairAndAliases(
            FolderPair(leftPath = "Pictures/Variant/", rightPath = "pictures/shared/"), null, null))
        val variant = requireNotNull(dao.pairFor(variantId))
        val first = requireNotNull(dao.pairFor(firstId))
        val second = requireNotNull(dao.pairFor(secondId))
        assertEquals(mapOf("pictures/shared/" to "Common", "dcim/shared/" to "Different"),
            dao.observeDestinationAliases().first().associate { it.pathKey to it.name })
        assertEquals(variantId, dao.savePairAndAliases(variant, null, "Renamed"))
        assertEquals("Renamed", dao.observeDestinationAliases().first().single { it.pathKey == "pictures/shared/" }.name)
        val row = pending("synthetic:shared").copy(destinationPath = shared)
        val orphan = pending("synthetic:other").copy(destinationPath = different, operationState = "in_flight")
        dao.savePending(row)
        dao.savePending(orphan)
        dao.saveProgress(SortProgress("pair:$firstId", 5, 1))
        dao.saveProgress(SortProgress("pair:$firstId:scope:abc", 6, 2))
        val secondProgress = SortProgress("pair:$secondId", 3, 3)
        dao.saveProgress(secondProgress)
        assertFalse(dao.removePairIfUnchanged(first, 0, 1))
        assertNotNull(dao.pairFor(firstId))
        assertFalse(dao.removePairIfUnchanged(first.copy(rightPath = "Pictures/Stale/"), 1, 1))
        assertTrue(dao.removePairIfUnchanged(first, 1, 1))
        assertNull(dao.pairFor(firstId))
        assertEquals(row, dao.pendingFor(row.photoUri))
        assertEquals(orphan, dao.pendingFor(orphan.photoUri))
        assertNull(dao.progressFor("pair:$firstId"))
        assertNull(dao.progressFor("pair:$firstId:scope:abc"))
        assertEquals(secondProgress, dao.progressFor("pair:$secondId"))
        assertEquals(secondId, dao.savePairAndAliases(second, null, ""))
        assertEquals(listOf(DestinationAlias("dcim/shared/", "Different")), dao.observeDestinationAliases().first())
        assertTrue(dao.removePairIfUnchanged(second, 0, 1))
        assertTrue(dao.removePairIfUnchanged(variant, 0, 0))
        assertEquals(orphan, dao.pendingFor(orphan.photoUri))
        assertEquals(row, dao.pendingFor(row.photoUri))
    }
    private fun event(uri: String, action: String, item: PendingDecision? = null,
                      mode: String? = null, before: Long? = null, after: Long? = null,
                      identity: String = "identity-$uri") = DecisionEvent(
        photoUri = uri, identity = identity, action = action, expectedQueue = item?.decisionFingerprint(),
        modeKey = mode, previousCaptureMs = before, previousId = before, previousVolume = "external_primary",
        expectedCaptureMs = after, expectedId = after, expectedVolume = "external_primary", createdAt = 100
    )

    @Test fun groupedDecisionsAreAtomicAndUndoRestoresEveryMemberAndCursor() = runBlocking {
        val rows = (1..100).map { pending("burst-$it").copy(target = "trash", destinationPath = null) }
        val events = rows.mapIndexed { index, row ->
            if (index == rows.lastIndex) event(row.photoUri, "trash", row, "keep-trash", 100, 99)
            else event(row.photoUri, "trash", row, "keep-trash")
        }.map { it.copy(decisionBatchId = "batch") }
        assertTrue(dao.recordDecisionSet(events, rows))
        val active = dao.activeDecisionBatch("batch")
        assertEquals(100, active.size)
        assertEquals(100, dao.allPending().size)
        val proof = active.associate { it.id to it.identity }
        // A bad final identity must roll back preceding Undo operations.
        try {
            dao.undoDecisionBatch("batch", proof + (active.last().id to "stale"), emptySet())
            fail("Expected transaction rollback")
        } catch (_: IllegalStateException) {}
        assertEquals(100, dao.allPending().size)
        assertEquals(99L, dao.progressFor("keep-trash")?.anchorId)
        assertEquals(LocalUndoResult.RESTORED, dao.undoDecisionBatch("batch", proof, emptySet()))
        assertTrue(dao.allPending().isEmpty())
        assertTrue(dao.activeDecisionBatch("batch").isEmpty())
        assertEquals(100L, dao.progressFor("keep-trash")?.anchorId)

        val keep = event("duplicate-a", "keep").copy(decisionBatchId = "copies")
        val trash = pending("duplicate-b").copy(target = "trash", destinationPath = null)
        val discard = event(trash.photoUri, "trash", trash).copy(decisionBatchId = "copies")
        val keptSource = "Pictures/DuplicateRetained/"
        val sourcePaths = mapOf(keep.photoUri to keptSource, discard.photoUri to trash.originalPath)
        val dateEvidence = DuplicateDateEvidence(keep.photoUri, "fixture", 1, "a".repeat(64),
            "1593561600000", false, 1767225600000)
        dao.setFolderExcluded(keptSource, true)
        assertFalse(dao.correctDecisionSet(listOf(keep, discard), listOf(trash), emptyMap(), emptyMap(), sourcePaths,
            listOf(dateEvidence)))
        assertNull(dao.duplicateDateEvidenceFor(keep.photoUri))
        assertTrue(dao.activeDecisionBatch("copies").isEmpty())
        assertNull(dao.keptFor(keep.photoUri))
        assertNull(dao.pendingFor(trash.photoUri))
        // Independent duplicate decisions ignore Swipe rules but still reject malformed path/evidence.
        assertFalse(dao.correctDecisionSet(listOf(keep, discard), listOf(trash), emptyMap(), emptyMap(),
            sourcePaths - discard.photoUri, enforceSwipeExclusions = false))
        assertFalse(dao.correctDecisionSet(listOf(keep, discard), listOf(trash), emptyMap(), emptyMap(), sourcePaths,
            listOf(dateEvidence.copy(photoUri = discard.photoUri)), enforceSwipeExclusions = false))
        assertTrue(dao.correctDecisionSet(listOf(keep, discard), listOf(trash), emptyMap(), emptyMap(), sourcePaths,
            listOf(dateEvidence), enforceSwipeExclusions = false))
        assertEquals(dateEvidence, dao.duplicateDateEvidenceFor(keep.photoUri))
        assertNull(dao.duplicateDateEvidenceFor(discard.photoUri))
        assertNotNull(dao.keptFor(keep.photoUri))
        assertNotNull(dao.pendingFor(trash.photoUri))
        val copies = dao.activeDecisionBatch("copies")
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED,
            dao.undoDecisionBatch("copies", copies.associate { it.id to it.identity }, emptySet()))
        assertNull(dao.keptFor(keep.photoUri))
        assertNull(dao.pendingFor(trash.photoUri))
        dao.setFolderExcluded(keptSource, false)

        // Equal/unknown capture dates produce no date evidence, but an
        // overlapping pair must still have a live outside survivor per set.
        val outside = pending("duplicate-outside").copy(target = "trash", destinationPath = null)
        val alternate = pending("duplicate-alternate")
        val thirdPath = "Pictures/Third/"
        val alternatePath = "Pictures/Fourth/"
        val survivors = listOf(mapOf(outside.photoUri to thirdPath, alternate.photoUri to alternatePath))
        val allTrash = pending("duplicate-a").copy(target = "trash", destinationPath = null,
            originalPath = keptSource)
        val allTrashEvents = listOf(event(allTrash.photoUri, "trash", allTrash), discard)
        val allTrashRows = listOf(allTrash, trash)
        suspend fun submit(groups: List<Map<String, String>>, enforceSwipeExclusions: Boolean = true) = dao.correctDecisionSet(
            allTrashEvents, allTrashRows, emptyMap(), emptyMap(), sourcePaths,
            requiredOutsideSurvivors = groups, enforceSwipeExclusions = enforceSwipeExclusions)
        val before = dao.decisionSnapshot()
        assertFalse(submit(listOf(emptyMap())))
        assertFalse(submit(listOf(mapOf(trash.photoUri to trash.originalPath))))
        assertFalse(submit(survivors + survivors))
        assertEquals(before, dao.decisionSnapshot())
        dao.savePending(outside)
        dao.savePending(alternate)
        assertFalse(submit(survivors))
        assertEquals(outside, dao.pendingFor(outside.photoUri))
        assertEquals(alternate, dao.pendingFor(alternate.photoUri))
        dao.removePendingChunk(listOf(alternate.photoUri))
        dao.setFolderExcluded(alternatePath, true)
        assertFalse(submit(survivors))
        assertNull(dao.pendingFor(allTrash.photoUri))
        assertNull(dao.pendingFor(trash.photoUri))
        // One valid alternative is sufficient; a separate group without
        // any survivor must still fail the complete transaction.
        dao.setFolderExcluded(thirdPath, true)
        assertFalse(submit(survivors + listOf(mapOf("other-survivor" to thirdPath))))
        assertNull(dao.pendingFor(allTrash.photoUri))
        assertNull(dao.pendingFor(trash.photoUri))
        dao.setFolderExcluded(thirdPath, false)
        assertFalse(submit(survivors))
        assertTrue(submit(survivors, enforceSwipeExclusions = false))
        assertEquals(allTrash, dao.pendingFor(allTrash.photoUri))
        assertEquals(trash, dao.pendingFor(trash.photoUri))
        assertEquals(outside, dao.pendingFor(outside.photoUri))
        assertNull(dao.pendingFor(alternate.photoUri))
    }

    @Test fun durableUndoUnwindsMultipleDecisionsAcrossModesWithoutOverwritingNewCursors() = runBlocking {
        val a = pending("photo-a")
        val b = pending("photo-b").copy(target = "trash", destinationPath = null)
        assertTrue(dao.recordDecision(event(a.photoUri, "folder", a, "pair:1", 5, 4), a))
        assertTrue(dao.recordDecision(event("photo-keep", "keep", mode = "keep-trash", before = 3, after = 2), null))
        assertTrue(dao.recordDecision(event(b.photoUri, "trash", b, "pair:1", 4, 3), b))
        val newer = SortProgress("pair:1", 8, 8)
        dao.saveProgress(newer)
        val last = requireNotNull(dao.latestUndoEvent())
        assertEquals(b.photoUri, last.photoUri)
        assertEquals(LocalUndoResult.UNAVAILABLE, dao.undoRecorded(last.id, "reused-uri"))
        assertEquals(b, dao.pendingFor(b.photoUri))
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(last.id, last.identity))
        assertEquals(newer, dao.progressFor("pair:1"))
        val keep = requireNotNull(dao.latestUndoEvent())
        assertEquals("photo-keep", keep.photoUri)
        assertEquals(LocalUndoResult.RESTORED, dao.undoRecorded(keep.id, keep.identity))
        assertNull(dao.keptFor("photo-keep"))
        val first = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(first.id, first.identity))
        assertTrue(dao.allPending().isEmpty())
        assertNull(dao.latestUndoEvent())
    }

    @Test fun decisionJournalNeverUndoesProviderOrRetargetedRows() = runBlocking {
        val item = pending("photo")
        assertTrue(dao.recordDecision(event(item.photoUri, "folder", item), item))
        val original = requireNotNull(dao.latestUndoEvent())
        dao.savePending(item.copy(operationState = "in_flight"))
        assertEquals(LocalUndoResult.UNAVAILABLE, dao.undoRecorded(original.id, original.identity))
        assertNotNull(dao.pendingFor(item.photoUri))
        dao.savePending(item)
        assertEquals(QueueEditResult.APPLIED, dao.retargetSelected(setOf(item.photoUri), "Pictures/New/"))
        assertNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(original.id, original.identity))
        assertEquals("Pictures/New/", dao.pendingFor(item.photoUri)?.destinationPath)
        dao.removePending(listOf(item.photoUri))
        assertTrue(dao.recordDecision(event(item.photoUri, "folder", item, identity = "new-file"), item))
        val newer = requireNotNull(dao.latestUndoEvent())
        assertNotEquals(original.id, newer.id)
        dao.removePending(listOf(item.photoUri)) // verified physical completion
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(newer.id, newer.identity))
        assertNull(dao.pendingFor(item.photoUri))
    }

    @Test fun keepAndDeferAreExclusiveAndRequireIntentionalRevisit() = runBlocking {
        val uri = "photo"
        assertTrue(dao.recordDecision(event(uri, "keep", mode = "keep-trash"), null))
        assertFalse(dao.recordDecision(event(uri, "defer"), null))
        assertFalse(dao.recordDecision(event(uri, "folder", pending(uri)), pending(uri)))
        assertFalse(dao.revisitReview(uri, "different-identity"))
        assertTrue(dao.revisitReview(uri, "identity-$uri"))
        assertNull(dao.keptFor(uri))
        assertTrue(dao.recordDecision(event(uri, "defer", mode = "keep-trash").copy(createdAt = 200), null))
        assertEquals(100L, dao.lastReviewedAt("keep-trash"))
        assertNull(dao.lastReviewedAt("pair:1"))
        assertEquals("defer", dao.observeLocalReviews().first().single().action)
        val deferred = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(deferred.id, deferred.identity))
        assertTrue(dao.observeLocalReviews().first().isEmpty())
        // Pair-mode deferral may pause organization without permanently
        // discarding the earlier independent Keep/Trash decision.
        assertTrue(dao.recordDecision(event(uri, "keep", mode = "keep-trash"), null))
        assertTrue(dao.recordDecision(event(uri, "defer", mode = "pair:1"), null))
        assertNull(dao.keptFor(uri))
        assertTrue(dao.revisitReview(uri, "identity-$uri"))
        assertNotNull(dao.keptFor(uri))
        assertEquals("keep", dao.observeLocalReviews().first().single().action)
    }

    @Test fun exactIdentityIncludesGenerationAndOtherMediaMetadata() {
        val photo = GalleryPhoto(9, android.net.Uri.parse("content://media/external_primary/images/media/9"),
            "external_primary", "DCIM/Camera/", "a.jpg", 10, 20, 30, 40,
            databaseVersion = "db-1", addedGeneration = 1)
        val event = event(photo.uri.toString(), "keep", identity = photo.decisionIdentity())
        assertTrue(event.matches(photo))
        assertFalse(event.matches(photo.copy(generation = 41)))
        assertFalse(event.matches(photo.copy(name = "b.jpg")))
        assertFalse(event.matches(photo.copy(size = 31)))
        assertFalse(photo.copy(generation = null, size = 0, modifiedMs = null).hasDecisionIdentity())
        assertTrue(photo.hasQueueIdentity())
        assertTrue(photo.copy(size = 0, sizeKnown = false).hasDecisionIdentity())
        assertFalse(photo.copy(size = 0, sizeKnown = false).hasQueueIdentity())
    }
    @Test fun groupDecisionConflictRollsBackEveryEarlierMember() = runBlocking {
        val old = pending("existing")
        dao.savePending(old)
        val fresh = pending("fresh")
        try {
            dao.recordDecisionSet(listOf(event(fresh.photoUri, "folder", fresh),
                event(old.photoUri, "folder", old)), listOf(fresh, old))
            fail("Expected transaction conflict")
        } catch (_: IllegalStateException) { }
        assertNull(dao.pendingFor(fresh.photoUri))
        assertEquals(old, dao.pendingFor(old.photoUri))
        assertTrue(dao.observeUndoEvent().first().isEmpty())
    }
    @Test fun unifiedRetargetAllowsMixedQueuesAndRejectsInflightAtomically() = runBlocking {
        val folder = pending("folder")
        val trash = pending("trash").copy(target = "trash", destinationPath = null)
        val flight = pending("flight").copy(operationState = "in_flight")
        listOf(folder, trash, flight).forEach { dao.savePending(it) }
        assertEquals(QueueEditResult.SELECTION_CHANGED, dao.retargetUnified(setOf(folder.photoUri, flight.photoUri), "trash", null))
        assertEquals(folder, dao.pendingFor(folder.photoUri))
        assertEquals(QueueEditResult.APPLIED, dao.retargetUnified(setOf(folder.photoUri, trash.photoUri), "folder", "Pictures/Else/"))
        assertTrue(listOf(folder, trash).all { dao.pendingFor(it.photoUri)?.destinationPath == "Pictures/Else/" })
        assertEquals(QueueEditResult.APPLIED, dao.retargetUnified(setOf(folder.photoUri, trash.photoUri), "trash", null))
        assertTrue(listOf(folder, trash).all { dao.pendingFor(it.photoUri)?.target == "trash" })
        assertEquals(flight, dao.pendingFor(flight.photoUri))
    }

    @Test fun filteredReviewNeverSelectsHiddenRows() {
        val a = pending("content://media/external_primary/images/media/1").copy(
            originalName = "target.jpg", sourceSize = 2_000_000, captureMs = 1_000)
        val b = pending("content://media/external_primary/video/media/2").copy(
            originalName = "target.mp4", sourceSize = 2_000_000, captureMs = 1_000)
        val c = a.copy(photoUri = "content://media/external_primary/images/media/3", operationState = "failed")
        val filter = com.marios.swipephotocleaner.ui.ReviewFilter(query = "target", media = "photo",
            state = "pending", size = "medium", days = 7)
        assertEquals(listOf(a), filter.apply(listOf(a, b, c), 2_000))
        assertTrue(filter.copy(size = "unknown").apply(listOf(a, b, c), 2_000).isEmpty())
        assertTrue(filter.copy(query = "hidden").apply(listOf(a, b, c), 2_000).isEmpty())
    }

    @Test fun keepCorrectionRequiresUnchangedPendingAndRecordsNewLocalDecision() = runBlocking {
        val row = pending("photo")
        dao.savePending(row)
        assertEquals(QueueEditResult.SELECTION_CHANGED, dao.keepSelected(listOf(row.copy(sourceSize = 5)),
            listOf(event(row.photoUri, "keep"))))
        assertEquals(row, dao.pendingFor(row.photoUri))
        assertEquals(QueueEditResult.APPLIED, dao.keepSelected(listOf(row), listOf(event(row.photoUri, "keep"))))
        assertNull(dao.pendingFor(row.photoUri))
        assertNotNull(dao.keptFor(row.photoUri))
    }
    @Test fun operationHistorySurvivesReceiptDismissalAndRetainsDestination() = runBlocking {
        val receipt = BatchReceipt(batchId = "op1", isTrash = false, total = 2, processed = 1, verified = 1)
        dao.saveBatchReceiptWithDestination(receipt, "Pictures/Sorted/")
        dao.saveBatchReceipt(receipt.copy(processed = 2, verified = 2, status = "completed"))
        dao.clearBatchReceipt(receipt.batchId)
        assertNull(dao.lastBatchReceipt())
        val history = dao.observeOperationHistory().first().single()
        assertEquals("Pictures/Sorted/", history.destinationPath)
        assertEquals(2, history.verified)
        assertEquals("completed", history.status)
        val rows = (0..1).map { index ->
            RepairHistoryItem(repairHistoryJournalId("repair-test", index), "repair-test", index, "BURST",
                "content://media/external_primary/images/media/$index", "frame$index.jpg", "DCIM/",
                null, null, "saved$index.jpg", "AWAITING_CONSENT", null, null, 1, 1)
        }
        dao.insertRepairHistory(rows)
        assertEquals(2, dao.markRepairHistoryExecuting("repair-test", 2))
        assertTrue(dao.repairHistorySnapshot().items.all { it.outcome == null })
        dao.finishRepairHistory(rows, rows.map { it.photoUri }, listOf("VERIFIED", "NOT_ATTEMPTED"),
            "USER_STOPPED", true, 3)
        assertEquals(listOf("VERIFIED", "NOT_ATTEMPTED"), dao.repairHistoryFor("repair-test").map { it.outcome })
        dao.finishRepairHistory(rows, null, null, "INTERRUPTED", true, 4)
        assertEquals("VERIFIED", dao.repairHistoryFor("repair-test").first().outcome)
        // The batch receipt by itself is not a verified physical-write history card.
        val projected = com.marios.swipephotocleaner.ui.operationHistoryCards(emptyList(), dao.repairHistorySnapshot()).single()
        assertTrue(projected.summary.startsWith("0/2 verified"))
        assertTrue(projected.details.any { it.contains("journal evidence unavailable") })
        // A completed move/trash receipt has no uncertainty when all rows
        // were checked and verified; partial receipts keep exact distinctions.
        val complete = OperationReceipt("completed-move", false, "Pictures/Target/", 3, 3, 3, "completed", 5)
        val partial = complete.copy(batchId = "partial-move", processed = 2, verified = 1, status = "interrupted")
        val trash = complete.copy(batchId = "completed-trash", isTrash = true, destinationPath = null)
        val cards = com.marios.swipephotocleaner.ui.operationHistoryCards(listOf(complete, partial, trash), null)
        assertEquals(listOf("Move to folder", "3/3 checked"), cards.single { it.key == complete.batchId }.details)
        assertEquals(listOf("Move to Trash", "3/3 checked"), cards.single { it.key == trash.batchId }.details)
        assertEquals(listOf("Move to folder", "2/3 checked", "1 checked but not verified",
            "1 without a recorded check; final state not established"), cards.single { it.key == partial.batchId }.details)
        suspend fun attempt(id: String, entered: Boolean, reverse: Boolean, outcomes: List<String>): List<RepairHistoryItem> {
            val selection = rows.map { it.copy(operationId = repairHistoryJournalId(id, it.position), batchId = id) }
            dao.insertRepairHistory(selection)
            if (entered) assertEquals(2, dao.markRepairHistoryExecuting(id, 2))
            val uris = selection.map { it.photoUri }.let { if (reverse) it.reversed() else it }
            dao.finishRepairHistory(selection, uris, outcomes, "FINISHED", entered, 3)
            return dao.repairHistoryFor(id)
        }
        assertTrue(attempt("mismatch", true, true, listOf("VERIFIED", "VERIFIED")).all {
            it.outcome == "UNKNOWN" && it.stopReason == "RECEIPT_MISMATCH"
        })
        assertTrue(attempt("no-execution", false, false, listOf("VERIFIED", "NOT_ATTEMPTED")).all {
            it.outcome == "UNKNOWN" && it.stopReason == "RECEIPT_MISMATCH"
        })
        assertTrue(attempt("denial", false, false, listOf("NOT_ATTEMPTED", "NOT_ATTEMPTED")).all {
            it.outcome == "NOT_ATTEMPTED"
        })
        assertFalse(dao.hasUnresolvedRepairJournal())
        assertEquals(history, dao.observeOperationHistory().first().single())
    }

    @Test fun configurationRoundTripAndAdditiveImportNeverReplacesQueuesOrIds() = runBlocking {
        val saved = FolderPair(leftPath = "Pictures/Existing/", rightPath = "Pictures/Other/", name = "original")
        val id = requireNotNull(dao.savePairWithOrder(saved))
        val item = pending("queue-item")
        dao.savePending(item)
        val config = OrganizerConfig(listOf(saved.copy(id = id, name = "replacement"),
            FolderPair(id = id, leftPath = "Pictures/New/", rightPath = "Pictures/Else/")),
            listOf(ExcludedFolder("Pictures/Private/")), listOf(DestinationAlias("pictures/new/", "New")), "DARK")
        val decoded = OrganizerConfig.decode(config.encode())
        assertTrue(decoded.pairs.all { it.id == 0L })
        assertFalse(config.encode().contains("queue-item"))
        val result = dao.importConfiguration(decoded)
        assertEquals(ConfigImportResult(1, 1, 1, conflictingPairs = 1), result)
        assertEquals("original", dao.pairFor(id)?.name)
        assertEquals(item, dao.pendingFor(item.photoUri))
        assertEquals(ConfigImportResult(0, 0, 0, duplicatePairs = 1, conflictingPairs = 1), dao.importConfiguration(decoded))
        val beforeRules = dao.allExclusions().toSet()
        val beforeAliases = dao.allAliases().toSet()
        val beforePairs = dao.allPairs().toSet()
        val conflicts = decoded.copy(pairs = emptyList(),
            exclusions = listOf(ExcludedFolder("Pictures/Private/", false)),
            aliases = listOf(DestinationAlias("pictures/new/", "Replacement")))
        assertEquals(ConfigImportResult(0, 0, 0, conflictingRules = 1, conflictingAliases = 1),
            dao.importConfiguration(OrganizerConfig.decode(conflicts.encodeForBackup().toString(Charsets.UTF_8))))
        assertEquals(beforeRules, dao.allExclusions().toSet())
        assertEquals(beforeAliases, dao.allAliases().toSet())
        assertEquals(beforePairs, dao.allPairs().toSet())
        assertEquals(item, dao.pendingFor(item.photoUri))
        // Direct DAO callers must not commit an earlier valid pair when a
        // subsequent pair fails the storage boundary. The SAF decoder
        // would reject this before reaching the transaction.
        val validNew = FolderPair(leftPath = "Pictures/RollbackLeft/", rightPath = "Pictures/RollbackRight/")
        val invalidNew = validNew.copy(leftPath = "Pictures/" + "x".repeat(1024) + "/")
        assertTrue(runCatching { dao.importConfiguration(conflicts.copy(pairs = listOf(validNew, invalidNew))) }.isFailure)
        assertEquals(beforePairs, dao.allPairs().toSet())
        assertEquals(beforeRules, dao.allExclusions().toSet())
        assertEquals(beforeAliases, dao.allAliases().toSet())
        assertEquals(item, dao.pendingFor(item.photoUri))
        val singlePath = "Pictures/Single/"
        val singleConfig = OrganizerConfig(listOf(FolderPair(leftPath = singlePath,
            rightPath = "pictures/single/", showLeftSource = true, showRightSource = true)),
            emptyList(), emptyList(), "SYSTEM")
        val single = OrganizerConfig.decode(singleConfig.encode()).pairs.single()
        assertTrue(single.isSingleDestination())
        assertEquals(singlePath, single.rightPath)
        assertEquals(ConfigImportResult(1, 0, 0), dao.importConfiguration(singleConfig.copy(pairs = listOf(single))))
        val savedSingle = dao.allPairs().single { it.isSingleDestination() }
        val singlePending = pending("single-queue").copy(destinationPath = singlePath)
        dao.savePending(singlePending)
        assertEquals(ConfigImportResult(0, 0, 0, duplicatePairs = 1), dao.importConfiguration(singleConfig.copy(pairs = listOf(single))))
        assertFalse(dao.removePairIfUnchanged(savedSingle, 1, 1))
        assertTrue(dao.removePairIfUnchanged(savedSingle, 1, 0))
        assertEquals(singlePending, dao.pendingFor(singlePending.photoUri))
        assertEquals(item, dao.pendingFor(item.photoUri))
        // Distinct same-destination variants in a new group survive restore;
        // repeat import is idempotent and existing IDs/queue stay untouched.
        val variant = FolderPair(leftPath = "Pictures/Variant/", rightPath = "Pictures/VariantRight/")
        val enabled = variant.copy(showLeftSource = true)
        val variants = config.copy(pairs = listOf(variant, enabled, variant), exclusions = emptyList(), aliases = emptyList())
        val validVariants = OrganizerConfig.decode(variants.encodeForBackup().toString(Charsets.UTF_8))
        assertEquals(ConfigImportResult(2, 0, 0, duplicatePairs = 1), dao.importConfiguration(validVariants))
        assertEquals(ConfigImportResult(0, 0, 0, duplicatePairs = 3), dao.importConfiguration(validVariants))
        assertEquals(setOf(false, true), dao.allPairs().filter { it.leftPath == variant.leftPath }.map { it.showLeftSource }.toSet())
        assertEquals(item, dao.pendingFor(item.photoUri))
        // Inconsistent single-source options in external config fail closed.
        val mismatch = singleConfig.copy(pairs = listOf(single.copy(showRightSource = false)))
        assertTrue(runCatching { OrganizerConfig.decode(mismatch.encode()) }.isFailure)
    }

    @Test fun invalidConfigurationNeverDecodesUnsafePathsOrMalformedVersions() {
        val valid = OrganizerConfig(listOf(FolderPair(leftPath = "Pictures/Left/", rightPath = "Pictures/Right/")),
            emptyList(), emptyList(), "SYSTEM").encode()
        val unsafe = org.json.JSONObject(valid).apply {
            getJSONArray("pairs").getJSONObject(0).put("left", "../outside/")
        }.toString()
        assertTrue(runCatching { OrganizerConfig.decode(unsafe) }.isFailure)
        assertTrue(runCatching { OrganizerConfig.decode(valid.replace("SwipePhotoCleaner-config", "unknown")) }.isFailure)
        assertTrue(runCatching { OrganizerConfig.decode("x".repeat(OrganizerConfig.MAX_BYTES + 1)) }.isFailure)
        val nested = valid.dropLast(1) + ",\"nested\":" + "[".repeat(10000) + "0" + "]".repeat(10000) + "}"
        // Catch Exception only: a StackOverflowError is not a passing rejection.
        try {
            OrganizerConfig.decode(nested)
            fail("Deeply nested untrusted configuration must be rejected before JSONObject")
        } catch (_: IllegalArgumentException) { }
        assertTrue(runCatching { OrganizerConfig.decode(valid + "{}") }.isFailure)
        val compact = org.json.JSONObject(valid).toString()
        val invalidDocuments = listOf(
            compact.replace("\"version\":1", "\"version\":1.5"),
            compact.replace("\"version\":1", "\"version\":\"1\""),
            compact.replace("\"version\":1", "\"version\":2,\"version\":1"),
            compact.replace("\"version\":1", "\"\\u0076ersion\":2,\"version\":1"),
            compact.replace("\"left\":", "\"left\":\"Pictures/Unexpected/\",\"left\":"),
            org.json.JSONObject(valid).apply {
                getJSONArray("pairs").getJSONObject(0).put("left", 42)
            }.toString(),
            org.json.JSONObject(valid).apply {
                getJSONArray("pairs").getJSONObject(0).put("showLeft", "true")
            }.toString(),
            org.json.JSONObject(valid).apply {
                getJSONArray("pairs").getJSONObject(0).put("name", 42)
            }.toString(),
            org.json.JSONObject(valid).apply {
                put("exclusions", org.json.JSONArray().put(org.json.JSONObject()
                    .put("path", "Pictures/Private/").put("excluded", "false")))
            }.toString(),
            org.json.JSONObject(valid).apply {
                put("aliases", org.json.JSONArray().put(org.json.JSONObject()
                    .put("path", "Pictures/Private/").put("name", true)))
            }.toString()
        )
        invalidDocuments.forEach { malformed ->
            assertFalse("Fixture must differ from the valid configuration", malformed == compact || malformed == valid)
            assertTrue("Malformed configuration must fail closed: $malformed",
                runCatching { OrganizerConfig.decode(malformed) }.isFailure)
        }
        val decoded = OrganizerConfig.decode(valid)
        for (size in listOf(199, 200, 201)) {
            val name = "α".repeat(size)
            val backup = decoded.copy(aliases = listOf(DestinationAlias("pictures/left/", name)))
            assertEquals(size <= 200, runCatching { backup.encodeForBackup() }.isSuccess)
            assertEquals(size <= 200, OrganizerConfig.validAliasDraft(name))
        }
        for (size in listOf(1024, 1025)) {
            val path = "Pictures/" + "a".repeat(size - 10) + "/"
            val backup = decoded.copy(pairs = listOf(decoded.pairs.single().copy(leftPath = path)))
            assertEquals(size <= 1024, runCatching { backup.encodeForBackup() }.isSuccess)
        }
        assertTrue(runCatching { decoded.copy(pairs = List(5001) { decoded.pairs.single() }).encodeForBackup() }.isFailure)
        val symbols = decoded.copy(pairs = decoded.pairs.map { it.copy(name = "Alias { [ ] } \"quoted\"") })
        assertEquals(symbols.pairs.single().name, OrganizerConfig.decode(symbols.encode()).pairs.single().name)
    }
    @Test fun comparisonCorrectionRestoresPriorQueueAndEarlierUndo() = runBlocking {
        val row = pending("correction").copy(sourceGeneration = 42L)
        assertTrue(dao.recordDecision(event(row.photoUri, "folder", row), row))
        val original = requireNotNull(dao.latestUndoEvent())
        assertTrue(dao.correctDecisionSet(listOf(event(row.photoUri, "keep").copy(createdAt = 200)),
            emptyList(), mapOf(row.photoUri to row), emptyMap()))
        val correction = requireNotNull(dao.latestUndoEvent())
        assertNull(dao.pendingFor(row.photoUri))
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(correction.id, correction.identity))
        assertEquals(row, dao.pendingFor(row.photoUri))
        assertEquals(original, dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(original.id, original.identity))
        assertNull(dao.pendingFor(row.photoUri))
    }

    @Test fun comparisonCorrectionRejectsStaleAndRollsBackEntireGroup() = runBlocking {
        val row = pending("conflict")
        dao.savePending(row.copy(operationState = "in_flight"))
        val other = event("new-item", "keep")
        assertTrue(runCatching { dao.correctDecisionSet(listOf(other, event(row.photoUri, "keep")),
            emptyList(), mapOf(row.photoUri to row), emptyMap()) }.isFailure)
        assertNull(dao.keptFor(other.photoUri))
        assertNull(dao.activeEventFor(other.photoUri))
        assertEquals("in_flight", dao.pendingFor(row.photoUri)?.operationState)

        // A legacy Keep has no exact media identity. Even an explicit
        // comparison must not silently replace it or lose it during Undo.
        val legacy = KeepReview("legacy-keep", 123L)
        dao.markKept(legacy)
        assertTrue(runCatching { dao.correctDecisionSet(listOf(other, event(legacy.photoUri, "keep")),
            emptyList(), emptyMap(), emptyMap()) }.isFailure)
        assertEquals(legacy, dao.keptFor(legacy.photoUri))
        assertNull(dao.keptFor(other.photoUri))
        assertNull(dao.activeEventFor(other.photoUri))
        assertTrue(dao.revisitReview(legacy.photoUri, event(legacy.photoUri, "keep").identity))
        assertTrue(dao.correctDecisionSet(listOf(event(legacy.photoUri, "keep")),
            emptyList(), emptyMap(), emptyMap()))
        assertNotNull(dao.activeEventFor(legacy.photoUri))
    }

    @Test fun comparisonCorrectionUndoRestoresExactKeptReviewWithoutCursorChange() = runBlocking {
        val keep = event("kept", "keep", mode = "pair:1", before = 5, after = 4)
        assertTrue(dao.recordDecision(keep, null))
        val prior = requireNotNull(dao.latestUndoEvent())
        val cursor = dao.progressFor("pair:1")
        val trash = pending("kept").copy(destinationPath = null, target = "trash")
        assertTrue(dao.correctDecisionSet(listOf(event("kept", "trash", trash)), listOf(trash),
            emptyMap(), mapOf("kept" to prior)))
        val next = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(next.id, next.identity))
        assertEquals(prior, dao.latestUndoEvent())
        assertEquals(keep.createdAt, dao.keptFor("kept")?.reviewedAt)
        assertEquals(cursor, dao.progressFor("pair:1"))
        assertNull(dao.pendingFor("kept"))
    }

    @Test fun keepDoesNotBlockFolderSortAndUndoRestoresExactKeep() = runBlocking {
        for (target in listOf("folder", "trash")) {
            val uri = "photo-kept-$target"
            val row = pending(uri).let {
                if (target == "trash") it.copy(target = "trash", destinationPath = null) else it
            }
            assertTrue(dao.recordDecision(event(uri, "keep"), null))
            val keep = requireNotNull(dao.activeEventFor(uri))
            val kept = requireNotNull(dao.keptFor(uri))
            val next = event(uri, target, row, mode = "pair:1", before = 1, after = 2)
            if (target == "trash") {
                assertFalse(dao.recordDecision(next.copy(modeKey = null), row))
                assertFalse(dao.recordDecision(next.copy(modeKey = "keep-trash"), row))
                assertEquals(keep, dao.activeEventFor(uri))
                assertEquals(kept, dao.keptFor(uri))
                assertNull(dao.pendingFor(uri))
            }
            assertTrue(dao.recordDecision(next, row))
            val queued = requireNotNull(dao.activeEventFor(uri))
            assertEquals(row, dao.pendingFor(uri))
            assertNull(dao.keptFor(uri))
            assertEquals(keep.id, dao.predecessorFor(queued.id)?.priorEventId)
            assertEquals(next.expectedCursor(), dao.progressFor("pair:1"))
            assertEquals(LocalUndoResult.UNAVAILABLE, dao.undoRecorded(queued.id, "wrong-identity"))
            assertEquals(row, dao.pendingFor(uri))
            assertEquals(LocalUndoResult.RESTORED, dao.undoRecorded(queued.id, queued.identity))
            assertEquals(keep, dao.activeEventFor(uri))
            assertEquals(kept, dao.keptFor(uri))
            assertNull(dao.pendingFor(uri))
            assertEquals(next.previousCursor(), dao.progressFor("pair:1"))
            if (target == "trash") {
                assertTrue(dao.recordDecision(next, row))
                val completed = requireNotNull(dao.activeEventFor(uri))
                dao.completeVerifiedTrash(uri)
                assertNull(dao.pendingFor(uri))
                assertNull(dao.keptFor(uri))
                assertNull(dao.activeEventFor(uri))
                assertEquals("processed", dao.eventFor(completed.id)?.state)
                assertEquals(LocalUndoResult.STALE, dao.undoRecorded(completed.id, completed.identity))
            }
        }
    }

    @Test fun unavailableNewerUndoCanBeBypassedWithoutConsumingHistory() = runBlocking {
        val first = event("earlier", "keep")
        val second = event("later", "keep")
        assertTrue(dao.recordDecision(first, null))
        val earlier = requireNotNull(dao.latestUndoEvent())
        assertTrue(dao.recordDecision(second, null))
        val later = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(earlier.id, earlier.identity))
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED,
            dao.undoRecorded(earlier.id, earlier.identity, setOf(later.id)))
        assertEquals(later, dao.latestUndoEvent())
        assertNotNull(dao.keptFor("later"))
    }
    @Test fun verifiedMoveRestoresKeepAndRecordsNonUndoableScopeHistory() = runBlocking {
        val uri = "moved-keep"
        val row = pending(uri)
        assertTrue(dao.recordDecision(event(uri, "keep"), null))
        assertTrue(dao.recordDecision(event(uri, "folder", row, mode = "pair:1", before = 1, after = 2), row))
        dao.completeVerifiedMove(uri, "new-verified-identity")
        assertNull(dao.pendingFor(uri))
        assertNotNull(dao.keptFor(uri))
        assertEquals("new-verified-identity", dao.latestUndoEvent()?.identity)
        val processed = dao.observeProcessedEvents().first().single()
        assertEquals("pair:1", processed.modeKey)
        assertEquals("new-verified-identity", processed.identity)
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(processed.id, processed.identity))
    }

    @Test fun verifiedMoveCutsObsoletePendingPredecessorsFromRestoredKeep() = runBlocking {
        for (target in listOf("folder", "trash")) {
            val uri = "boundary-$target"
            val original = pending(uri).let { if (target == "trash") it.copy(target = target, destinationPath = null) else it }
            assertTrue(dao.recordDecision(event(uri, target, original), original))
            assertTrue(dao.correctDecisionSet(listOf(event(uri, "keep")), emptyList(),
                mapOf(uri to original), emptyMap()))
            val priorKeep = requireNotNull(dao.latestUndoEvent())
            val move = pending(uri)
            assertTrue(dao.recordDecision(event(uri, "folder", move, mode = "pair:1"), move))
            dao.completeVerifiedMove(uri, "moved-$target")
            val keep = requireNotNull(dao.latestUndoEvent())
            assertTrue(keep.id > priorKeep.id)
            assertEquals(original, dao.predecessorFor(priorKeep.id)?.priorQueue)
            assertNull(dao.predecessorFor(keep.id))
            assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(keep.id, keep.identity))
            assertNull(dao.pendingFor(uri))
            assertNull(dao.keptFor(uri))
            assertTrue(dao.observeProcessedEvents().first().any { it.photoUri == uri })
        }
    }

    @Test fun restoredKeepRetainsIntentionalUndoOrderAcrossRepeatedMovesAndClockChanges() = runBlocking {
        val a = "chronology-a"
        val b = "chronology-b"
        // Wall-clock timestamps are explicitly not chronology.
        assertTrue(dao.recordDecision(event(a, "keep").copy(createdAt = 200L), null))
        val original = requireNotNull(dao.latestUndoEvent())
        val bRow = pending(b)
        assertTrue(dao.recordDecision(event(b, "folder", bRow).copy(createdAt = 100L), bRow))
        val later = requireNotNull(dao.latestUndoEvent())
        repeat(2) { iteration ->
            val identity = if (iteration == 0) original.identity else "moved-0"
            val aRow = pending(a)
            assertTrue(dao.recordDecision(event(a, "folder", aRow, mode = "pair:${iteration + 1}", identity = identity), aRow))
            dao.completeVerifiedMove(a, "moved-$iteration")
            val restored = requireNotNull(dao.activeEventFor(a))
            assertTrue(restored.id > later.id)
            assertEquals(original.id, restored.undoOrderId)
            assertEquals(original.createdAt, restored.createdAt)
            assertNull(dao.predecessorFor(restored.id))
            assertNull(restored.expectedCursor())
            assertEquals(later, dao.latestUndoEvent())
            assertEquals(listOf(later, restored), dao.decisionSnapshot().undoEvents)
            assertEquals(listOf(later), dao.newerActiveEvents(restored.id))
            assertTrue(dao.newerActiveEvents(later.id).isEmpty())
            assertEquals(LocalUndoResult.STALE, dao.undoRecorded(restored.id, restored.identity))
        }
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(later.id, later.identity))
        assertNull(dao.pendingFor(b))
        val restored = requireNotNull(dao.latestUndoEvent())
        assertEquals(a, restored.photoUri)
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(restored.id, restored.identity))
        assertNull(dao.keptFor(a))
        assertNull(dao.pendingFor(a))
        assertEquals(2, dao.decisionSnapshot().processedEvents.size)
    }

    @Test fun legacyRestoredKeepCannotUndoAcrossPhysicalCompletion() = runBlocking {
        val uri = "legacy-boundary"
        val row = pending(uri)
        val obsolete = dao.insertEvent(event(uri, "folder", row).copy(state = "superseded"))
        val keep = event(uri, "keep").copy(identity = "after-move")
        val keepId = dao.insertEvent(keep)
        dao.markKept(KeepReview(uri, keep.createdAt))
        dao.savePredecessor(DecisionPredecessor(keepId, obsolete, null, row))
        val completedId = dao.insertEvent(event(uri, "folder", row, mode = "pair:1")
            .copy(state = "processed", identity = keep.identity))
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(keepId, keep.identity))
        assertNull(dao.pendingFor(uri))
        assertEquals("superseded", dao.eventFor(obsolete)?.state)
        assertEquals("processed", dao.eventFor(completedId)?.state)
    }

    @Test fun processedRevisitIsExplicitAcrossScopesAndRetainsPhysicalHistory() = runBlocking {
        val uri = "processed-revisit"
        val row = pending(uri)
        assertTrue(dao.recordDecision(event(uri, "folder", row, mode = "pair:1"), row))
        dao.completeVerifiedMove(uri, "moved")
        val newDecision = event(uri, "folder", row, mode = "pair:1:scope:other:similar:group", identity = "moved")
        assertFalse(dao.recordDecision(newDecision, row))
        assertFalse(dao.revisitProcessed(uri, "different", "pair:1"))
        assertFalse(dao.revisitProcessed(uri, "moved", "pair:10"))
        val processed = dao.decisionSnapshot()
        assertTrue(processed.pending.isEmpty())
        assertEquals("processed", processed.processedEvents.single().state)
        assertTrue(dao.revisitProcessed(uri, "moved", "pair:1"))
        assertTrue(dao.recordDecision(newDecision, row))
        val requeued = dao.decisionSnapshot()
        assertEquals(row, requeued.pending.single())
        assertEquals("processed_revisited", requeued.processedEvents.single().state)
        assertEquals(newDecision.identity, requeued.undoEvents.single().identity)
        assertFalse(dao.revisitProcessed(uri, "moved", "pair:1"))
        assertEquals(LocalUndoResult.STALE, dao.undoRecorded(processed.processedEvents.single().id, "moved"))
    }

    @Test fun decisionSnapshotReflectsAtomicKeepCorrectionAndMove() = runBlocking {
        val uri = "snapshot-move"
        val row = pending(uri)
        assertTrue(dao.recordDecision(event(uri, "keep"), null))
        assertTrue(dao.recordDecision(event(uri, "folder", row, mode = "pair:1"), row))
        val pending = dao.decisionSnapshot()
        assertEquals(row, pending.pending.single())
        assertTrue(pending.kept.isEmpty())
        assertTrue(pending.localReviews.isEmpty())
        assertTrue(pending.processedEvents.isEmpty())
        dao.completeVerifiedMove(uri, "new")
        val moved = dao.decisionSnapshot()
        assertTrue(moved.pending.isEmpty())
        assertEquals(uri, moved.kept.single().photoUri)
        assertEquals("new", moved.localReviews.single().identity)
        assertEquals("new", moved.processedEvents.single().identity)
        assertEquals(moved.localReviews, moved.undoEvents)
    }

    @Test fun cursorWritesDoNotRequeryLargeDecisionHistoryButRealChangesDo() = runBlocking {
        // Real Room invalidation and transaction work with synthetic history.
        db.withTransaction {
            repeat(10_000) { i ->
                dao.insertEvent(event("history-$i", "folder", mode = "pair:1").copy(state = "processed"))
            }
        }
        // Reproduce the old invalidation list while keeping the same decision
        // projection, so this measures actual rebuilds rather than emissions
        // of a StateFlow which may hide equal snapshots.
        val old = Channel<DecisionSnapshot>(Channel.UNLIMITED)
        val oldJob = launch(Dispatchers.Default) {
            db.invalidationTracker.createFlow("pending_decisions", "keep_reviews", "decision_events", "sort_progress")
                .map { dao.decisionSnapshot() }.collect { old.send(it) }
        }
        try {
            assertEquals(10_000, withTimeout(20_000) { old.receive() }.processedEvents.size)
            repeat(8) { i ->
                dao.saveProgress(SortProgress("pair:1", i.toLong(), i.toLong()))
                assertEquals(10_000, withTimeout(20_000) { old.receive() }.processedEvents.size)
            }
        } finally { oldJob.cancelAndJoin(); old.close() }

        val snapshots = Channel<DecisionSnapshot>(Channel.UNLIMITED)
        val cursors = Channel<List<String>>(Channel.UNLIMITED)
        val decisionJob = launch(Dispatchers.Default) { db.observeDecisionSnapshots().collect { snapshots.send(it) } }
        val cursorJob = launch(Dispatchers.Default) { dao.observeProgressKeys().collect { cursors.send(it) } }
        try {
            assertEquals(10_000, withTimeout(20_000) { snapshots.receive() }.processedEvents.size)
            assertEquals(listOf("pair:1"), withTimeout(20_000) { cursors.receive() })
            repeat(8) { i ->
                dao.saveProgress(SortProgress("pair:1", (i + 8).toLong(), (i + 8).toLong()))
                assertEquals(listOf("pair:1"), withTimeout(20_000) { cursors.receive() })
            }
            // New key (Home label) is also separate from classifications.
            dao.saveProgress(SortProgress("pair:2", 1, 1))
            assertEquals(setOf("pair:1", "pair:2"), withTimeout(20_000) { cursors.receive() }.toSet())
            assertNull("Cursor-only invalidations must not re-read 10,000 history rows",
                withTimeoutOrNull(500) { snapshots.receive() })
            val row = pending("real-change")
            assertTrue(dao.recordDecision(event(row.photoUri, "folder", row), row))
            val changed = withTimeout(20_000) { snapshots.receive() }
            assertEquals(listOf(row), changed.pending)
            assertEquals(10_000, changed.processedEvents.size)
            assertEquals(row.photoUri, changed.undoEvents.single().photoUri)
            // Confirm the original projection did nine reads of all history,
            // while the new projection did one initial + one actual mutation.
            println("DECISION_SNAPSHOT_REQUERY_PASS history=10000 cursor_writes=8 old_rebuilds=9 new_cursor_rebuilds=0")
        } finally {
            decisionJob.cancelAndJoin(); cursorJob.cancelAndJoin()
            snapshots.close(); cursors.close()
        }
    }

    @Test fun largeLocalCorrectionRetainsExactMembershipAndAtomicRollback() = runBlocking {
        val rows = (0 until 1000).map { pending("large-$it") }
        val initial = rows.map { event(it.photoUri, "folder", it) }
        assertTrue(dao.recordDecisionSet(initial, rows))
        val corrections = rows.map { event(it.photoUri, "keep") }
        val expected = rows.associateBy { it.photoUri }
        // A mismatch at the end must roll back the entire correction.
        try {
            dao.correctDecisionSet(corrections, emptyList(), expected - rows.last().photoUri, emptyMap())
            fail("Expected stale snapshot rejection")
        } catch (_: IllegalStateException) { }
        assertEquals(expected, dao.decisionSnapshot().pending.associateBy { it.photoUri })
        assertTrue(dao.correctDecisionSet(corrections, emptyList(), expected, emptyMap()))
        val snapshot = dao.decisionSnapshot()
        assertTrue(snapshot.pending.isEmpty())
        assertEquals(1000, snapshot.localReviews.size)
        assertEquals(1000, snapshot.kept.size)
    }

    @Test fun verifiedFailedPairDecisionRetargetAndUndoKeepsPriorKeepHistory() = runBlocking {
        val row = pending("failed-pair")
        assertTrue(dao.recordDecision(event(row.photoUri, "keep"), null))
        assertTrue(dao.recordDecision(event(row.photoUri, "folder", row, mode = "pair:1"), row))
        val failed = row.copy(operationState = "failed", errorMessage = "Prior request not applied")
        dao.savePending(failed)
        val trash = row.copy(target = "trash", destinationPath = null)
        assertTrue(dao.correctDecisionSet(listOf(event(row.photoUri, "trash", trash)), listOf(trash),
            mapOf(row.photoUri to failed), emptyMap()))
        val correction = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(correction.id, correction.identity))
        assertEquals(failed, dao.pendingFor(row.photoUri))
        val pairDecision = requireNotNull(dao.latestUndoEvent())
        assertEquals("folder", pairDecision.action)
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(pairDecision.id, pairDecision.identity))
        assertNull(dao.pendingFor(row.photoUri))
        assertNotNull(dao.keptFor(row.photoUri))
        assertEquals("keep", dao.latestUndoEvent()?.action)
    }

    /** Cross product, not isolated happy paths: the newer independent decision
     * must remain newest, failed/in-flight rows must not invent an Undo, and
     * physical completion permanently cuts off every pre-operation predecessor. */
    @Test fun composedDecisionChainsPreserveInvariantsAcross24FailureAndCompletionScenarios() = runBlocking {
        var scenario = 0
        suspend fun undoLatest(uri: String, identity: String) {
            val current = requireNotNull(dao.latestUndoEvent())
            assertEquals(uri, current.photoUri)
            val result = dao.undoRecorded(current.id, identity)
            assertTrue(result in setOf(LocalUndoResult.CURSOR_UNCHANGED, LocalUndoResult.RESTORED))
        }
        suspend fun checkInvariant() {
            val state = dao.decisionSnapshot()
            val active = state.undoEvents.map { it.photoUri }
            assertEquals(active.size, active.toSet().size)
            assertTrue(state.pending.map { it.photoUri }.toSet().intersect(state.kept.map { it.photoUri }.toSet()).isEmpty())
            assertTrue(state.undoEvents.all { it.state == "active" })
            assertTrue(state.processedEvents.none { processed -> state.undoEvents.any { it.id == processed.id } })
        }
        for (priorKeep in listOf(false, true)) {
            for (correction in listOf("none", "folder", "trash")) {
                for (priorFailure in listOf(false, true)) {
                    for (completed in listOf(false, true)) {
                        val uri = "chain-" + scenario++
                        val identity = "identity-$uri"
                        val other = "$uri-newer"
                        val original = pending(uri)
                        if (priorKeep) assertTrue(dao.recordDecision(event(uri, "keep"), null))
                        assertTrue(dao.recordDecision(event(uri, "folder", original, mode = "pair:1:scope:chain"), original))
                        checkInvariant()
                        val changed = when (correction) {
                            "folder" -> original.copy(destinationPath = "Pictures/Other/")
                            "trash" -> original.copy(target = "trash", destinationPath = null)
                            else -> original
                        }
                        if (correction != "none") {
                            assertTrue(dao.correctDecisionSet(listOf(event(uri, changed.target, changed)), listOf(changed),
                                mapOf(uri to original), emptyMap()))
                        }
                        val current = if (priorFailure) changed.copy(operationState = "failed", errorMessage = "synthetic failure") else changed
                        if (priorFailure) dao.savePending(current)
                        if (completed) {
                            dao.savePending(current.copy(operationState = "in_flight"))
                            val locked = requireNotNull(dao.latestUndoEvent())
                            assertEquals(uri, locked.photoUri)
                            assertEquals(LocalUndoResult.UNAVAILABLE, dao.undoRecorded(locked.id, identity))
                            assertNotNull(dao.pendingFor(uri))
                        }
                        checkInvariant()
                        assertTrue(dao.recordDecision(event(other, "defer"), null))
                        if (completed) {
                            if (changed.target == "trash") dao.completeVerifiedTrash(uri)
                            else dao.completeVerifiedMove(uri, "$identity-moved")
                            assertNull(dao.pendingFor(uri))
                        }
                        checkInvariant()
                        // The independent newer decision wins even after automatic Keep restoration.
                        undoLatest(other, "identity-$other")
                        if (completed) {
                            if (priorKeep && changed.target == "folder") {
                                assertEquals("keep", dao.activeEventFor(uri)?.action)
                                assertEquals("$identity-moved", dao.activeEventFor(uri)?.identity)
                                undoLatest(uri, "$identity-moved")
                            }
                            assertNull(dao.activeEventFor(uri))
                            assertNull(dao.pendingFor(uri))
                            assertNull(dao.keptFor(uri))
                            val processed = dao.decisionSnapshot().processedEvents.single { it.photoUri == uri }
                            assertEquals("pair:1:scope:chain", processed.modeKey)
                        } else {
                            val latest = requireNotNull(dao.latestUndoEvent())
                            assertEquals(uri, latest.photoUri)
                            assertEquals(LocalUndoResult.UNAVAILABLE, dao.undoRecorded(latest.id, "wrong-identity"))
                            assertEquals(current, dao.pendingFor(uri))
                            undoLatest(uri, identity)
                            if (correction != "none") {
                                assertEquals(original, dao.pendingFor(uri))
                                undoLatest(uri, identity)
                            }
                            assertNull(dao.pendingFor(uri))
                            if (priorKeep) {
                                assertEquals("keep", dao.activeEventFor(uri)?.action)
                                undoLatest(uri, identity)
                            }
                        }
                        checkInvariant()
                        assertNull(dao.activeEventFor(uri))
                        assertNull(dao.activeEventFor(other))
                        assertNull(dao.pendingFor(uri))
                        assertNull(dao.keptFor(uri))
                    }
                }
            }
        }
        assertEquals(24, scenario)
    }

    @Test fun removalCorrectionCanRestoreExactPendingWithoutPhysicalOperation() = runBlocking {
        val row = pending("removed")
        assertTrue(dao.recordDecision(event(row.photoUri, "folder", row), row))
        assertTrue(dao.correctDecisionSet(listOf(event(row.photoUri, "remove")), emptyList(),
            mapOf(row.photoUri to row), emptyMap()))
        assertNull(dao.pendingFor(row.photoUri))
        val removal = requireNotNull(dao.latestUndoEvent())
        assertEquals(LocalUndoResult.CURSOR_UNCHANGED, dao.undoRecorded(removal.id, removal.identity))
        assertEquals(row, dao.pendingFor(row.photoUri))
    }
}
