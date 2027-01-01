package com.rushgames.barrier.data.dao

import androidx.room.*
import com.rushgames.barrier.data.model.Blocklist
import com.rushgames.barrier.data.model.BlockedApp
import com.rushgames.barrier.data.model.BlockedWebsite
import com.rushgames.barrier.data.model.BlocklistTombstone
import kotlinx.coroutines.flow.Flow

@Dao
interface BlocklistDao {
    @Query("SELECT * FROM blocklists ORDER BY createdAt DESC")
    fun getAllBlocklists(): Flow<List<Blocklist>>

    @Query("SELECT * FROM blocklists ORDER BY createdAt DESC")
    suspend fun getAllBlocklistsOnce(): List<Blocklist>

    @Query("SELECT * FROM blocklists WHERE id = :id")
    suspend fun getBlocklistById(id: Long): Blocklist?

    @Query("SELECT * FROM blocklists WHERE syncId = :syncId LIMIT 1")
    suspend fun getBlocklistBySyncId(syncId: String): Blocklist?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlocklist(blocklist: Blocklist): Long

    @Update
    suspend fun updateBlocklist(blocklist: Blocklist)

    @Delete
    suspend fun deleteBlocklist(blocklist: Blocklist)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: BlocklistTombstone)

    @Query("SELECT * FROM blocklist_tombstones ORDER BY deletedAt ASC")
    suspend fun getAllTombstones(): List<BlocklistTombstone>

    @Query("SELECT * FROM blocklist_tombstones WHERE syncId = :syncId LIMIT 1")
    suspend fun getTombstone(syncId: String): BlocklistTombstone?

    @Query("SELECT * FROM blocked_apps WHERE blocklistId = :blocklistId")
    fun getAppsForBlocklist(blocklistId: Long): Flow<List<BlockedApp>>

    @Query("SELECT * FROM blocked_apps WHERE blocklistId = :blocklistId")
    suspend fun getAppsForBlocklistOnce(blocklistId: Long): List<BlockedApp>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockedApp(app: BlockedApp)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockedApps(apps: List<BlockedApp>)

    @Query("DELETE FROM blocked_apps WHERE blocklistId = :blocklistId")
    suspend fun deleteAppsForBlocklist(blocklistId: Long)

    @Delete
    suspend fun deleteBlockedApp(app: BlockedApp)

    @Query("SELECT * FROM blocked_websites WHERE blocklistId = :blocklistId")
    fun getWebsitesForBlocklist(blocklistId: Long): Flow<List<BlockedWebsite>>

    @Query("SELECT * FROM blocked_websites WHERE blocklistId = :blocklistId")
    suspend fun getWebsitesForBlocklistOnce(blocklistId: Long): List<BlockedWebsite>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockedWebsite(website: BlockedWebsite)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockedWebsites(websites: List<BlockedWebsite>)

    @Query("DELETE FROM blocked_websites WHERE blocklistId = :blocklistId")
    suspend fun deleteWebsitesForBlocklist(blocklistId: Long)

    @Delete
    suspend fun deleteBlockedWebsite(website: BlockedWebsite)

    @Query("SELECT COUNT(*) FROM blocked_apps WHERE blocklistId = :blocklistId")
    suspend fun getAppCount(blocklistId: Long): Int

    @Query("SELECT COUNT(*) FROM blocked_websites WHERE blocklistId = :blocklistId")
    suspend fun getWebsiteCount(blocklistId: Long): Int

    @Query("""
        SELECT blocked_apps.packageName
        FROM blocked_apps
        INNER JOIN blocklists ON blocklists.id = blocked_apps.blocklistId
        WHERE blocked_apps.blocklistId IN (:blocklistIds)
          AND blocklists.isEnabled = 1
    """)
    suspend fun getBlockedPackageNamesForBlocklists(blocklistIds: List<Long>): List<String>

    @Query("""
        SELECT blocked_websites.domain
        FROM blocked_websites
        INNER JOIN blocklists ON blocklists.id = blocked_websites.blocklistId
        WHERE blocked_websites.blocklistId IN (:blocklistIds)
          AND blocklists.isEnabled = 1
          AND blocked_websites.isAllowlisted = 0
    """)
    suspend fun getBlockedWebsiteDomainsForBlocklists(blocklistIds: List<Long>): List<String>

    @Query("SELECT DISTINCT packageName FROM blocked_apps")
    suspend fun getAllBlockedPackageNames(): List<String>
}
