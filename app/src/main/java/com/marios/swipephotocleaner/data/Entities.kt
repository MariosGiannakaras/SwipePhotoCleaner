package com.marios.swipephotocleaner.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.PrimaryKey

@Entity(tableName = "folder_pairs")
data class FolderPair(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val leftPath: String,
    val rightPath: String,
    val showLeftSource: Boolean = false,
    val showRightSource: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val name: String? = null,
    @ColumnInfo(defaultValue = "0") val sortOrder: Long = 0
) {
    // A single destination uses the existing two non-null path columns with
    // equal canonical paths and source flags. No new DB schema or cursor IDs.
    fun isSingleDestination() = com.marios.swipephotocleaner.core.FolderRules.sameDirectory(leftPath, rightPath)
    fun destinationPaths(): List<String> = if (isSingleDestination()) listOf(leftPath) else listOf(leftPath, rightPath)
    fun destinationForSwipe(right: Boolean): String = if (right && !isSingleDestination()) rightPath else leftPath
    fun displayName(): String = name?.takeIf { it.isNotBlank() }
        ?: destinationPaths().joinToString(" / ") { it.trimEnd('/').substringAfterLast('/') }
}

/** Shared by whole volume-relative directory identity, independently of pair lifetime. */
@Entity(tableName = "destination_aliases")
data class DestinationAlias(@PrimaryKey val pathKey: String, val name: String)

@Entity(tableName = "pending_decisions")
data class PendingDecision(
    @PrimaryKey val photoUri: String,
    val destinationPath: String?, // null only for system trash
    val target: String, // folder or trash
    val originalPath: String,
    val sourceVolume: String,
    val originalName: String,
    val captureMs: Long?,
    val modifiedMs: Long?,
    val sourceSize: Long? = null, // MediaStore SIZE at swipe time, checked again before move
    val expectedName: String? = null,
    val expectedSha256: String? = null,
    val operationState: String = "pending", // pending, in_flight, failed, quarantined (locked)
    val errorMessage: String? = null,
    val queuedAt: Long = System.currentTimeMillis(),
    val sourceGeneration: Long? = null, // provider generation at the decision, if available
    val sourceVersion: String? = null,
    val sourceAddedGeneration: Long? = null
)

@Entity(tableName = "global_exclusions")
data class ExcludedFolder(
    @PrimaryKey val path: String,
    @ColumnInfo(defaultValue = "1") val excluded: Boolean = true
)

/** Preserve case-spelling in storage while matching whole directory components. */
fun List<ExcludedFolder>.asFolderRules(): Map<String, Boolean> = associate { it.path to it.excluded }

@Entity(tableName = "keep_reviews")
data class KeepReview(@PrimaryKey val photoUri: String, val reviewedAt: Long = System.currentTimeMillis())

@Entity(tableName = "sort_progress")
data class SortProgress(
    @PrimaryKey val modeKey: String, // keep-trash or pair:<id>
    val anchorCaptureMs: Long,
    val anchorId: Long,
    val anchorVolume: String? = null
)

/** Aggregate non-authorizing receipt. PendingDecision remains the media journal.
 * Trash verification commits each checked row with its receipt; Android may
 * already have trashed unchecked rows. Interrupted moves may lag provider changes. */
@Entity(tableName = "batch_receipt")
data class BatchReceipt(
    @PrimaryKey val id: Int = 1,
    val batchId: String,
    val isTrash: Boolean,
    val total: Int,
    val processed: Int = 0,
    val verified: Int = 0,
    val status: String = "running", // running, completed, stopped, interrupted
    val updatedAt: Long = System.currentTimeMillis()
)

/** Persistent, non-authorizing operation history with destination attribution. */
@Entity(tableName = "operation_history")
data class OperationReceipt(
    @PrimaryKey val batchId: String,
    val isTrash: Boolean,
    val destinationPath: String?,
    val total: Int,
    val processed: Int,
    val verified: Int,
    val status: String,
    val updatedAt: Long
)

/** Non-authorizing baseline from a verified physical move, retained even if
 * immediate index dates match so a later rescan can detect a change. Never
 * interpret external timestamps as original capture evidence. One per URI. */
@Entity(tableName = "move_date_evidence")
data class MoveDateEvidence(
    @PrimaryKey val photoUri: String,
    val sourceVersion: String,
    val sourceAddedGeneration: Long,
    val streamSha256: String,
    val beforeCaptureMs: Long?,
    val beforeModifiedMs: Long?,
    val afterCaptureMs: Long?,
    val afterModifiedMs: Long?,
    val zoneId: String,
    val observedAt: Long
)

// Read-only original-byte-linked observations saved with an explicit duplicate
// decision before Android trash. One bounded record per surviving URI.
@Entity(tableName = "duplicate_date_evidence")
data class DuplicateDateEvidence(
    @PrimaryKey val photoUri: String,
    val sourceVersion: String,
    val sourceAddedGeneration: Long,
    val originalSha256: String,
    val captureCandidates: String,
    val truncated: Boolean,
    val observedAt: Long
)
