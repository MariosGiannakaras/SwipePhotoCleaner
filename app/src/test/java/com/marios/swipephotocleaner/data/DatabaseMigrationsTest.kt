package com.marios.swipephotocleaner.data

import android.content.Context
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
}
