package com.rushgames.barrier

import com.rushgames.barrier.worker.CloudBackupAccountPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBackupAccountPolicyTest {
    @Test
    fun scheduledWorkRunsForTheAccountThatEnabledIt() {
        assertTrue(CloudBackupAccountPolicy.mayRun("firebase-user-a", "firebase-user-a"))
    }

    @Test
    fun oldAccountWorkDoesNotRunForANewlySignedInAccount() {
        assertFalse(CloudBackupAccountPolicy.mayRun("firebase-user-a", "firebase-user-b"))
    }

    @Test
    fun queuedWorkDoesNotRunAfterSignOut() {
        assertFalse(CloudBackupAccountPolicy.mayRun("firebase-user-a", null))
    }

    @Test
    fun blankOrMissingScheduledAccountIsRejected() {
        assertFalse(CloudBackupAccountPolicy.mayRun("", "firebase-user-a"))
        assertFalse(CloudBackupAccountPolicy.mayRun(null, "firebase-user-a"))
    }
}
