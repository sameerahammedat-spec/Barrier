package com.rushgames.barrier.data.repository

import androidx.room.withTransaction
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.rushgames.barrier.data.dao.BlocklistDao
import com.rushgames.barrier.data.database.BarrierDatabase
import com.rushgames.barrier.data.model.Blocklist
import com.rushgames.barrier.data.model.BlocklistCategory
import com.rushgames.barrier.data.model.BlockedApp
import com.rushgames.barrier.data.model.BlockedWebsite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Account-scoped backup for user-created blocking configuration.
 *
 * Active sessions, permission state, device identifiers, subscription entitlements and
 * enforcement runtime state are deliberately device-local and are never uploaded here.
 */
@Singleton
class CloudSyncRepository @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val database: BarrierDatabase,
    private val blocklistDao: BlocklistDao
) {
    data class SyncResult(
        val isSuccess: Boolean,
        val syncedBlocklistsCount: Int,
        val syncedSessionsCount: Int,
        val message: String
    )

    suspend fun syncUserDataToCloud(userId: String): SyncResult {
        if (userId.isBlank() || auth.currentUser?.uid != userId) {
            return SyncResult(false, 0, 0, "Sign in to the matching Firebase account before syncing.")
        }

        return try {
            val collection = firestore.collection("users")
                .document(userId)
                .collection("backups")
                .document("blocklists")
                .collection("items")

            val remoteSnapshot = collection.get().awaitResult()
            requireCurrentAccount(userId)
            val remoteById = remoteSnapshot.documents.associateBy { it.id }
            val localLists = blocklistDao.getAllBlocklistsOnce()
            var syncedCount = 0

            // Local records win only when their explicit update timestamp is newer.
            for (local in localLists) {
                requireCurrentAccount(userId)
                val remote = remoteById[local.syncId]
                if (remote == null) {
                    collection.document(local.syncId).set(local.toCloudDocument()).awaitResult()
                    syncedCount++
                } else {
                    val remoteUpdatedAt = remote.getLong("updatedAt") ?: 0L
                    when (CloudSyncConflictPolicy.winner(local.updatedAt, remoteUpdatedAt)) {
                        CloudSyncConflictPolicy.Winner.LOCAL -> {
                            collection.document(local.syncId).set(local.toCloudDocument()).awaitResult()
                            syncedCount++
                        }
                        CloudSyncConflictPolicy.Winner.REMOTE -> {
                            restoreRemoteBlocklist(remote, userId)
                            syncedCount++
                        }
                        CloudSyncConflictPolicy.Winner.UNCHANGED -> Unit
                    }
                }
            }

            // Restore cloud-only lists. They remain local-first after this point.
            val localIds = localLists.mapTo(mutableSetOf()) { it.syncId }
            for (remote in remoteSnapshot.documents) {
                requireCurrentAccount(userId)
                if (remote.id !in localIds) {
                    restoreRemoteBlocklist(remote, userId)
                    syncedCount++
                }
            }

            SyncResult(
                isSuccess = true,
                syncedBlocklistsCount = syncedCount,
                syncedSessionsCount = 0,
                message = "Cloud backup complete. $syncedCount blocklist(s) updated. Active sessions and enforcement settings stay on this device. Local deletions are not propagated yet, so cloud copies are retained as a safety backup."
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SyncResult(
                isSuccess = false,
                syncedBlocklistsCount = 0,
                syncedSessionsCount = 0,
                message = "Cloud backup failed: ${error.message?.take(180) ?: "Please check your connection and try again."}"
            )
        }
    }

    private suspend fun restoreRemoteBlocklist(document: DocumentSnapshot, userId: String) {
        requireCurrentAccount(userId)
        val data = requireNotNull(document.data) { "Cloud blocklist data is empty." }
        val schemaVersion = (data["schemaVersion"] as? Number)?.toInt() ?: 1
        require(schemaVersion == 1) { "This backup uses an unsupported schema version." }
        val syncId = document.id
        val name = data["name"] as? String
            ?: throw IllegalStateException("Cloud blocklist is missing its name.")
        val category = (data["category"] as? String)
            ?.let { runCatching { BlocklistCategory.valueOf(it) }.getOrNull() }
            ?: BlocklistCategory.CUSTOM
        val createdAt = (data["createdAt"] as? Number)?.toLong() ?: System.currentTimeMillis()
        val updatedAt = (data["updatedAt"] as? Number)?.toLong() ?: createdAt
        val isEnabled = data["isEnabled"] as? Boolean ?: true
        val apps = (data["apps"] as? List<*>)?.mapNotNull { raw ->
            val item = raw as? Map<*, *> ?: return@mapNotNull null
            val packageName = item["packageName"] as? String ?: return@mapNotNull null
            val appName = item["appName"] as? String ?: packageName
            val addedAt = (item["addedAt"] as? Number)?.toLong() ?: createdAt
            Triple(packageName, appName, addedAt)
        }.orEmpty()
        val websites = (data["websites"] as? List<*>)?.mapNotNull { raw ->
            val item = raw as? Map<*, *> ?: return@mapNotNull null
            val domain = item["domain"] as? String ?: return@mapNotNull null
            val allowlisted = item["isAllowlisted"] as? Boolean ?: false
            val addedAt = (item["addedAt"] as? Number)?.toLong() ?: createdAt
            Triple(domain, allowlisted, addedAt)
        }.orEmpty()

        database.withTransaction {
            requireCurrentAccount(userId)
            val existing = blocklistDao.getBlocklistBySyncId(syncId)
            val restored = Blocklist(
                id = existing?.id ?: 0L,
                name = name,
                category = category,
                isEnabled = isEnabled,
                appCount = apps.size,
                websiteCount = websites.size,
                createdAt = createdAt,
                updatedAt = updatedAt,
                syncId = syncId
            )
            val localId = if (existing == null) {
                blocklistDao.insertBlocklist(restored)
            } else {
                blocklistDao.updateBlocklist(restored)
                existing.id
            }

            blocklistDao.deleteAppsForBlocklist(localId)
            blocklistDao.deleteWebsitesForBlocklist(localId)
            blocklistDao.insertBlockedApps(
                apps.map { (packageName, appName, addedAt) ->
                    BlockedApp(packageName = packageName, appName = appName, blocklistId = localId, addedAt = addedAt)
                }
            )
            blocklistDao.insertBlockedWebsites(
                websites.map { (domain, allowlisted, addedAt) ->
                    BlockedWebsite(domain = domain, blocklistId = localId, isAllowlisted = allowlisted, addedAt = addedAt)
                }
            )
        }
    }

    private fun requireCurrentAccount(userId: String) {
        check(auth.currentUser?.uid == userId) {
            "The signed-in account changed during cloud backup. Please retry."
        }
    }

    private suspend fun Blocklist.toCloudDocument(): Map<String, Any> {
        val apps = blocklistDao.getAppsForBlocklistOnce(id).map { app ->
            mapOf(
                "packageName" to app.packageName,
                "appName" to app.appName,
                "addedAt" to app.addedAt
            )
        }
        val websites = blocklistDao.getWebsitesForBlocklistOnce(id).map { website ->
            mapOf(
                "domain" to website.domain,
                "isAllowlisted" to website.isAllowlisted,
                "addedAt" to website.addedAt
            )
        }
        return mapOf(
            "schemaVersion" to 1,
            "name" to name,
            "category" to category.name,
            "isEnabled" to isEnabled,
            "createdAt" to createdAt,
            "updatedAt" to updatedAt,
            "apps" to apps,
            "websites" to websites
        )
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (!continuation.isActive) return@addOnCompleteListener
        if (task.isSuccessful) continuation.resume(task.result)
        else continuation.resumeWithException(
            task.exception ?: IllegalStateException("Firebase cloud backup request failed.")
        )
    }
}

