package com.rushgames.barrier.data.repository

import androidx.room.withTransaction
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.CollectionReference
import com.rushgames.barrier.data.dao.BlocklistDao
import com.rushgames.barrier.data.database.BarrierDatabase
import com.rushgames.barrier.data.model.Blocklist
import com.rushgames.barrier.data.model.BlocklistCategory
import com.rushgames.barrier.data.model.SessionBlocklistPolicy
import com.rushgames.barrier.data.model.BlockedApp
import com.rushgames.barrier.data.model.BlockedWebsite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val blocklistDao: BlocklistDao,
    private val sessionRepository: SessionRepository
 ) {
    private val syncMutex = Mutex()

    private data class LocalBlocklistSnapshot(
        val blocklist: Blocklist,
        val apps: List<BlockedApp>,
        val websites: List<BlockedWebsite>
    )

    data class SyncResult(
        val isSuccess: Boolean,
        val syncedBlocklistsCount: Int,
        val syncedSessionsCount: Int,
        val message: String
    )

    /** Serialize manual and WorkManager syncs inside this app process. */
    suspend fun syncUserDataToCloud(userId: String): SyncResult = syncMutex.withLock {
        performSyncUserDataToCloud(userId)
    }

    private suspend fun performSyncUserDataToCloud(userId: String): SyncResult {
        if (userId.isBlank() || auth.currentUser?.uid != userId) {
            return SyncResult(false, 0, 0, "Sign in to the matching Firebase account before syncing.")
        }

        return try {
            val collection = firestore.collection("users")
                .document(userId)
                .collection("backups")
                .document("blocklists")
                .collection("items")

            val tombstoneCollection = firestore.collection("users")
                .document(userId)
                .collection("backups")
                .document("blocklists")
                .collection("tombstones")
            val remoteSnapshot = collection.get().awaitResult()
            requireCurrentAccount(userId)
            val remoteTombstoneSnapshot = tombstoneCollection.get().awaitResult()
            requireCurrentAccount(userId)
            val remoteById = remoteSnapshot.documents.associateBy { it.id }
            val localTombstones = blocklistDao.getAllTombstones()
            var syncedCount = 0

            // Upload durable local deletions first, then remove their cloud payloads.
            for (tombstone in localTombstones) {
                requireCurrentAccount(userId)
                tombstoneCollection.document(tombstone.syncId).set(
                    mapOf("schemaVersion" to 1, "deletedAt" to tombstone.deletedAt)
                ).awaitResult()
                collection.document(tombstone.syncId).delete().awaitResult()
                syncedCount++
            }

            // Apply remote deletions locally, except while a strict session protects that list.
            for (remoteTombstone in remoteTombstoneSnapshot.documents) {
                requireCurrentAccount(userId)
                if (remoteTombstone.getLong("deletedAt") == null) continue
                val tombstoneSchema = remoteTombstone.getLong("schemaVersion")?.toInt() ?: 1
                if (tombstoneSchema != 1) continue
                val local = blocklistDao.getBlocklistBySyncId(remoteTombstone.id) ?: continue
                database.withTransaction {
                    requireCurrentAccount(userId)
                    val activeSession = sessionRepository.getActiveSessionOnce()
                    if (!SessionBlocklistPolicy.isProtectedByActiveStrictSession(local.id, activeSession)) {
                        blocklistDao.deleteAppsForBlocklist(local.id)
                        blocklistDao.deleteWebsitesForBlocklist(local.id)
                        blocklistDao.deleteBlocklist(local)
                    }
                }
                syncedCount++
            }

            val tombstoneIds = buildSet {
                addAll(localTombstones.map { it.syncId })
                addAll(remoteTombstoneSnapshot.documents.map { it.id })
            }
            // Capture blocklists and child rows in one Room transaction so an edit cannot
            // produce a cloud document with mismatched blocklist and child-row snapshots.
            val localSnapshots = database.withTransaction {
                blocklistDao.getAllBlocklistsOnce().map { blocklist ->
                    LocalBlocklistSnapshot(
                        blocklist = blocklist,
                        apps = blocklistDao.getAppsForBlocklistOnce(blocklist.id),
                        websites = blocklistDao.getWebsitesForBlocklistOnce(blocklist.id)
                    )
                }
            }
            val localLists = localSnapshots.map { it.blocklist }

            // Local records win only when their explicit update timestamp is newer.
            for (snapshot in localSnapshots) {
                val local = snapshot.blocklist
                requireCurrentAccount(userId)
                if (CloudSyncTombstonePolicy.isTombstoned(local.syncId, tombstoneIds)) continue
                val remote = remoteById[local.syncId]
                if (remote == null) {
                    uploadBlocklist(userId, collection, snapshot)
                    syncedCount++
                } else {
                    val remoteUpdatedAt = remote.getLong("updatedAt") ?: 0L
                    when (CloudSyncConflictPolicy.winner(local.updatedAt, remoteUpdatedAt)) {
                        CloudSyncConflictPolicy.Winner.LOCAL -> {
                            collection.document(local.syncId).set(snapshot.toCloudDocument()).awaitResult()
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
                if (remote.id !in localIds && !CloudSyncTombstonePolicy.isTombstoned(remote.id, tombstoneIds)) {
                    restoreRemoteBlocklist(remote, userId)
                    syncedCount++
                }
            }

            SyncResult(
                isSuccess = true,
                syncedBlocklistsCount = syncedCount,
                syncedSessionsCount = 0,
                message = "Cloud backup complete. $syncedCount blocklist(s) updated. Active sessions and enforcement settings stay on this device. Deletion tombstones are retained in the cloud so older devices cannot resurrect removed lists."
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
            val activeSession = sessionRepository.getActiveSessionOnce()
            if (existing != null &&
                SessionBlocklistPolicy.isProtectedByActiveStrictSession(existing.id, activeSession)
            ) {
                return@withTransaction
            }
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

    private suspend fun uploadBlocklist(
        userId: String,
        collection: CollectionReference,
        snapshot: LocalBlocklistSnapshot
    ) {
        val payload = snapshot.toCloudDocument()
        requireCurrentAccount(userId)
        collection.document(snapshot.blocklist.syncId).set(payload).awaitResult()
    }

    private fun requireCurrentAccount(userId: String) {
        check(auth.currentUser?.uid == userId) {
            "The signed-in account changed during cloud backup. Please retry."
        }
    }

    private fun LocalBlocklistSnapshot.toCloudDocument(): Map<String, Any> {
        val blocklist = blocklist
        val appPayload = apps.map { app ->
            mapOf(
                "packageName" to app.packageName,
                "appName" to app.appName,
                "addedAt" to app.addedAt
            )
        }
        val websitePayload = websites.map { website ->
            mapOf(
                "domain" to website.domain,
                "isAllowlisted" to website.isAllowlisted,
                "addedAt" to website.addedAt
            )
        }
        return mapOf(
            "schemaVersion" to 1,
            "name" to blocklist.name,
            "category" to blocklist.category.name,
            "isEnabled" to blocklist.isEnabled,
            "createdAt" to blocklist.createdAt,
            "updatedAt" to blocklist.updatedAt,
            "apps" to appPayload,
            "websites" to websitePayload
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

