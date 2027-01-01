package com.rushgames.barrier

import com.rushgames.barrier.data.repository.CloudSyncTombstonePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncTombstonePolicyTest {
    @Test
    fun explicitlyDeletedListIsMarkedAsTombstoned() {
        assertTrue(
            CloudSyncTombstonePolicy.isTombstoned(
                "blocklist-123",
                setOf("blocklist-123")
            )
        )
    }

    @Test
    fun unrelatedListIsNotTombstoned() {
        assertFalse(
            CloudSyncTombstonePolicy.isTombstoned(
                "blocklist-456",
                setOf("blocklist-123")
            )
        )
    }

    @Test
    fun blankIdentityIsNeverTreatedAsAValidTombstone() {
        assertFalse(CloudSyncTombstonePolicy.isTombstoned("", setOf("")))
    }
}
