package com.rushgames.barrier

import com.rushgames.barrier.data.repository.CloudSyncConflictPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudSyncConflictPolicyTest {
    @Test
    fun newerLocalCopyWins() {
        assertEquals(
            CloudSyncConflictPolicy.Winner.LOCAL,
            CloudSyncConflictPolicy.winner(localUpdatedAt = 200L, remoteUpdatedAt = 100L)
        )
    }

    @Test
    fun newerCloudCopyWins() {
        assertEquals(
            CloudSyncConflictPolicy.Winner.REMOTE,
            CloudSyncConflictPolicy.winner(localUpdatedAt = 100L, remoteUpdatedAt = 200L)
        )
    }

    @Test
    fun equalTimestampsDoNotOverwriteEitherCopy() {
        assertEquals(
            CloudSyncConflictPolicy.Winner.UNCHANGED,
            CloudSyncConflictPolicy.winner(localUpdatedAt = 200L, remoteUpdatedAt = 200L)
        )
    }
}
