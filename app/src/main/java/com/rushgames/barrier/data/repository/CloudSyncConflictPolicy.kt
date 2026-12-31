package com.rushgames.barrier.data.repository

/** Deterministic timestamp policy for merging one local blocklist with its cloud copy. */
internal object CloudSyncConflictPolicy {
    enum class Winner { LOCAL, REMOTE, UNCHANGED }

    fun winner(localUpdatedAt: Long, remoteUpdatedAt: Long): Winner = when {
        localUpdatedAt > remoteUpdatedAt -> Winner.LOCAL
        remoteUpdatedAt > localUpdatedAt -> Winner.REMOTE
        else -> Winner.UNCHANGED
    }
}
