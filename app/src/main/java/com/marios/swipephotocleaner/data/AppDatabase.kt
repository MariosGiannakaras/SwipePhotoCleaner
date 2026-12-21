package com.marios.swipephotocleaner.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import com.marios.swipephotocleaner.core.FolderRules
import com.marios.swipephotocleaner.core.baseSortMode

enum class QueueEditResult {
    APPLIED, SELECTION_CHANGED, SAME_DESTINATION, INVALID_DESTINATION
}

data class DecisionSnapshot(
    val pending: List<PendingDecision>,
    val kept: List<KeepReview>,
    val localReviews: List<DecisionEvent>,
    val undoEvents: List<DecisionEvent>,
    val processedEvents: List<DecisionEvent>
)

@Dao
interface OrganizerDao {
    @Query("SELECT * FROM folder_pairs ORDER BY sortOrder ASC, createdAt ASC, id ASC")
    fun observePairs(): Flow<List<FolderPair>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePair(pair: FolderPair): Long

    @Query("SELECT * FROM folder_pairs WHERE id = :id LIMIT 1")
    suspend fun pairFor(id: Long): FolderPair?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM folder_pairs")
    suspend fun maxPairOrder(): Long

    @Query("SELECT id FROM folder_pairs ORDER BY sortOrder ASC, createdAt ASC, id ASC")
    suspend fun orderedPairIds(): List<Long>

    @Query("UPDATE folder_pairs SET sortOrder = :position WHERE id = :id")
    suspend fun setPairOrder(id: Long, position: Long)

    @Transaction
    suspend fun savePairWithOrder(pair: FolderPair): Long? {
        val previous = if (pair.id != 0L) pairFor(pair.id) ?: return null else null
        require(OrganizerConfig.validPath(pair.leftPath) && OrganizerConfig.validPath(pair.rightPath)) {
            "Folder paths must be within the configuration format limit"
        }
        require(OrganizerConfig.validName(pair.name) || (previous != null && previous.name == pair.name)) {
            "Setup name must be within the configuration format limit"
        }
        val canonical = if (pair.isSingleDestination()) {
            require(pair.showLeftSource == pair.showRightSource) { "Single destination source options must agree" }
            pair.copy(rightPath = pair.leftPath)
        } else pair
        return savePair(canonical.copy(
            createdAt = previous?.createdAt ?: pair.createdAt,
            sortOrder = previous?.sortOrder ?: (maxPairOrder() + 1)
        ))
    }

    /** Reject stale reorder requests; no queue, cursor or pair identity changes. */
    @Transaction
    suspend fun reorderPairs(ids: List<Long>): Boolean {
        val current = orderedPairIds()
        if (ids.size != current.size || ids.toSet() != current.toSet()) return false
        ids.forEachIndexed { index, id -> setPairOrder(id, index.toLong()) }
        return true
    }

    @Delete
    suspend fun deletePair(pair: FolderPair)

    @Query("SELECT * FROM destination_aliases")
    fun observeDestinationAliases(): Flow<List<DestinationAlias>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDestinationAlias(alias: DestinationAlias)

    @Query("DELETE FROM destination_aliases WHERE pathKey = :pathKey")
    suspend fun clearDestinationAlias(pathKey: String)

    /** Null means unchanged; blank explicitly restores the derived leaf. */
    @Transaction
    suspend fun savePairAndAliases(pair: FolderPair, leftAlias: String?, rightAlias: String?): Long? {
        val previous = if (pair.id != 0L) pairFor(pair.id) ?: return null else null
        val saved = savePairWithOrder(pair.copy(name = previous?.name)) ?: return null
        suspend fun update(path: String, draft: String?) {
            if (draft == null) return
            val key = FolderRules.directoryKey(path)
            val name = draft.trim()
            require(OrganizerConfig.validAliasDraft(draft)) { "Folder alias must be within the configuration format limit" }
            if (name.isBlank() || name == path.trimEnd('/').substringAfterLast('/'))
                clearDestinationAlias(key)
            else putDestinationAlias(DestinationAlias(key, name))
        }
        if (pair.isSingleDestination()) {
            require(leftAlias == null || rightAlias == null || leftAlias == rightAlias) {
                "Single destination aliases must agree"
            }
            update(pair.leftPath, leftAlias ?: rightAlias)
        } else {
            update(pair.leftPath, leftAlias)
            update(pair.rightPath, rightAlias)
        }
        return saved
    }

    @Query("SELECT COUNT(*) FROM pending_decisions WHERE target = 'folder' AND destinationPath = :path")
    suspend fun pendingDestinationCount(path: String): Int

    @Query("DELETE FROM sort_progress WHERE modeKey = :base OR substr(modeKey, 1, length(:base) + 1) = :base || ':'")
    suspend fun clearPairProgress(base: String)

    /** Remove configuration only. The confirmation names/counts come from the
     * saved pair, never unsaved editor drafts; guard changes before deleting. */
    @Transaction
    suspend fun removePairIfUnchanged(pair: FolderPair, leftCount: Int, rightCount: Int): Boolean {
        if (pair.id <= 0 || pairFor(pair.id) != pair ||
            pendingDestinationCount(pair.leftPath) != leftCount ||
            (if (pair.isSingleDestination()) 0 else pendingDestinationCount(pair.rightPath)) != rightCount) return false
        deletePair(pair)
        clearPairProgress("pair:${pair.id}")
        return true
    }

    @Query("SELECT * FROM pending_decisions ORDER BY queuedAt ASC, photoUri ASC")
    fun observePending(): Flow<List<PendingDecision>>

    @Query("SELECT * FROM pending_decisions")
    suspend fun allPending(): List<PendingDecision>

    // An index change affects decision fingerprints and chronological cursors.
    // Until durable identity migration is supported, do not invalidate local
    // history, pending operations, or a cursor anchored to this physical row.
    @Query("""SELECT (EXISTS(SELECT 1 FROM pending_decisions WHERE photoUri = :uri)
        OR EXISTS(SELECT 1 FROM keep_reviews WHERE photoUri = :uri)
        OR EXISTS(SELECT 1 FROM decision_events WHERE photoUri = :uri
            AND state IN ('active', 'processed', 'processed_revisited', 'unresolved'))
        OR EXISTS(SELECT 1 FROM sort_progress WHERE anchorId = :id
            AND (anchorVolume IS NULL OR anchorVolume = :volume)))""")
    suspend fun hasDateRefreshConflict(uri: String, id: Long, volume: String): Boolean

    // Advisory pre-review snapshot; the single-row conflict query remains
    // authoritative inside queueLock immediately before dispatch.
    @Query("""SELECT photoUri FROM pending_decisions WHERE photoUri IN (:uris)
        UNION SELECT photoUri FROM keep_reviews WHERE photoUri IN (:uris)
        UNION SELECT photoUri FROM decision_events WHERE photoUri IN (:uris)
            AND state IN ('active', 'processed', 'processed_revisited', 'unresolved')
        UNION SELECT photoUri FROM repair_journal WHERE photoUri IN (:uris)
            AND stage NOT IN ('VERIFIED', 'UNCHANGED')""")
    suspend fun dateRefreshProtectedUris(uris: List<String>): List<String>

    @Query("SELECT * FROM sort_progress WHERE anchorId IN (:ids)")
    suspend fun dateRefreshProtectedAnchors(ids: List<Long>): List<SortProgress>

    // History is deliberately separate from the write-ahead recovery journal.
    @Insert
    suspend fun insertRepairHistory(items: List<RepairHistoryItem>)

    @Query("SELECT * FROM repair_operation_history ORDER BY createdAtMs DESC, batchId, position")
    suspend fun allRepairHistory(): List<RepairHistoryItem>

    @Query("SELECT * FROM repair_operation_history WHERE batchId = :batchId ORDER BY position")
    suspend fun repairHistoryFor(batchId: String): List<RepairHistoryItem>

    @Query("SELECT * FROM repair_journal ORDER BY createdAtMs DESC, operationId")
    suspend fun allRepairJournals(): List<RepairJournalEntry>

    @Transaction
    suspend fun repairHistorySnapshot() = RepairHistorySnapshot(allRepairHistory(), allRepairJournals())

    @Query("UPDATE repair_operation_history SET phase = 'EXECUTING', updatedAtMs = MAX(updatedAtMs, :now) WHERE batchId = :batchId AND phase = 'AWAITING_CONSENT'")
    suspend fun markRepairHistoryExecuting(batchId: String, now: Long): Int

    @Update
    suspend fun updateRepairHistory(items: List<RepairHistoryItem>): Int

    @Transaction
    suspend fun finishRepairHistory(expected: List<RepairHistoryItem>, receiptUris: List<String>?,
        outcomes: List<String>?, reason: String, executionEntered: Boolean, now: Long) {
        if (expected.isEmpty()) return
        val current = repairHistoryFor(expected.first().batchId)
        if (current.size != expected.size || current.any { it.phase == "FINAL" } ||
            current.zip(expected).any { (a, b) ->
                a.copy(phase = b.phase, updatedAtMs = b.updatedAtMs) != b
            }) return
        val exact = receiptUris == expected.map { it.photoUri } && outcomes?.size == expected.size &&
            outcomes.all { it in setOf("VERIFIED", "REFUSED", "UNCHANGED", "UNRESOLVED", "NOT_ATTEMPTED") } &&
            (executionEntered || outcomes.all { it == "REFUSED" || it == "NOT_ATTEMPTED" })
        val mismatch = (receiptUris != null || outcomes != null) && !exact
        val fallback = if (executionEntered || mismatch) "UNKNOWN" else "NOT_ATTEMPTED"
        val final = current.mapIndexed { index, item ->
            item.copy(phase = "FINAL", outcome = if (exact) requireNotNull(outcomes)[index] else fallback,
                stopReason = if (mismatch) "RECEIPT_MISMATCH" else reason,
                updatedAtMs = maxOf(item.updatedAtMs, now))
        }
        check(updateRepairHistory(final) == final.size)
    }

    // Durable repair records are not consent or proof of a physical mutation.
    @Query("SELECT * FROM repair_journal WHERE operationId = :operationId LIMIT 1")
    suspend fun repairJournalFor(operationId: String): RepairJournalEntry?

    @Query("SELECT * FROM repair_journal WHERE stage NOT IN ('VERIFIED', 'UNCHANGED') ORDER BY createdAtMs, operationId")
    suspend fun unresolvedRepairJournals(): List<RepairJournalEntry>

    @Query("SELECT EXISTS(SELECT 1 FROM repair_journal WHERE stage NOT IN ('VERIFIED', 'UNCHANGED'))")
    suspend fun hasUnresolvedRepairJournal(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM repair_journal WHERE stage NOT IN ('VERIFIED', 'UNCHANGED'))")
    fun observeUnresolvedRepairJournal(): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM repair_journal WHERE photoUri = :uri AND stage NOT IN ('VERIFIED', 'UNCHANGED'))")
    suspend fun hasUnresolvedRepairFor(uri: String): Boolean

    @Query("""SELECT EXISTS(SELECT 1 FROM repair_journal WHERE sourceRowId = :id
        AND (:volume IS NULL OR volume = :volume) AND stage NOT IN ('VERIFIED', 'UNCHANGED'))""")
    suspend fun hasUnresolvedRepairAnchor(id: Long, volume: String?): Boolean

    suspend fun repairAnchorProtected(cursor: SortProgress?): Boolean =
        cursor != null && hasUnresolvedRepairAnchor(cursor.anchorId, cursor.anchorVolume)

    suspend fun repairEventProtected(event: DecisionEvent): Boolean =
        hasUnresolvedRepairFor(event.photoUri) || repairAnchorProtected(event.previousCursor()) ||
            repairAnchorProtected(event.expectedCursor())


    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRepairJournal(entry: RepairJournalEntry): Long

    @Query("""UPDATE repair_journal SET stage = :nextStage, updatedAtMs = :updatedAtMs,
        reindexReturnedGeneration = :returnedGeneration, renameReturnedEvidence = :returnedRenameEvidence
        WHERE operationId = :operationId AND stage = :expectedStage AND updatedAtMs = :expectedUpdatedAtMs""")
    suspend fun compareAndSetRepairStage(operationId: String, expectedStage: String,
        expectedUpdatedAtMs: Long, nextStage: String, updatedAtMs: Long, returnedGeneration: Long?,
        returnedRenameEvidence: String?): Int

    /** One unresolved repair at a time; no replacement and no stale local
     * decision/cursor mutation. Callers must also hold the shared operation lock. */
    @Transaction
    suspend fun prepareRepairJournal(entry: RepairJournalEntry): Boolean {
        if (!entry.isNew() || hasUnresolvedRepairJournal() ||
            hasDateRefreshConflict(entry.photoUri, entry.sourceRowId, entry.volume)) return false
        return insertRepairJournal(entry) != -1L
    }

    /** Persist an intent BEFORE each external operation. Do not mark RETURNED
     * or VERIFIED without callback/readback and local reconciliation evidence.
     * Terminal/unresolved rows never authorize a replay. */
    @Transaction
    suspend fun advanceRepairJournal(operationId: String, expectedStage: String,
        nextStage: String, updatedAtMs: Long, returnedGeneration: Long? = null,
        expectedRow: RepairJournalEntry? = null, returnedRenameEvidence: String? = null): Boolean {
        val current = repairJournalFor(operationId) ?: return false
        if ((expectedRow != null && current != expectedRow) ||
            current.stage != expectedStage || updatedAtMs < current.updatedAtMs ||
            !current.permitsTransition(nextStage, returnedGeneration, returnedRenameEvidence)) return false
        // Enforce the single-attempt fence and local-state invariant inside
        // the transaction at every forward step, not only reindex completion.
        // Closing an unstarted record or retaining uncertainty makes no new
        // provider claim and must remain possible for conservative recovery.
        if (nextStage != "UNCHANGED" && nextStage != "UNRESOLVED" &&
            (unresolvedRepairJournals() != listOf(current) ||
                hasDateRefreshConflict(current.photoUri, current.sourceRowId, current.volume))) return false
        return compareAndSetRepairStage(operationId, expectedStage, current.updatedAtMs,
            nextStage, updatedAtMs, returnedGeneration ?: current.reindexReturnedGeneration,
            returnedRenameEvidence ?: current.renameReturnedEvidence) == 1
    }

    /** Startup's independently observed no-write closure must preserve the
     * singleton invariant inside Room, not just before provider readback.
     * Retain the existing PREPARED-only legacy transition semantics. */
    @Transaction
    suspend fun closeObservedUnstartedRepair(expected: RepairJournalEntry, nowMs: Long): Boolean {
        if (expected.stage != "PREPARED" || !expected.permitsTransition("UNCHANGED") ||
            nowMs < expected.updatedAtMs || unresolvedRepairJournals() != listOf(expected) ||
            repairJournalFor(expected.operationId) != expected) return false
        return compareAndSetRepairStage(expected.operationId, expected.stage, expected.updatedAtMs,
            "UNCHANGED", nowMs, null, null) == 1
    }

    /** Read-only recovery may close only the exact independently observed
     * returned row, never an intent or an unrelated changed journal. */
    @Transaction
    suspend fun closeObservedReturnedReindex(expected: RepairJournalEntry, nowMs: Long): Boolean {
        if (expected.stage != "REINDEX_RETURNED" || !expected.permitsTransition("VERIFIED") ||
            nowMs < expected.updatedAtMs || unresolvedRepairJournals() != listOf(expected) ||
            repairJournalFor(expected.operationId) != expected ||
            hasDateRefreshConflict(expected.photoUri, expected.sourceRowId, expected.volume)) return false
        return compareAndSetRepairStage(expected.operationId, expected.stage, expected.updatedAtMs,
            "VERIFIED", nowMs, expected.reindexReturnedGeneration, null) == 1
    }

    @Transaction
    suspend fun closeObservedReturnedRename(expected: RepairJournalEntry, nowMs: Long): Boolean {
        if (expected.stage != "RENAME_RETURNED" || !expected.permitsTransition("VERIFIED") ||
            nowMs < expected.updatedAtMs || unresolvedRepairJournals() != listOf(expected) ||
            repairJournalFor(expected.operationId) != expected ||
            hasDateRefreshConflict(expected.photoUri, expected.sourceRowId, expected.volume)) return false
        return compareAndSetRepairStage(expected.operationId, expected.stage, expected.updatedAtMs,
            "VERIFIED", nowMs, null, expected.renameReturnedEvidence) == 1
    }

    @Query("SELECT * FROM pending_decisions WHERE photoUri = :uri LIMIT 1")
    suspend fun pendingFor(uri: String): PendingDecision?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePending(item: PendingDecision)

    @Query("DELETE FROM pending_decisions WHERE photoUri IN (:uris)")
    suspend fun removePendingChunk(uris: List<String>)

    /** Select all is not limited by Android's consent cap. Bound SQL variables
     * and make a large list removal atomic; Room rolls back all chunks on failure. */
    @Transaction
    suspend fun removePending(uris: List<String>) {
        uris.chunked(500).forEach { chunk ->
            removePendingChunk(chunk)
            invalidateQueueEvents(chunk)
        }
    }

    /** Preserve an orphan journal while removing it from the active queue.
     * Only the recovery path may call this after positively observing a
     * different provider identity and excluding live operations. No receipt
     * of completed work, Undo, or authorization is created. */
    @Transaction
    suspend fun retireObsoleteOperation(expected: PendingDecision): Boolean {
        if (!expected.operationLocked || pendingFor(expected.photoUri) != expected) return false
        val old = activeEventFor(expected.photoUri)
        val archiveId = insertEvent(DecisionEvent(
            photoUri = expected.photoUri, identity = "unresolved:" + expected.decisionFingerprint(),
            action = "archive", expectedQueue = expected.decisionFingerprint(), modeKey = null,
            previousCaptureMs = null, previousId = null, previousVolume = null,
            expectedCaptureMs = null, expectedId = null, expectedVolume = null,
            createdAt = System.currentTimeMillis(), state = "unresolved"
        ))
        savePredecessor(DecisionPredecessor(archiveId, old?.id, null, expected))
        removePending(listOf(expected.photoUri))
        return true
    }

    /** Atomic metadata-only recovery; uncertain identities retain the URI lock. */
    @Transaction
    suspend fun archiveUnresolvedOperations(expected: List<PendingDecision>, obsolete: Set<String>): Boolean {
        val uris = expected.map { it.photoUri }.toSet()
        if (expected.isEmpty() || uris.size != expected.size || !uris.containsAll(obsolete) ||
            expected.any { !it.operationLocked || pendingFor(it.photoUri) != it }) return false
        for (row in expected) {
            if (row.photoUri in obsolete) {
                check(retireObsoleteOperation(row))
            } else savePending(row.copy(operationState = "quarantined",
                errorMessage = "Archived unresolved. No retry or file change was authorized. " +
                    "Restore access and retry verification; this record protects the original URI."))
        }
        return true
    }

    /** Review edits are all-or-nothing; stale/in-flight rows cannot be replaced or removed. */
    @Transaction
    suspend fun retargetSelected(uris: Set<String>, rawPath: String): QueueEditResult {
        if (unresolvedRepairJournals().any { it.photoUri in uris }) return QueueEditResult.SELECTION_CHANGED
        val path = FolderRules.normalize(rawPath) ?: return QueueEditResult.INVALID_DESTINATION
        val rows = allPending().filter { it.photoUri in uris }
        if (uris.isEmpty() || rows.size != uris.size ||
            rows.any { it.operationLocked || it.target != "folder" })
            return QueueEditResult.SELECTION_CHANGED
        if (rows.any { FolderRules.sameDirectory(it.originalPath, path) })
            return QueueEditResult.SAME_DESTINATION
        rows.forEach { entry ->
            savePending(entry.copy(
                target = "folder", destinationPath = path,
                expectedName = null, expectedSha256 = null,
                operationState = "pending", errorMessage = null
            ))
        }
        uris.toList().chunked(500).forEach { invalidateQueueEvents(it) }
        return QueueEditResult.APPLIED
    }

    /** Explicit local correction across trash and folder queues, not a
     * provider operation. Existing verified-operation evidence is cleared. */
    @Transaction
    suspend fun retargetUnified(uris: Set<String>, target: String, rawPath: String?): QueueEditResult {
        if (unresolvedRepairJournals().any { it.photoUri in uris }) return QueueEditResult.SELECTION_CHANGED
        val path = if (target == "folder") rawPath?.let(FolderRules::normalize)
            ?: return QueueEditResult.INVALID_DESTINATION else null
        if (target !in listOf("folder", "trash")) return QueueEditResult.INVALID_DESTINATION
        val rows = allPending().filter { it.photoUri in uris }
        if (uris.isEmpty() || rows.size != uris.size ||
            rows.any { it.operationLocked || it.target !in listOf("folder", "trash") })
            return QueueEditResult.SELECTION_CHANGED
        if (path != null && rows.any { FolderRules.sameDirectory(it.originalPath, path) })
            return QueueEditResult.SAME_DESTINATION
        val changed = rows.filter { it.target != target || it.destinationPath != path }
        changed.forEach { row ->
            savePending(row.copy(
                target = target, destinationPath = path, expectedName = null, expectedSha256 = null,
                operationState = "pending", errorMessage = null
            ))
        }
        changed.map { it.photoUri }.chunked(500).forEach { invalidateQueueEvents(it) }
        return QueueEditResult.APPLIED
    }

    @Transaction
    suspend fun keepSelected(rows: List<PendingDecision>, events: List<DecisionEvent>): QueueEditResult {
        if (events.any { repairEventProtected(it) }) return QueueEditResult.SELECTION_CHANGED
        val uris = rows.map { it.photoUri }.toSet()
        if (rows.isEmpty() || uris.size != rows.size || events.map { it.photoUri }.toSet() != uris ||
            events.any { it.action != "keep" } || rows.any { it.operationLocked } ||
            allPending().filter { it.photoUri in uris }.toSet() != rows.toSet()) return QueueEditResult.SELECTION_CHANGED
        check(correctDecisionSet(events, emptyList(), rows.associateBy { it.photoUri }, emptyMap())) { "Keep state changed" }
        return QueueEditResult.APPLIED
    }

    @Transaction
    suspend fun removeSelected(uris: Set<String>, expected: List<PendingDecision>? = null): QueueEditResult {
        if (unresolvedRepairJournals().any { it.photoUri in uris }) return QueueEditResult.SELECTION_CHANGED
        val rows = allPending().filter { it.photoUri in uris }
        if (uris.isEmpty() || rows.size != uris.size || rows.any { it.operationLocked } ||
            (expected != null && (expected.size != uris.size || rows.toSet() != expected.toSet())))
            return QueueEditResult.SELECTION_CHANGED
        removePending(uris.toList())
        return QueueEditResult.APPLIED
    }

    @Query("SELECT * FROM global_exclusions ORDER BY path")
    fun observeExclusions(): Flow<List<ExcludedFolder>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addExclusion(item: ExcludedFolder)

    @Delete
    suspend fun removeExclusion(item: ExcludedFolder)

    @Query("SELECT * FROM global_exclusions")
    suspend fun allExclusions(): List<ExcludedFolder>

    @Delete
    suspend fun removeExclusionRows(items: List<ExcludedFolder>)

    /** Set this entire subtree to the chosen state. Keep only overrides that
     * differ from its nearest ancestor, and never leave orphan exceptions. */
    @Transaction
    suspend fun setFolderExcluded(path: String, excluded: Boolean) {
        val normalized = FolderRules.normalize(path) ?: return
        val current = allExclusions()
        val subtree = current.filter { FolderRules.isWithin(it.path, normalized) }
        val inherited = FolderRules.isExcluded(normalized,
            current.filterNot { it in subtree }.asFolderRules())
        if (subtree.isNotEmpty()) removeExclusionRows(subtree)
        if (excluded != inherited) {
            require(OrganizerConfig.validPath(normalized)) { "Folder rule path exceeds the configuration format limit" }
            addExclusion(ExcludedFolder(normalized, excluded))
        }
    }

    @Query("SELECT * FROM keep_reviews")
    fun observeKept(): Flow<List<KeepReview>>

    @Query("SELECT * FROM keep_reviews WHERE photoUri = :uri LIMIT 1")
    suspend fun keptFor(uri: String): KeepReview?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markKept(review: KeepReview)

    @Query("DELETE FROM keep_reviews WHERE photoUri = :uri")
    suspend fun deleteKeptRow(uri: String)

    @Query("UPDATE decision_events SET state = 'invalid' WHERE photoUri = :uri AND state = 'active' AND action = 'keep'")
    suspend fun invalidateKeptEvent(uri: String)

    @Transaction
    suspend fun removeKept(uri: String) {
        deleteKeptRow(uri)
        invalidateKeptEvent(uri)
    }

    /** A completed swipe must persist its decision and next cursor together. */
    @Transaction
    suspend fun queueAndAdvance(item: PendingDecision, cursor: SortProgress): Boolean {
        if (hasUnresolvedRepairFor(item.photoUri) || repairAnchorProtected(cursor)) return false
        if (pendingFor(item.photoUri) != null) return false
        savePending(item)
        saveProgress(cursor)
        return true
    }

    @Transaction
    suspend fun keepAndAdvance(review: KeepReview, cursor: SortProgress): Boolean {
        if (hasUnresolvedRepairFor(review.photoUri) || repairAnchorProtected(cursor)) return false
        if (pendingFor(review.photoUri) != null || keptFor(review.photoUri) != null) return false
        markKept(review)
        saveProgress(cursor)
        return true
    }

    @Transaction
    suspend fun undoAndRestore(
        photoUri: String,
        wasKeep: Boolean,
        previousCursor: SortProgress,
        expectedCursor: SortProgress
    ): Boolean {
        if (hasUnresolvedRepairFor(photoUri) || repairAnchorProtected(previousCursor)) return false
        if (previousCursor.modeKey != expectedCursor.modeKey ||
            progressFor(previousCursor.modeKey) != expectedCursor) return false
        if (wasKeep) {
            if (keptFor(photoUri) == null) return false
            removeKept(photoUri)
        } else {
            val decision = pendingFor(photoUri) ?: return false
            if (decision.operationState != "pending") return false
            removePending(listOf(photoUri))
        }
        saveProgress(previousCursor)
        return true
    }

    @Query("""SELECT MAX(createdAt) FROM decision_events WHERE state != 'undone' AND
        action IN ('keep','folder','trash') AND (modeKey = :base OR substr(modeKey,1,length(:base)+1) = :base || ':')""")
    suspend fun lastReviewedAt(base: String): Long?

    @Query("SELECT * FROM decision_events WHERE state = 'active' ORDER BY COALESCE(undoOrderId, id) DESC, id DESC")
    fun observeUndoEvent(): Flow<List<DecisionEvent>>

    @Query("""SELECT * FROM decision_events WHERE state = 'active' AND
        ((action = 'keep' AND EXISTS (SELECT 1 FROM keep_reviews WHERE photoUri = decision_events.photoUri
        AND reviewedAt = decision_events.createdAt)) OR action = 'defer') AND
        NOT EXISTS (SELECT 1 FROM pending_decisions WHERE photoUri = decision_events.photoUri)""")
    fun observeLocalReviews(): Flow<List<DecisionEvent>>

    @Query("SELECT * FROM decision_events WHERE state = 'unresolved' ORDER BY id DESC")
    suspend fun unresolvedOperationEvents(): List<DecisionEvent>

    @Query("SELECT * FROM decision_events WHERE state = 'active' ORDER BY COALESCE(undoOrderId, id) DESC, id DESC LIMIT 1")
    suspend fun latestUndoEvent(): DecisionEvent?

    @Query("""SELECT * FROM decision_events WHERE state = 'active' AND
        (COALESCE(undoOrderId, id) > (SELECT COALESCE(undoOrderId, id) FROM decision_events WHERE id = :id) OR
        (COALESCE(undoOrderId, id) = (SELECT COALESCE(undoOrderId, id) FROM decision_events WHERE id = :id) AND id > :id))
        ORDER BY COALESCE(undoOrderId, id) DESC, id DESC""")
    suspend fun newerActiveEvents(id: Long): List<DecisionEvent>

    @Query("SELECT * FROM decision_events WHERE id = :id LIMIT 1")
    suspend fun eventFor(id: Long): DecisionEvent?

    @Query("SELECT * FROM decision_events WHERE photoUri = :uri AND state = 'active' LIMIT 1")
    suspend fun activeEventFor(uri: String): DecisionEvent?

    @Query("UPDATE decision_events SET state = :state WHERE id = :id AND state = 'active'")
    suspend fun closeEvent(id: Long, state: String)

    @Query("UPDATE decision_events SET state = 'invalid' WHERE photoUri IN (:uris) AND action IN ('folder', 'trash') AND state = 'active'")
    suspend fun invalidateQueueEvents(uris: List<String>)

    @Insert
    suspend fun insertEvent(event: DecisionEvent): Long

    /** The queue, classification, event and cursor are one atomic Room write.
     * Legacy URI-only Keep rows are retained until an explicit new decision,
     * but cannot prove which current file was kept. */
    @Transaction
    suspend fun recordDecision(event: DecisionEvent, item: PendingDecision?): Boolean {
        if (repairEventProtected(event)) return false
        val uri = event.photoUri
        if (event.id != 0L || event.undoOrderId != null || event.state != "active" || pendingFor(uri) != null) return false
        if (event.modeKey != null && isProcessedInMode(uri, event.identity, baseSortMode(event.modeKey))) return false
        val existing = activeEventFor(uri)
        val sameReview = existing?.takeIf { it.identity == event.identity &&
            it.action in listOf("keep", "defer") }
        // Keep expresses preservation, not completion of folder sorting.
        // An explicit pair decision (including the inspected-photo trash shortcut)
        // can temporarily supersede it, with exact Undo.
        val priorKeep = sameReview?.takeIf { it.action == "keep" && event.action in listOf("folder", "defer", "trash") &&
            event.modeKey?.startsWith("pair:") == true &&
            keptFor(uri)?.reviewedAt == it.createdAt }
        if (sameReview != null && priorKeep == null) return false
        when (event.action) {
            "keep", "defer", "remove" -> if (item != null || event.expectedQueue != null) return false
            "folder", "trash" -> if (item == null || item.photoUri != uri ||
                item.target != event.action || item.operationState != "pending" ||
                item.decisionFingerprint() != event.expectedQueue) return false
            else -> return false
        }
        if (existing != null) closeEvent(existing.id, if (priorKeep != null) "superseded" else "invalid")
        removeKept(uri)
        if (event.action == "keep") markKept(KeepReview(uri, event.createdAt))
        if (item != null) savePending(item)
        event.expectedCursor()?.let { saveProgress(it) }
        val id = insertEvent(event)
        if (priorKeep != null) savePredecessor(DecisionPredecessor(id, priorKeep.id, priorKeep.createdAt, null))
        return true
    }

    @Transaction
    suspend fun recordDecisionSet(events: List<DecisionEvent>, items: List<PendingDecision>): Boolean {
        if (events.any { repairEventProtected(it) }) return false
        val eventUris = events.mapTo(HashSet(events.size)) { it.photoUri }
        val byUri = items.associateBy { it.photoUri }
        if (events.isEmpty() || eventUris.size != events.size || byUri.size != items.size ||
            !eventUris.containsAll(byUri.keys)) return false
        // Any failure rolls back this entire transaction, including previously
        // recorded items. No partially accepted group can become actionable.
        events.forEach { event ->
            check(recordDecision(event, byUri[event.photoUri])) { "Local decision changed" }
        }
        return true
    }

    @Insert
    suspend fun savePredecessor(value: DecisionPredecessor)

    @Query("SELECT * FROM decision_predecessors WHERE eventId = :id")
    suspend fun predecessorFor(id: Long): DecisionPredecessor?

    @Query("UPDATE decision_events SET state = 'active' WHERE id = :id AND state = 'superseded'")
    suspend fun restoreSuperseded(id: Long)

    /** Replace only the exact states the user inspected; all group members
     * succeed or the transaction rolls back. No provider mutation/cursor write. */
    @Transaction
    suspend fun correctDecisionSet(events: List<DecisionEvent>, items: List<PendingDecision>,
        expectedPending: Map<String, PendingDecision>, expectedReviews: Map<String, DecisionEvent>,
        includedSourcePaths: Map<String, String>? = null,
        dateEvidence: List<DuplicateDateEvidence> = emptyList(),
        outsideEvidencePaths: Map<String, String> = emptyMap(),
        requiredOutsideSurvivors: List<Map<String, String>> = emptyList(),
        enforceSwipeExclusions: Boolean = true): Boolean {
        // A protected frame is neither an actionable selection nor evidence
        // for retaining another copy. Read once before any group mutation.
        val protectedUris = unresolvedRepairJournals().mapTo(HashSet()) { it.photoUri }
        if (events.any { it.photoUri in protectedUris || repairEventProtected(it) } ||
            dateEvidence.any { it.photoUri in protectedUris } ||
            outsideEvidencePaths.keys.any { it in protectedUris } ||
            requiredOutsideSurvivors.any { group -> group.keys.any { it in protectedUris } }) return false
        val eventUris = events.mapTo(HashSet(events.size)) { it.photoUri }
        val byUri = items.associateBy { it.photoUri }
        if (events.isEmpty() || eventUris.size != events.size || events.any { it.modeKey != null } ||
            byUri.size != items.size || !eventUris.containsAll(byUri.keys) ||
            !eventUris.containsAll(expectedPending.keys) || !eventUris.containsAll(expectedReviews.keys)) return false
        // Swipe-origin decisions respect the live effective rules at the
        // transaction boundary. Independent tools retain path/identity checks.
        if (includedSourcePaths != null) {
            if (includedSourcePaths.keys != eventUris) return false
            val rules = allExclusions().asFolderRules()
            if ((enforceSwipeExclusions && includedSourcePaths.values.any { FolderRules.isExcluded(it, rules) }) ||
                items.any { includedSourcePaths[it.photoUri] != it.originalPath }) return false
        }
        // A larger exact set may rely on a copy outside the two selected
        // folders. Check every such set inside this transaction, independently
        // of optional date evidence (including equal-date or undated copies).
        if (requiredOutsideSurvivors.isNotEmpty()) {
            if (includedSourcePaths == null) return false
            val rules = allExclusions().asFolderRules()
            val seen = HashSet<String>()
            for (group in requiredOutsideSurvivors) {
                if (group.isEmpty() || group.keys.any { it in eventUris || !seen.add(it) }) return false
                var available = false
                for ((uri, path) in group) {
                    if ((!enforceSwipeExclusions || !FolderRules.isExcluded(path, rules)) && pendingFor(uri) == null) available = true
                }
                if (!available) return false
            }
        }
        if (dateEvidence.isNotEmpty() || outsideEvidencePaths.isNotEmpty()) {
            if (includedSourcePaths == null || dateEvidence.map { it.photoUri }.distinct().size != dateEvidence.size ||
                dateEvidence.any { !it.valid() }) return false
            val keeps = events.filter { it.action == "keep" }.map { it.photoUri }.toSet()
            val evidenceUris = dateEvidence.map { it.photoUri }.toSet()
            val rules = allExclusions().asFolderRules()
            if (outsideEvidencePaths.keys.any { it in eventUris || it !in evidenceUris } ||
                (enforceSwipeExclusions && outsideEvidencePaths.values.any { FolderRules.isExcluded(it, rules) }) ||
                dateEvidence.any { it.photoUri !in keeps && it.photoUri !in outsideEvidencePaths }) return false
            for (uri in outsideEvidencePaths.keys) if (pendingFor(uri) != null) return false
        }
        events.forEach { event ->
            val uri = event.photoUri
            val pending = pendingFor(uri)
            val old = activeEventFor(uri)
            val kept = keptFor(uri)
            val review = old?.takeIf { it.identity == event.identity && it.action in listOf("keep", "defer") &&
                (it.action == "defer" || kept?.reviewedAt == it.createdAt) && pending == null }
            check(pending == expectedPending[uri] && pending?.operationLocked != true &&
                review == expectedReviews[uri] && (kept == null || review?.action == "keep")) {
                "Local decision changed or Keep identity is unverified"
            }
            // Restore old active event on Undo only if it represented the current exact local state.
            val validOld = old?.takeIf { it.identity == event.identity &&
                (review == it || pending?.let { row -> !row.operationLocked && row.selectionFingerprint() == it.expectedQueue } == true) }
            if (old != null) closeEvent(old.id, if (validOld != null) "superseded" else "invalid")
            if (pending != null) removePendingChunk(listOf(uri))
            removeKept(uri)
            check(recordDecision(event, byUri[uri])) { "Local decision changed" }
            val new = requireNotNull(activeEventFor(uri))
            if (pending != null || review != null)
                savePredecessor(DecisionPredecessor(new.id, validOld?.id,
                    kept?.reviewedAt?.takeIf { review?.action == "keep" }, pending))
        }
        for (evidence in dateEvidence) {
            saveDuplicateDateEvidence(mergeDuplicateDateEvidence(duplicateDateEvidenceFor(evidence.photoUri), evidence))
        }
        return true
    }

    /** Follow only exact superseded local history; never restore a Keep for a different media identity. */
    suspend fun priorKeepForPending(uri: String): DecisionEvent? {
        val current = activeEventFor(uri) ?: return null
        if (current.action !in listOf("folder", "trash")) return null
        var id = predecessorFor(current.id)?.priorEventId
        while (id != null) {
            val prior = eventFor(id) ?: return null
            if (prior.state != "superseded" || prior.photoUri != uri || prior.identity != current.identity) return null
            if (prior.action == "keep") return prior
            id = predecessorFor(prior.id)?.priorEventId?.takeIf { it < prior.id }
        }
        return null
    }

    // Compatibility guard for Keep events reactivated in place by older builds.
    // An earlier local event cannot restore any predecessor across a physical receipt.
    @Query("SELECT EXISTS(SELECT 1 FROM decision_events WHERE photoUri = :uri AND id > :id AND state IN ('processed', 'processed_revisited'))")
    suspend fun hasPhysicalCompletionAfter(uri: String, id: Long): Boolean

    @Query("SELECT * FROM decision_events WHERE state IN ('processed', 'processed_revisited') AND modeKey IS NOT NULL")
    fun observeProcessedEvents(): Flow<List<DecisionEvent>>

    @Query("""SELECT EXISTS(SELECT 1 FROM decision_events WHERE photoUri = :uri AND identity = :identity
        AND state = 'processed' AND (modeKey = :base OR substr(modeKey,1,length(:base)+1) = :base || ':'))""")
    suspend fun isProcessedInMode(uri: String, identity: String, base: String): Boolean

    @Query("""UPDATE decision_events SET state = 'processed_revisited'
        WHERE photoUri = :uri AND identity = :identity AND state = 'processed'
        AND (modeKey = :base OR substr(modeKey,1,length(:base)+1) = :base || ':')""")
    suspend fun reopenProcessed(uri: String, identity: String, base: String): Int

    @Transaction
    suspend fun revisitProcessed(uri: String, identity: String, base: String): Boolean {
        if (hasUnresolvedRepairFor(uri)) return false
        if (pendingFor(uri) != null) return false
        val review = activeEventFor(uri)
        if (review?.identity == identity && (review.action == "defer" ||
            (base == "keep-trash" && review.action == "keep"))) return false
        return reopenProcessed(uri, identity, base) > 0
    }

    @Query("SELECT * FROM pending_decisions ORDER BY queuedAt ASC, photoUri ASC")
    suspend fun readOrderedPending(): List<PendingDecision>

    @Query("SELECT * FROM keep_reviews")
    suspend fun readKept(): List<KeepReview>

    @Query("SELECT * FROM decision_events WHERE state = 'active' ORDER BY COALESCE(undoOrderId, id) DESC, id DESC")
    suspend fun readActiveEvents(): List<DecisionEvent>

    @Query("SELECT * FROM decision_events WHERE state IN ('processed', 'processed_revisited') AND modeKey IS NOT NULL")
    suspend fun readProcessedEvents(): List<DecisionEvent>

    /** All decision-facing lists belong to the same committed Room transaction. */
    @Transaction
    suspend fun decisionSnapshot(): DecisionSnapshot {
        val pending = readOrderedPending()
        val kept = readKept()
        val active = readActiveEvents()
        val pendingUris = pending.mapTo(HashSet(pending.size)) { it.photoUri }
        val keptByUri = kept.associateBy { it.photoUri }
        val reviews = active.filter { it.photoUri !in pendingUris &&
            (it.action == "defer" || (it.action == "keep" && keptByUri[it.photoUri]?.reviewedAt == it.createdAt)) }
        return DecisionSnapshot(pending, kept, reviews, active, readProcessedEvents())
    }

    @Query("""UPDATE decision_events SET state = 'processed', modeKey = :scope,
        identity = COALESCE(:verifiedMovedIdentity, identity) WHERE id = :id AND state = 'active'""")
    suspend fun markProcessed(id: Long, scope: String?, verifiedMovedIdentity: String?)

    /** Verified provider result is a non-Undo event. Preserve scope attribution
     * through local retargets, but never attribute a global Compare action to a new scope. */
    suspend fun recordPhysicalCompletion(uri: String, movedIdentity: String? = null) {
        val active = activeEventFor(uri) ?: return
        if (active.action !in listOf("folder", "trash")) return
        var scope = active.modeKey
        var priorId = predecessorFor(active.id)?.priorEventId
        while (scope == null && priorId != null) {
            val prior = eventFor(priorId) ?: break
            if (prior.photoUri != uri || prior.identity != active.identity || prior.state != "superseded") break
            if (prior.action in listOf("folder", "trash")) scope = prior.modeKey
            priorId = predecessorFor(prior.id)?.priorEventId?.takeIf { it < prior.id }
        }
        markProcessed(active.id, scope, movedIdentity)
    }

    @Transaction
    suspend fun completeVerifiedTrash(uri: String) {
        recordPhysicalCompletion(uri)
        removePending(listOf(uri))
    }

    /** A service-verified trash result and its progress/history commit
     * together, including the case where the process dies before notification. */
    @Transaction
    suspend fun completeVerifiedTrashWithReceipt(uri: String, receipt: BatchReceipt) {
        completeVerifiedTrash(uri)
        saveBatchReceipt(receipt)
    }

    @Transaction
    suspend fun saveBatchFailureWithReceipt(entry: PendingDecision?, receipt: BatchReceipt) {
        if (entry != null) savePending(entry)
        saveBatchReceipt(receipt)
    }

    @Query("SELECT * FROM duplicate_date_evidence WHERE photoUri = :uri LIMIT 1")
    suspend fun duplicateDateEvidenceFor(uri: String): DuplicateDateEvidence?

    @Query("SELECT * FROM duplicate_date_evidence")
    suspend fun allDuplicateDateEvidence(): List<DuplicateDateEvidence>

    @Query("SELECT * FROM duplicate_date_evidence WHERE photoUri IN (:uris)")
    suspend fun duplicateDateEvidenceForUris(uris: List<String>): List<DuplicateDateEvidence>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDuplicateDateEvidence(evidence: DuplicateDateEvidence)

    @Query("SELECT * FROM move_date_evidence WHERE photoUri = :uri LIMIT 1")
    suspend fun moveDateEvidenceFor(uri: String): MoveDateEvidence?

    @Query("SELECT * FROM move_date_evidence")
    suspend fun allMoveDateEvidence(): List<MoveDateEvidence>

    @Query("SELECT * FROM move_date_evidence WHERE photoUri IN (:uris)")
    suspend fun moveDateEvidenceForUris(uris: List<String>): List<MoveDateEvidence>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMoveDateEvidence(evidence: MoveDateEvidence)

    @Transaction
    suspend fun completeVerifiedMove(uri: String, movedIdentity: String?,
                                     dateEvidence: MoveDateEvidence? = null, receipt: BatchReceipt? = null) {
        require(receipt == null || !receipt.isTrash)
        // The observation and clearing the physical queue must commit together.
        if (dateEvidence != null) {
            require(dateEvidence.photoUri == uri)
            saveMoveDateEvidence(dateEvidence)
        }
        val previous = priorKeepForPending(uri)
        recordPhysicalCompletion(uri, movedIdentity)
        removePending(listOf(uri))
        if (previous != null && movedIdentity != null) {
            // A fresh identity/event cuts the physical boundary, but automatic
            // restoration is not a newer intentional user decision. Carry the
            // original insertion order across repeated verified moves.
            insertEvent(previous.copy(id = 0, identity = movedIdentity, state = "active",
                undoOrderId = previous.undoOrderId ?: previous.id, decisionBatchId = null,
                previousCaptureMs = null, previousId = null, previousVolume = null,
                expectedCaptureMs = null, expectedId = null, expectedVolume = null))
            markKept(KeepReview(uri, previous.createdAt))
        }
        // Like trash, publish the verified row and its receipt/history in
        // one transaction, before the service's cancellable progress callback.
        if (receipt != null) saveBatchReceipt(receipt)
    }

    /** Re-review changes only local classification, never provider bytes. */
    @Transaction
    suspend fun revisitReview(uri: String, identity: String): Boolean {
        if (hasUnresolvedRepairFor(uri)) return false
        if (pendingFor(uri) != null) return false
        val event = activeEventFor(uri)
        if (event == null) {
            if (keptFor(uri) == null) return false
        } else {
            if (event.action !in listOf("keep", "defer") || event.identity != identity) return false
            closeEvent(event.id, "revisited")
            if (event.action == "defer") {
                val prior = predecessorFor(event.id)
                val keep = prior?.priorEventId?.let { eventFor(it) }
                if (prior?.priorQueue == null && keep?.state == "superseded" && keep.action == "keep" &&
                    keep.photoUri == uri && keep.identity == identity && prior?.priorReviewedAt == keep.createdAt) {
                    restoreSuperseded(keep.id)
                    markKept(KeepReview(uri, keep.createdAt))
                    return true
                }
            }
        }
        removeKept(uri)
        return true
    }

    @Transaction
    suspend fun undoRecorded(id: Long, verifiedIdentity: String?, unavailableNewer: Set<Long> = emptySet()): LocalUndoResult {
        val event = eventFor(id) ?: return LocalUndoResult.STALE
        if (repairEventProtected(event)) return LocalUndoResult.UNAVAILABLE
        if (event.state != "active" || newerActiveEvents(id).any { it.id !in unavailableNewer } ||
            activeEventFor(event.photoUri)?.id != event.id) return LocalUndoResult.STALE
        val pending = pendingFor(event.photoUri)
        val kept = keptFor(event.photoUri)
        val valid = when (event.action) {
            "folder", "trash" -> pending != null && !pending.operationLocked &&
                pending.selectionFingerprint() == event.expectedQueue && kept == null
            "keep" -> pending == null && kept?.reviewedAt == event.createdAt
            "defer", "remove" -> pending == null && kept == null
            else -> false
        }
        if (!valid) {
            // In-flight work is not an Undo target; leave its record until
            // consent/recovery resolves the outcome rather than consume it.
            if (pending?.operationLocked == true) return LocalUndoResult.UNAVAILABLE
            closeEvent(id, "invalid")
            return LocalUndoResult.STALE
        }
        if (verifiedIdentity == null || verifiedIdentity != event.identity) return LocalUndoResult.UNAVAILABLE
        closeEvent(id, "undone")
        if (pending != null) removePending(listOf(event.photoUri))
        if (event.action == "keep") removeKept(event.photoUri)
        predecessorFor(id)?.takeUnless { hasPhysicalCompletionAfter(event.photoUri, id) }?.let { prior ->
            prior.priorQueue?.let { savePending(it) }
            prior.priorReviewedAt?.let { markKept(KeepReview(event.photoUri, it)) }
            prior.priorEventId?.let { restoreSuperseded(it) }
        }
        val expected = event.expectedCursor()
        val previous = event.previousCursor()
        if (expected != null && previous != null && progressFor(expected.modeKey) == expected) {
            saveProgress(previous)
            return LocalUndoResult.RESTORED
        }
        return LocalUndoResult.CURSOR_UNCHANGED
    }

    @Query("SELECT * FROM decision_events WHERE decisionBatchId = :batchId AND state = 'active' ORDER BY id DESC")
    suspend fun activeDecisionBatch(batchId: String): List<DecisionEvent>

    /** Undo all still-active members of one explicit local operation. A
     * processed or subsequently corrected member is never physically undone.
     * Throw on a failed member to roll back every earlier reversal. */
    @Transaction
    suspend fun undoDecisionBatch(batchId: String, expected: Map<Long, String>,
        unavailableNewer: Set<Long>): LocalUndoResult {
        val members = activeDecisionBatch(batchId)
        if (members.any { repairEventProtected(it) }) return LocalUndoResult.UNAVAILABLE
        if (members.isEmpty() || members.map { it.id }.toSet() != expected.keys)
            return LocalUndoResult.STALE
        var restored = false
        members.forEach { event ->
            val result = undoRecorded(event.id, expected[event.id], unavailableNewer)
            check(result == LocalUndoResult.RESTORED || result == LocalUndoResult.CURSOR_UNCHANGED) {
                "Grouped decision is no longer reversible"
            }
            if (result == LocalUndoResult.RESTORED) restored = true
        }
        return if (restored) LocalUndoResult.RESTORED else LocalUndoResult.CURSOR_UNCHANGED
    }

    @Query("SELECT * FROM batch_receipt WHERE id = 1")
    fun observeBatchReceipt(): Flow<List<BatchReceipt>>

    @Query("SELECT * FROM batch_receipt WHERE id = 1")
    suspend fun lastBatchReceipt(): BatchReceipt?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCurrentBatchReceipt(receipt: BatchReceipt)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveOperationHistory(receipt: OperationReceipt)

    @Query("SELECT * FROM operation_history WHERE batchId = :id LIMIT 1")
    suspend fun operationFor(id: String): OperationReceipt?

    @Query("SELECT * FROM operation_history ORDER BY updatedAt DESC, batchId DESC")
    fun observeOperationHistory(): Flow<List<OperationReceipt>>

    @Transaction
    suspend fun saveBatchReceipt(receipt: BatchReceipt) = saveBatchReceiptWithDestination(receipt, null)

    @Transaction
    suspend fun saveBatchReceiptWithDestination(receipt: BatchReceipt, destination: String?) {
        val previous = operationFor(receipt.batchId)
        saveCurrentBatchReceipt(receipt)
        saveOperationHistory(OperationReceipt(receipt.batchId, receipt.isTrash,
            destination ?: previous?.destinationPath, receipt.total, receipt.processed,
            receipt.verified, receipt.status, receipt.updatedAt))
    }

    @Query("DELETE FROM batch_receipt WHERE batchId = :batchId")
    suspend fun clearBatchReceipt(batchId: String)

    @Query("SELECT * FROM folder_pairs")
    suspend fun allPairs(): List<FolderPair>

    @Query("SELECT * FROM destination_aliases")
    suspend fun allAliases(): List<DestinationAlias>

    /** Additive configuration merge; no queue, review or cursor writes. */
    @Transaction
    suspend fun importConfiguration(config: OrganizerConfig): ConfigImportResult {
        // Freeze pre-existing destinations, not destinations added by this import.
        // Distinct setups within an empty destination group survive a restore.
        val existing = allPairs()
        val protectedDestinations = existing.map(::pairDestinations).toSet()
        val exact = existing.map(::pairConfigurationKey).toMutableSet()
        val rules = allExclusions().associate { FolderRules.directoryKey(it.path) to it.excluded }.toMutableMap()
        val aliases = allAliases().associate { it.pathKey to it.name }.toMutableMap()
        var pairCount = 0; var ruleCount = 0; var aliasCount = 0
        var duplicates = 0; var pairConflicts = 0; var ruleConflicts = 0; var aliasConflicts = 0
        config.pairs.forEach { pair ->
            val key = pairConfigurationKey(pair)
            when {
                key in exact -> duplicates++
                key.destinations in protectedDestinations -> pairConflicts++
                else -> {
                    checkNotNull(savePairWithOrder(pair.copy(id = 0, createdAt = System.currentTimeMillis())))
                    exact.add(key)
                    pairCount++
                }
            }
        }
        config.exclusions.forEach { rule ->
            val key = FolderRules.directoryKey(rule.path)
            if (key !in rules) { addExclusion(rule); rules[key] = rule.excluded; ruleCount++ }
            else if (rules[key] != rule.excluded) ruleConflicts++
        }
        config.aliases.forEach { alias ->
            if (alias.pathKey !in aliases) { putDestinationAlias(alias); aliases[alias.pathKey] = alias.name; aliasCount++ }
            else if (aliases[alias.pathKey] != alias.name) aliasConflicts++
        }
        return ConfigImportResult(pairCount, ruleCount, aliasCount, duplicates, pairConflicts, ruleConflicts, aliasConflicts)
    }

    @Query("SELECT modeKey FROM sort_progress")
    fun observeProgressKeys(): Flow<List<String>>

    @Query("SELECT * FROM sort_progress WHERE modeKey = :key LIMIT 1")
    suspend fun progressFor(key: String): SortProgress?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun writeSortProgress(progress: SortProgress)

    @Transaction
    suspend fun saveProgress(progress: SortProgress) {
        check(!repairAnchorProtected(progress)) { "A previous photo repair is unresolved." }
        writeSortProgress(progress)
    }
}

@Database(
    entities = [
        FolderPair::class,
        PendingDecision::class,
        ExcludedFolder::class,
        KeepReview::class,
        SortProgress::class,
        BatchReceipt::class,
        DestinationAlias::class,
        DecisionEvent::class,
        OperationReceipt::class,
        DecisionPredecessor::class,
        MoveDateEvidence::class,
        DuplicateDateEvidence::class,
        RepairJournalEntry::class,
        RepairHistoryItem::class
    ],
    version = 20,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): OrganizerDao

    // Cursor-only writes do not authorize actions or change classification.
    // Keep every decision-facing relation in one transaction on relevant
    // invalidations; progress-key labels are observed separately.
    fun observeDecisionSnapshots(): Flow<DecisionSnapshot> = invalidationTracker.createFlow(
        "pending_decisions", "keep_reviews", "decision_events"
    ).map { dao().decisionSnapshot() }

    fun observeRepairHistory(): Flow<RepairHistorySnapshot> = invalidationTracker.createFlow(
        "repair_operation_history", "repair_journal"
    ).map { dao().repairHistorySnapshot() }

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null
        fun get(context: Context): AppDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "swipe-photo-cleaner.db"
            ).addMigrations(DatabaseMigrations.MIGRATION_1_2, DatabaseMigrations.MIGRATION_2_3,
                DatabaseMigrations.MIGRATION_3_4, DatabaseMigrations.MIGRATION_4_5,
                DatabaseMigrations.MIGRATION_5_6, DatabaseMigrations.MIGRATION_6_7,
                DatabaseMigrations.MIGRATION_7_8, DatabaseMigrations.MIGRATION_8_9, DatabaseMigrations.MIGRATION_9_10,
                DatabaseMigrations.MIGRATION_10_11, DatabaseMigrations.MIGRATION_11_12,
                DatabaseMigrations.MIGRATION_12_13, DatabaseMigrations.MIGRATION_13_14, DatabaseMigrations.MIGRATION_14_15,
                DatabaseMigrations.MIGRATION_15_16, DatabaseMigrations.MIGRATION_16_17,
                 DatabaseMigrations.MIGRATION_17_18, DatabaseMigrations.MIGRATION_18_19,
                DatabaseMigrations.MIGRATION_19_20).build().also { INSTANCE = it }
        }
    }
}
