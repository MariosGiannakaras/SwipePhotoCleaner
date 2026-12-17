package com.marios.swipephotocleaner.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Preserve existing user decisions when the pre-move size snapshot is introduced. */
object DatabaseMigrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Old queued rows have no size snapshot; they retain NULL and are
            // checked using their existing path/name/modified timestamp.
            db.execSQL("ALTER TABLE pending_decisions ADD COLUMN sourceSize INTEGER")
        }
    }
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE sort_progress ADD COLUMN anchorVolume TEXT")
        }
    }
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE folder_pairs ADD COLUMN name TEXT")
            // Tied zero values retain the original createdAt/id order.
            db.execSQL("ALTER TABLE folder_pairs ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
        }
    }
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Existing exclusions continue to hide the full subtree.
            db.execSQL("ALTER TABLE global_exclusions ADD COLUMN excluded INTEGER NOT NULL DEFAULT 1")
        }
    }
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS batch_receipt (
                id INTEGER NOT NULL PRIMARY KEY, batchId TEXT NOT NULL,
                isTrash INTEGER NOT NULL, total INTEGER NOT NULL,
                processed INTEGER NOT NULL, verified INTEGER NOT NULL,
                status TEXT NOT NULL, updatedAt INTEGER NOT NULL)""".trimIndent())
        }
    }
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS destination_aliases (pathKey TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)")
        }
    }
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS decision_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                photoUri TEXT NOT NULL, identity TEXT NOT NULL, action TEXT NOT NULL,
                expectedQueue TEXT, modeKey TEXT, previousCaptureMs INTEGER, previousId INTEGER,
                previousVolume TEXT, expectedCaptureMs INTEGER, expectedId INTEGER, expectedVolume TEXT,
                createdAt INTEGER NOT NULL, state TEXT NOT NULL)""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS index_decision_events_photoUri_state ON decision_events (photoUri, state)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_decision_events_state_id ON decision_events (state, id)")
        }
    }
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS operation_history (
                batchId TEXT NOT NULL PRIMARY KEY, isTrash INTEGER NOT NULL, destinationPath TEXT,
                total INTEGER NOT NULL, processed INTEGER NOT NULL, verified INTEGER NOT NULL,
                status TEXT NOT NULL, updatedAt INTEGER NOT NULL)""".trimIndent())
            db.execSQL("""INSERT OR IGNORE INTO operation_history SELECT
                batchId,isTrash,NULL,total,processed,verified,status,updatedAt FROM batch_receipt""".trimIndent())
        }
    }
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS decision_predecessors (
                eventId INTEGER NOT NULL PRIMARY KEY, priorEventId INTEGER, priorReviewedAt INTEGER,
                prior_photoUri TEXT, prior_destinationPath TEXT, prior_target TEXT, prior_originalPath TEXT,
                prior_sourceVolume TEXT, prior_originalName TEXT, prior_captureMs INTEGER, prior_modifiedMs INTEGER,
                prior_sourceSize INTEGER, prior_expectedName TEXT, prior_expectedSha256 TEXT,
                prior_operationState TEXT, prior_errorMessage TEXT, prior_queuedAt INTEGER)""".trimIndent())
        }
    }

    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE pending_decisions ADD COLUMN sourceGeneration INTEGER")
            db.execSQL("ALTER TABLE decision_predecessors ADD COLUMN prior_sourceGeneration INTEGER")
        }
    }

    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Never invent a version for an old row: retain it for explicit review.
            db.execSQL("ALTER TABLE pending_decisions ADD COLUMN sourceVersion TEXT")
            db.execSQL("ALTER TABLE pending_decisions ADD COLUMN sourceAddedGeneration INTEGER")
            db.execSQL("ALTER TABLE decision_predecessors ADD COLUMN prior_sourceVersion TEXT")
            db.execSQL("ALTER TABLE decision_predecessors ADD COLUMN prior_sourceAddedGeneration INTEGER")
        }
    }

    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Existing intentional events (including legacy in-place Keep)
            // retain ID order. Do not infer chronology from wall-clock times.
            db.execSQL("ALTER TABLE decision_events ADD COLUMN undoOrderId INTEGER")
        }
    }
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE decision_events ADD COLUMN decisionBatchId TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_decision_events_decisionBatchId ON decision_events(decisionBatchId)")
        }
    }

    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS move_date_evidence (
                photoUri TEXT NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
                sourceAddedGeneration INTEGER NOT NULL, streamSha256 TEXT NOT NULL,
                beforeCaptureMs INTEGER, beforeModifiedMs INTEGER,
                afterCaptureMs INTEGER, afterModifiedMs INTEGER,
                zoneId TEXT NOT NULL, observedAt INTEGER NOT NULL)""".trimIndent())
            db.execSQL("""CREATE TABLE IF NOT EXISTS duplicate_date_evidence (
                photoUri TEXT NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
                sourceAddedGeneration INTEGER NOT NULL, originalSha256 TEXT NOT NULL,
                captureCandidates TEXT NOT NULL, truncated INTEGER NOT NULL,
                observedAt INTEGER NOT NULL)""".trimIndent())
        }
    }

    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS repair_journal (
                operationId TEXT NOT NULL PRIMARY KEY, photoUri TEXT NOT NULL,
                sourceRowId INTEGER NOT NULL, volume TEXT NOT NULL, folder TEXT NOT NULL,
                name TEXT NOT NULL, absolutePath TEXT NOT NULL, mime TEXT NOT NULL,
                sourceVersion TEXT NOT NULL, addedGeneration INTEGER NOT NULL,
                generation INTEGER NOT NULL, addedMs INTEGER NOT NULL, captureMs INTEGER,
                modifiedMs INTEGER NOT NULL, size INTEGER NOT NULL, device INTEGER NOT NULL,
                inode INTEGER NOT NULL, mtimeMs INTEGER NOT NULL, sha256 TEXT NOT NULL,
                targetCaptureMs INTEGER, temporaryMtimeMs INTEGER, targetName TEXT,
                stage TEXT NOT NULL, createdAtMs INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL)""".trimIndent())
        }
    }

    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Historical records cannot acquire a fabricated reviewed baseline.
            db.execSQL("ALTER TABLE repair_journal ADD COLUMN reindexEvidenceFingerprint TEXT")
        }
    }

    val MIGRATION_17_18 = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Earlier returned rows lack the exact observed generation.
            // Retain them as unresolved; never invent completion proof.
            db.execSQL("ALTER TABLE repair_journal ADD COLUMN reindexReturnedGeneration INTEGER")
        }
    }

    val MIGRATION_18_19 = object : Migration(18, 19) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Old rename intents have no returned proof and stay unresolved.
            db.execSQL("ALTER TABLE repair_journal ADD COLUMN renameReturnedEvidence TEXT")
        }
    }

    val MIGRATION_19_20 = object : Migration(19, 20) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS repair_operation_history (
                operationId TEXT NOT NULL PRIMARY KEY, batchId TEXT NOT NULL, position INTEGER NOT NULL,
                kind TEXT NOT NULL, photoUri TEXT NOT NULL, name TEXT NOT NULL, folder TEXT NOT NULL,
                beforeCaptureMs INTEGER, targetCaptureMs INTEGER, targetName TEXT,
                phase TEXT NOT NULL, outcome TEXT, stopReason TEXT,
                createdAtMs INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL)""".trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_repair_operation_history_batchId_position ON repair_operation_history(batchId, position)")
        }
    }
}
