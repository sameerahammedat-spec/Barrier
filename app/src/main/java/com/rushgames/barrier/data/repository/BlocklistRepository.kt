package com.rushgames.barrier.data.repository

import androidx.room.withTransaction
import com.rushgames.barrier.data.database.BarrierDatabase
import com.rushgames.barrier.data.dao.BlocklistDao
import com.rushgames.barrier.data.model.*
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BlocklistRepository @Inject constructor(
    private val blocklistDao: BlocklistDao,
    private val sessionRepository: SessionRepository,
    private val database: BarrierDatabase
) {
    fun getAllBlocklists(): Flow<List<Blocklist>> = blocklistDao.getAllBlocklists()

    fun getAppsForBlocklist(blocklistId: Long): Flow<List<BlockedApp>> =
        blocklistDao.getAppsForBlocklist(blocklistId)

    fun getWebsitesForBlocklist(blocklistId: Long): Flow<List<BlockedWebsite>> =
        blocklistDao.getWebsitesForBlocklist(blocklistId)

    suspend fun isProtectedByActiveStrictSession(blocklistId: Long): Boolean =
        SessionBlocklistPolicy.isProtectedByActiveStrictSession(
            blocklistId,
            sessionRepository.getActiveSessionOnce()
        )

    suspend fun createBlocklist(name: String, category: BlocklistCategory = BlocklistCategory.CUSTOM): Long =
        blocklistDao.insertBlocklist(Blocklist(name = name, category = category))

    /** Returns false when Strict Mode protects this list from changes. */
    suspend fun deleteBlocklist(blocklist: Blocklist): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(blocklist.id)) return@withTransaction false
        blocklistDao.insertTombstone(BlocklistTombstone(syncId = blocklist.syncId))
        blocklistDao.deleteAppsForBlocklist(blocklist.id)
        blocklistDao.deleteWebsitesForBlocklist(blocklist.id)
        blocklistDao.deleteBlocklist(blocklist)
        true
    }

    /** User-facing enable/disable is frozen for lists attached to an active strict session. */
    suspend fun setBlocklistEnabled(blocklist: Blocklist, enabled: Boolean): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(blocklist.id)) return@withTransaction false
        blocklistDao.updateBlocklist(blocklist.copy(isEnabled = enabled, updatedAt = System.currentTimeMillis()))
        true
    }

    suspend fun addAppToBlocklist(packageName: String, appName: String, blocklistId: Long): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(blocklistId)) return@withTransaction false
        blocklistDao.insertBlockedApp(BlockedApp(packageName, appName, blocklistId))
        refreshCounts(blocklistId)
        true
    }

    suspend fun removeAppFromBlocklist(app: BlockedApp): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(app.blocklistId)) return@withTransaction false
        blocklistDao.deleteBlockedApp(app)
        refreshCounts(app.blocklistId)
        true
    }

    suspend fun addWebsiteToBlocklist(domain: String, blocklistId: Long, isAllowlisted: Boolean = false): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(blocklistId)) return@withTransaction false
        blocklistDao.insertBlockedWebsite(BlockedWebsite(domain = domain, blocklistId = blocklistId, isAllowlisted = isAllowlisted))
        refreshCounts(blocklistId)
        true
    }

    suspend fun removeWebsiteFromBlocklist(website: BlockedWebsite): Boolean = database.withTransaction {
        if (isProtectedByActiveStrictSession(website.blocklistId)) return@withTransaction false
        blocklistDao.deleteBlockedWebsite(website)
        refreshCounts(website.blocklistId)
        true
    }

    suspend fun getBlockedPackageNamesForBlocklists(blocklistIds: List<Long>): List<String> =
        if (blocklistIds.isEmpty()) emptyList()
        else blocklistDao.getBlockedPackageNamesForBlocklists(blocklistIds).distinct()

    suspend fun getBlockedWebsiteDomainsForBlocklists(blocklistIds: List<Long>): List<String> =
        if (blocklistIds.isEmpty()) emptyList()
        else blocklistDao.getBlockedWebsiteDomainsForBlocklists(blocklistIds).distinct()

    suspend fun getAllBlockedPackageNames(): List<String> =
        blocklistDao.getAllBlockedPackageNames()

    /** Internal count refresh bypasses user-edit guards and changes metadata only. */
    private suspend fun refreshCounts(blocklistId: Long) {
        val bl = blocklistDao.getBlocklistById(blocklistId) ?: return
        val appCount = blocklistDao.getAppCount(blocklistId)
        val websiteCount = blocklistDao.getWebsiteCount(blocklistId)
        blocklistDao.updateBlocklist(
            bl.copy(
                appCount = appCount,
                websiteCount = websiteCount,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** Seed default blocklists on first launch */
    suspend fun seedDefaultBlocklists() {
        val id1 = blocklistDao.insertBlocklist(
            Blocklist(name = "Social Media", category = BlocklistCategory.SOCIAL_MEDIA, syncId = "default-social-media-v1")
        )
        blocklistDao.insertBlockedApp(BlockedApp("com.instagram.android", "Instagram", id1))
        blocklistDao.insertBlockedApp(BlockedApp("com.facebook.katana", "Facebook", id1))
        blocklistDao.insertBlockedApp(BlockedApp("com.twitter.android", "X (Twitter)", id1))
        blocklistDao.insertBlockedApp(BlockedApp("com.snapchat.android", "Snapchat", id1))
        blocklistDao.insertBlockedApp(BlockedApp("com.zhiliaoapp.musically", "TikTok", id1))

        val id2 = blocklistDao.insertBlocklist(
            Blocklist(name = "Entertainment", category = BlocklistCategory.ENTERTAINMENT, syncId = "default-entertainment-v1")
        )
        blocklistDao.insertBlockedApp(BlockedApp("com.netflix.mediaclient", "Netflix", id2))
        blocklistDao.insertBlockedApp(BlockedApp("com.google.android.youtube", "YouTube", id2))
        blocklistDao.insertBlockedApp(BlockedApp("com.amazon.avod.thirdpartyclient", "Prime Video", id2))

        val id3 = blocklistDao.insertBlocklist(
            Blocklist(name = "Gaming", category = BlocklistCategory.GAMING, syncId = "default-gaming-v1")
        )

        for (id in listOf(id1, id2, id3)) refreshCounts(id)
    }
}
