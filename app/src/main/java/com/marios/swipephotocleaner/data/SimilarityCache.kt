package com.marios.swipephotocleaner.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Disposable independent cache: changing algorithms never migrates or touches
 * the authoritative organizer database. Key is hashed version/generation/URI. */
@Entity(tableName = "fingerprints")
data class CachedFingerprint(
    @PrimaryKey val key: String,
    val sha256: String? = null,
    val hash: Long? = null,
    val red: Int = 0,
    val green: Int = 0,
    val blue: Int = 0,
    val aspect: Double = 0.0,
    val textured: Boolean = false,
    val vector: ByteArray? = null,
    val touched: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val sourcePixels: Long = 0,
    @ColumnInfo(defaultValue = "0") val sharpness: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val exposure: Double = 0.0,
    val centerHash: Long? = null,
    @ColumnInfo(defaultValue = "0") val centerChecked: Boolean = false
)

@Dao
interface FingerprintDao {
    @Query("SELECT * FROM fingerprints WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): CachedFingerprint?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(value: CachedFingerprint)
    @Query("DELETE FROM fingerprints WHERE `key` NOT IN (SELECT `key` FROM fingerprints ORDER BY touched DESC LIMIT 60000)")
    suspend fun trim()
}

@Database(entities = [CachedFingerprint::class], version = 3, exportSchema = false)
abstract class SimilarityCache : RoomDatabase() {
    abstract fun fingerprints(): FingerprintDao
    companion object {
        private val qualityMigration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fingerprints ADD COLUMN sourcePixels INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE fingerprints ADD COLUMN sharpness REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE fingerprints ADD COLUMN exposure REAL NOT NULL DEFAULT 0")
            }
        }
        private val centerMigration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fingerprints ADD COLUMN centerHash INTEGER")
                db.execSQL("ALTER TABLE fingerprints ADD COLUMN centerChecked INTEGER NOT NULL DEFAULT 0")
            }
        }
        @Volatile private var instance: SimilarityCache? = null
        fun get(context: Context): SimilarityCache = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, SimilarityCache::class.java,
                "similarity-cache.db").addMigrations(qualityMigration, centerMigration).build().also { instance = it }
        }
    }
}
