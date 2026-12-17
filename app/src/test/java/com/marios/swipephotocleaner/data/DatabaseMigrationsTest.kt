package com.marios.swipephotocleaner.data

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Validate the actual SQLite migration without exporting or copying personal data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatabaseMigrationsTest {
    @Test fun generationMigrationPreservesLegacyPendingAndPredecessorRows() {
        val context = RuntimeEnvironment.getApplication()
        val name = "generation-v10-migration-probe.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE pending_decisions (photoUri TEXT PRIMARY KEY, originalName TEXT NOT NULL)")
                db.execSQL("CREATE TABLE decision_predecessors (eventId INTEGER PRIMARY KEY, prior_photoUri TEXT)")
                db.execSQL("INSERT INTO pending_decisions VALUES ('synthetic:1', 'before.jpg')")
                db.execSQL("INSERT INTO decision_predecessors VALUES (7, 'synthetic:1')")
                db.version = 10
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Unexpected fresh DB")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        DatabaseMigrations.MIGRATION_10_11.migrate(db)
                    }
                }).build()
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            try {
                val db = helper.writableDatabase
                db.query("SELECT photoUri, originalName, sourceGeneration FROM pending_decisions").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("synthetic:1", it.getString(0))
                    assertEquals("before.jpg", it.getString(1))
                    assertTrue(it.isNull(2))
                }
                db.query("SELECT eventId, prior_photoUri, prior_sourceGeneration FROM decision_predecessors").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(7L, it.getLong(0))
                    assertEquals("synthetic:1", it.getString(1))
                    assertTrue(it.isNull(2))
                }
            } finally { helper.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun undoOrderMigrationPreservesLegacyEventIdentityAndChronology() {
        val context = RuntimeEnvironment.getApplication()
        val name = "undo-order-v12-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE decision_events (id INTEGER PRIMARY KEY, identity TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("INSERT INTO decision_events VALUES (3, 'a', 200), (4, 'b', 100)")
                db.version = 12
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object : SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Unexpected fresh DB")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        DatabaseMigrations.MIGRATION_12_13.migrate(db)
                        DatabaseMigrations.MIGRATION_13_14.migrate(db)
                    }
                }).build()
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            try {
                helper.writableDatabase.query("SELECT id, identity, createdAt, undoOrderId, decisionBatchId FROM decision_events ORDER BY COALESCE(undoOrderId, id) DESC").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(4L, it.getLong(0))
                    assertEquals("b", it.getString(1))
                    assertEquals(100L, it.getLong(2))
                    assertTrue(it.isNull(3))
                    assertTrue(it.isNull(4))
                    assertTrue(it.moveToNext())
                    assertEquals(3L, it.getLong(0))
                    assertEquals("a", it.getString(1))
                    assertTrue(it.isNull(3))
                    assertTrue(it.isNull(4))
                    assertFalse(it.moveToNext())
                }
            } finally { helper.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun migrationAddsNullableSourceSizeWithoutChangingPendingRows() {
        val context = RuntimeEnvironment.getApplication()
        val name = "source-size-migration-probe.db"
        context.deleteDatabase(name)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE pending_decisions (photoUri TEXT NOT NULL PRIMARY KEY, originalName TEXT NOT NULL)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO pending_decisions(photoUri, originalName) VALUES('synthetic:1', 'before.jpg')")
            DatabaseMigrations.MIGRATION_1_2.migrate(db)
            db.query("SELECT photoUri, originalName, sourceSize FROM pending_decisions")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("synthetic:1", cursor.getString(0))
                    assertEquals("before.jpg", cursor.getString(1))
                    assertTrue(cursor.isNull(2))
                    assertFalse(cursor.moveToNext())
                }
        } finally {
            helper.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun opensRealVersionOneDatabaseWithPendingRowsViaRoomSix() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        verifyLegacyRepairEvidenceMigration(context)
        verifyLegacyReturnedGenerationMigration(context)
        verifyLegacyRenameReceiptMigration(context)
        val name = "legacy-v1-to-v2-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { legacy ->
                legacy.execSQL("""CREATE TABLE IF NOT EXISTS `folder_pairs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `leftPath` TEXT NOT NULL, `rightPath` TEXT NOT NULL,
                    `showLeftSource` INTEGER NOT NULL, `showRightSource` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL)""".trimIndent())
                legacy.execSQL("""CREATE TABLE IF NOT EXISTS `pending_decisions` (
                    `photoUri` TEXT NOT NULL PRIMARY KEY, `destinationPath` TEXT,
                    `target` TEXT NOT NULL, `originalPath` TEXT NOT NULL,
                    `sourceVolume` TEXT NOT NULL, `originalName` TEXT NOT NULL,
                    `captureMs` INTEGER, `modifiedMs` INTEGER,
                    `expectedName` TEXT, `expectedSha256` TEXT,
                    `operationState` TEXT NOT NULL, `errorMessage` TEXT,
                    `queuedAt` INTEGER NOT NULL)""".trimIndent())
                legacy.execSQL("CREATE TABLE IF NOT EXISTS `global_exclusions` (`path` TEXT NOT NULL PRIMARY KEY)")
                legacy.execSQL("CREATE TABLE IF NOT EXISTS `keep_reviews` (`photoUri` TEXT NOT NULL PRIMARY KEY, `reviewedAt` INTEGER NOT NULL)")
                legacy.execSQL("CREATE TABLE IF NOT EXISTS `sort_progress` (`modeKey` TEXT NOT NULL PRIMARY KEY, `anchorCaptureMs` INTEGER NOT NULL, `anchorId` INTEGER NOT NULL)")
                legacy.execSQL("""INSERT INTO pending_decisions (
                    photoUri, destinationPath, target, originalPath, sourceVolume,
                    originalName, captureMs, modifiedMs, expectedName,
                    expectedSha256, operationState, errorMessage, queuedAt
                ) VALUES ('content://media/external_primary/images/media/9',
                          'Pictures/Sorted/', 'folder', 'DCIM/Camera/',
                          'external_primary', 'legacy.jpg', NULL, 1730000000000,
                          NULL, NULL, 'pending', NULL, 1720000000000)""".trimIndent())
                legacy.execSQL("INSERT INTO sort_progress VALUES ('pair:9', 123, 7)")
                legacy.execSQL("INSERT INTO folder_pairs VALUES (9, 'Pictures/Left/', 'Pictures/Right/', 0, 1, 100)")
                legacy.execSQL("INSERT INTO folder_pairs VALUES (7, 'Pictures/Other/', 'Pictures/Again/', 0, 0, 200)")
                legacy.execSQL("INSERT INTO global_exclusions VALUES ('Pictures/Old/')")
                legacy.execSQL("PRAGMA user_version = 1")
            }
            val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(DatabaseMigrations.MIGRATION_1_2, DatabaseMigrations.MIGRATION_2_3,
                    DatabaseMigrations.MIGRATION_3_4, DatabaseMigrations.MIGRATION_4_5, DatabaseMigrations.MIGRATION_5_6, DatabaseMigrations.MIGRATION_6_7, DatabaseMigrations.MIGRATION_7_8, DatabaseMigrations.MIGRATION_8_9, DatabaseMigrations.MIGRATION_9_10, DatabaseMigrations.MIGRATION_10_11, DatabaseMigrations.MIGRATION_11_12, DatabaseMigrations.MIGRATION_12_13, DatabaseMigrations.MIGRATION_13_14, DatabaseMigrations.MIGRATION_14_15, DatabaseMigrations.MIGRATION_15_16, DatabaseMigrations.MIGRATION_16_17, DatabaseMigrations.MIGRATION_17_18, DatabaseMigrations.MIGRATION_18_19, DatabaseMigrations.MIGRATION_19_20)
                .allowMainThreadQueries()
                .build()
            try {
                val uri = "content://media/external_primary/images/media/9"
                val original = requireNotNull(migrated.dao().pendingFor(uri))
                assertNull(migrated.dao().moveDateEvidenceFor(uri))
                assertNull(migrated.dao().duplicateDateEvidenceFor(uri))
                assertFalse(migrated.dao().hasUnresolvedRepairJournal())
                assertTrue(migrated.dao().unresolvedRepairJournals().isEmpty())
                assertEquals(20, migrated.openHelper.writableDatabase.version)
                assertTrue(migrated.dao().repairHistorySnapshot().items.isEmpty())
                assertNull(migrated.dao().lastBatchReceipt())
                assertTrue(migrated.dao().observeLocalReviews().first().isEmpty())
                assertTrue(migrated.dao().observeUndoEvent().first().isEmpty())
                assertTrue(migrated.dao().observeDestinationAliases().first().isEmpty())
                migrated.dao().putDestinationAlias(DestinationAlias("pictures/left/", "Left custom"))
                assertEquals("Left custom", migrated.dao().observeDestinationAliases().first().single().name)
                val receipt = BatchReceipt(batchId = "migration-probe", isTrash = false,
                    total = 3, processed = 1, verified = 1, status = "interrupted")
                migrated.dao().saveBatchReceipt(receipt)
                assertEquals(receipt, migrated.dao().lastBatchReceipt())
                assertEquals(listOf(ExcludedFolder("Pictures/Old/", true)), migrated.dao().allExclusions())
                migrated.dao().setFolderExcluded("Pictures/Old/Allowed/", false)
                assertEquals(mapOf("Pictures/Old/" to true, "Pictures/Old/Allowed/" to false),
                    migrated.dao().allExclusions().asFolderRules())
                assertEquals(listOf(9L, 7L), migrated.dao().orderedPairIds())
                val pair = requireNotNull(migrated.dao().pairFor(9L))
                assertNull(pair.name)
                assertEquals(0L, pair.sortOrder)
                assertTrue(pair.showRightSource)
                assertEquals("Pictures/Right/", pair.rightPath)
                assertEquals("legacy.jpg", original.originalName)
                assertNull(original.sourceSize)
                assertNull(original.sourceGeneration)
                assertNull(original.sourceVersion)
                assertNull(original.sourceAddedGeneration)
                assertEquals(SortProgress("pair:9", 123L, 7L), migrated.dao().progressFor("pair:9"))
                val updated = SortProgress("pair:9", 123L, 7L, "0123-4567")
                migrated.dao().saveProgress(updated)
                assertEquals(updated, migrated.dao().progressFor("pair:9"))
                migrated.dao().savePending(original.copy(sourceSize = 1234L))
                assertEquals(1234L, migrated.dao().pendingFor(uri)?.sourceSize)
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun verifyLegacyRepairEvidenceMigration(context: Context) {
        val name = "repair-evidence-v16-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE repair_journal (operationId TEXT NOT NULL PRIMARY KEY, stage TEXT NOT NULL)")
                db.execSQL("INSERT INTO repair_journal VALUES ('legacy-intent', 'REINDEX_INTENT'), ('legacy-returned', 'REINDEX_RETURNED'), ('legacy-terminal', 'VERIFIED')")
                db.version = 16
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object : SupportSQLiteOpenHelper.Callback(17) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Unexpected fresh DB")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        DatabaseMigrations.MIGRATION_16_17.migrate(db)
                    }
                }).build()
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            try {
                helper.writableDatabase.query("SELECT operationId, stage, reindexEvidenceFingerprint FROM repair_journal ORDER BY operationId").use {
                    for ((id, stage) in listOf("legacy-intent" to "REINDEX_INTENT",
                        "legacy-returned" to "REINDEX_RETURNED", "legacy-terminal" to "VERIFIED")) {
                        assertTrue(it.moveToNext())
                        assertEquals(id, it.getString(0))
                        assertEquals(stage, it.getString(1))
                        assertTrue(it.isNull(2))
                    }
                    assertFalse(it.moveToNext())
                }
            } finally { helper.close() }
        } finally { context.deleteDatabase(name) }
    }


    private fun verifyLegacyReturnedGenerationMigration(context: Context) {
        val name = "repair-returned-v17-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE repair_journal (operationId TEXT NOT NULL PRIMARY KEY, stage TEXT NOT NULL, reindexEvidenceFingerprint TEXT)")
                db.execSQL("INSERT INTO repair_journal VALUES ('legacy-returned', 'REINDEX_RETURNED', ?), ('legacy-terminal', 'VERIFIED', ?)",
                    arrayOf("v1:" + "a".repeat(64), "v1:" + "b".repeat(64)))
                db.version = 17
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object : SupportSQLiteOpenHelper.Callback(18) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Unexpected fresh DB")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        DatabaseMigrations.MIGRATION_17_18.migrate(db)
                    }
                }).build()
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            try {
                helper.writableDatabase.query("SELECT operationId, stage, reindexEvidenceFingerprint, reindexReturnedGeneration FROM repair_journal ORDER BY operationId").use {
                    for ((id, stage, hash) in listOf(Triple("legacy-returned", "REINDEX_RETURNED", "a"),
                        Triple("legacy-terminal", "VERIFIED", "b"))) {
                        assertTrue(it.moveToNext())
                        assertEquals(id, it.getString(0))
                        assertEquals(stage, it.getString(1))
                        assertEquals("v1:" + hash.repeat(64), it.getString(2))
                        assertTrue(it.isNull(3))
                    }
                    assertFalse(it.moveToNext())
                }
            } finally { helper.close() }
        } finally { context.deleteDatabase(name) }
    }

    private fun verifyLegacyRenameReceiptMigration(context: Context) {
        val name = "repair-rename-v18-test.db"
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE repair_journal (operationId TEXT NOT NULL PRIMARY KEY, stage TEXT NOT NULL, reindexReturnedGeneration INTEGER)")
                db.execSQL("INSERT INTO repair_journal VALUES ('legacy-rename', 'RENAME_INTENT', NULL), ('legacy-returned', 'REINDEX_RETURNED', 42), ('legacy-terminal', 'VERIFIED', NULL)")
                db.version = 18
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object : SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Unexpected fresh DB")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        DatabaseMigrations.MIGRATION_18_19.migrate(db)
                        DatabaseMigrations.MIGRATION_19_20.migrate(db)
                    }
                }).build()
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            try {
                helper.writableDatabase.query("SELECT COUNT(*) FROM repair_operation_history").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                helper.writableDatabase.query("PRAGMA index_list(repair_operation_history)").use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(it.getColumnIndexOrThrow("name")) == "index_repair_operation_history_batchId_position" ||
                        it.getString(it.getColumnIndexOrThrow("name")).startsWith("sqlite_autoindex_"))
                    val indexes = mutableSetOf<String>()
                    do { if (it.getInt(it.getColumnIndexOrThrow("unique")) == 1) indexes += it.getString(it.getColumnIndexOrThrow("name")) } while (it.moveToNext())
                    assertTrue("index_repair_operation_history_batchId_position" in indexes)
                }
                helper.writableDatabase.query("SELECT operationId, stage, reindexReturnedGeneration, renameReturnedEvidence FROM repair_journal ORDER BY operationId").use {
                    for ((id, stage) in listOf("legacy-rename" to "RENAME_INTENT",
                        "legacy-returned" to "REINDEX_RETURNED", "legacy-terminal" to "VERIFIED")) {
                        assertTrue(it.moveToNext())
                        assertEquals(id, it.getString(0))
                        assertEquals(stage, it.getString(1))
                        if (stage == "REINDEX_RETURNED") assertEquals(42L, it.getLong(2))
                        else assertTrue(it.isNull(2))
                        assertTrue(it.isNull(3))
                    }
                    assertFalse(it.moveToNext())
                }
            } finally { helper.close() }
        } finally { context.deleteDatabase(name) }
    }

}
