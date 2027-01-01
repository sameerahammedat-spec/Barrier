package com.rushgames.barrier.data.repository

/** Prevents a stale cloud payload from resurrecting an explicitly deleted blocklist. */
internal object CloudSyncTombstonePolicy {
    fun isTombstoned(syncId: String, tombstoneIds: Set<String>): Boolean =
        syncId.isNotBlank() && syncId in tombstoneIds
}
