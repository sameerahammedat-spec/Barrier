package com.rushgames.barrier.data.database

import androidx.room.Database
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.rushgames.barrier.data.dao.BlocklistDao
import com.rushgames.barrier.data.dao.SessionDao
import com.rushgames.barrier.data.dao.StatsDao
import com.rushgames.barrier.data.dao.UsageLimitDao
import com.rushgames.barrier.data.model.*

@Database(
    entities = [
        Blocklist::class,
        BlocklistTombstone::class,
        BlockedApp::class,
        BlockedWebsite::class,
        Session::class,
        BlockedAttempt::class,
        FocusStats::class,
        AppUsageLimit::class
    ],
    version = 6,
    exportSchema = true
)
@TypeConverters(StringListConverter::class, BreakSettingsConverter::class)
abstract class BarrierDatabase : RoomDatabase() {
    abstract fun blocklistDao(): BlocklistDao
    abstract fun sessionDao(): SessionDao
    abstract fun statsDao(): StatsDao
    abstract fun usageLimitDao(): UsageLimitDao

    companion object {
        const val DATABASE_NAME = "barrier.db"

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE sessions ADD COLUMN appFilterMode TEXT NOT NULL DEFAULT 'NONE'"
                )
                database.execSQL(
                    "ALTER TABLE sessions ADD COLUMN blockedAppPackages TEXT NOT NULL DEFAULT 'json:[]'"
                )
                // Preserve the old implicit allowlist behaviour for existing sessions.
                database.execSQL(
                    "UPDATE sessions SET appFilterMode = 'ALLOWLIST_ONLY' " +
                        "WHERE allowedAppPackages != 'json:[]' AND allowedAppPackages != ''"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS blocked_apps_new (
                        packageName TEXT NOT NULL,
                        appName TEXT NOT NULL,
                        blocklistId INTEGER NOT NULL,
                        addedAt INTEGER NOT NULL,
                        PRIMARY KEY(packageName, blocklistId)
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    """
                    INSERT OR IGNORE INTO blocked_apps_new (packageName, appName, blocklistId, addedAt)
                    SELECT packageName, appName, blocklistId, addedAt FROM blocked_apps
                    """.trimIndent()
                )
                database.execSQL("DROP TABLE blocked_apps")
                database.execSQL("ALTER TABLE blocked_apps_new RENAME TO blocked_apps")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS blocklist_tombstones (syncId TEXT NOT NULL, deletedAt INTEGER NOT NULL, PRIMARY KEY(syncId))"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE blocklists ADD COLUMN syncId TEXT NOT NULL DEFAULT ''"
                )
                // Give every existing local list a stable cloud identity without changing its local primary key.
                database.execSQL(
                    """
                    UPDATE blocklists
                    SET syncId = CASE
                        WHEN id = (SELECT MIN(id) FROM blocklists WHERE name = 'Social Media' AND category = 'SOCIAL_MEDIA') THEN 'default-social-media-v1'
                        WHEN id = (SELECT MIN(id) FROM blocklists WHERE name = 'Entertainment' AND category = 'ENTERTAINMENT') THEN 'default-entertainment-v1'
                        WHEN id = (SELECT MIN(id) FROM blocklists WHERE name = 'Gaming' AND category = 'GAMING') THEN 'default-gaming-v1'
                        ELSE lower(hex(randomblob(16)))
                    END
                    WHERE syncId = ''
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_blocklists_syncId ON blocklists(syncId)"
                )
            }
        }
    }
}
