package com.tftcoach.app.data.local

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.local.dao.AiLessonDao
import com.tftcoach.app.data.local.dao.ChampionDao
import com.tftcoach.app.data.local.dao.ItemDao
import com.tftcoach.app.data.local.dao.MatchHistoryDao
import com.tftcoach.app.data.local.dao.MetaCompDao
import com.tftcoach.app.data.local.dao.RoundSnapshotDao
import com.tftcoach.app.data.local.dao.TftMetaTransactionDao
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity

/**
 * Local SQLite database configured with Write-Ahead Logging (WAL) for concurrent background reads
 * (FastBrainEngine / DeepBrainEngine) and writes (ScreenCaptureService / DataSyncManager) without
 * blocking UI or causing frame drops while playing TFT Mobile.
 */
@Database(
    entities = [
        ChampionEntity::class,
        ItemEntity::class,
        MetaCompEntity::class,
        MatchHistoryEntity::class,
        RoundSnapshotEntity::class,
        AiLessonEntity::class
    ],
    version = 1,
    exportSchema = true
)
@TypeConverters(TftTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun championDao(): ChampionDao
    abstract fun itemDao(): ItemDao
    abstract fun metaCompDao(): MetaCompDao
    abstract fun tftMetaTransactionDao(): TftMetaTransactionDao
    abstract fun matchHistoryDao(): MatchHistoryDao
    abstract fun roundSnapshotDao(): RoundSnapshotDao
    abstract fun aiLessonDao(): AiLessonDao

    companion object {
        const val DATABASE_NAME: String = "tft_ai_voice_coach.db"
        private const val BUSY_TIMEOUT_MS: Int = 5_000

        @Volatile
        private var instance: AppDatabase? = null

        /**
         * Returns the process-wide singleton database bound strictly to applicationContext
         * to prevent Activity or Service memory leaks.
         */
        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { instance = it }
            }
        }

        private fun buildDatabase(appContext: Context): AppDatabase {
            return Room.databaseBuilder(
                appContext,
                AppDatabase::class.java,
                DATABASE_NAME
            )
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(sqliteIntegrityCallback())
                .build()
        }

        @VisibleForTesting
        fun createInMemoryForTesting(context: Context): AppDatabase {
            val directExecutor = java.util.concurrent.Executor { runnable -> runnable.run() }
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                AppDatabase::class.java
            )
                .allowMainThreadQueries()
                .setQueryExecutor(directExecutor)
                .setTransactionExecutor(directExecutor)
                .addCallback(sqliteIntegrityCallback())
                .build()
        }

        @VisibleForTesting
        fun createDiskBackedForTesting(context: Context, dbName: String): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                dbName
            )
                .allowMainThreadQueries()
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(sqliteIntegrityCallback())
                .build()
        }

        private fun sqliteIntegrityCallback(): Callback = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                // Always enforce SQLite foreign key constraints (ON DELETE CASCADE / SET NULL)
                db.setForeignKeyConstraintsEnabled(true)
                if (!db.isReadOnly) {
                    // Optimal durability/latency balance under WAL mode
                    db.execSQL("PRAGMA synchronous = NORMAL;")
                    // busy_timeout returns a row in SQLite; use query() rather than execSQL()
                    // to avoid Android API 30+ SQLiteException on result-bearing PRAGMAs
                    db.query("PRAGMA busy_timeout = $BUSY_TIMEOUT_MS;").use { cursor ->
                        cursor.moveToFirst()
                    }
                }
            }
        }
    }
}
