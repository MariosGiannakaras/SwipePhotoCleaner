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
}
