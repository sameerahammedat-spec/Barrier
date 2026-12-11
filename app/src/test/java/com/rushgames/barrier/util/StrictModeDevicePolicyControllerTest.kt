package com.rushgames.barrier.util

import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrictModeDevicePolicyControllerTest {

    @Test
    fun appliesPoliciesOnlyForActiveStrictSessionBeforeExpiry() {
        val now = 1_800_000_000_000L
        val session = Session(
            name = "Strict focus",
            durationMinutes = 60,
            startTime = now - 1_000L,
            endTime = now + 60_000L,
            status = SessionStatus.ACTIVE,
            isStrictMode = true
        )

        assertTrue(StrictModeDevicePolicyController.shouldEnforce(session, now))
    }

    @Test
    fun doesNotApplyPoliciesForNonStrictSession() {
        val now = 1_800_000_000_000L
        val session = Session(
            name = "Normal focus",
            durationMinutes = 60,
            startTime = now - 1_000L,
            endTime = now + 60_000L,
            status = SessionStatus.ACTIVE,
            isStrictMode = false
        )

        assertFalse(StrictModeDevicePolicyController.shouldEnforce(session, now))
    }


    @Test
    fun doesNotApplyPoliciesForPausedSession() {
        val now = 1_800_000_000_000L
        val session = Session(
            name = "Paused strict focus",
            durationMinutes = 60,
            startTime = now - 1_000L,
            endTime = now + 60_000L,
            status = SessionStatus.PAUSED,
            isStrictMode = true
        )

        assertFalse(StrictModeDevicePolicyController.shouldEnforce(session, now))
    }

    @Test
    fun doesNotApplyPoliciesForCompletedSession() {
        val now = 1_800_000_000_000L
        val session = Session(
            name = "Completed strict focus",
            durationMinutes = 60,
            startTime = now - 120_000L,
            endTime = now + 60_000L,
            status = SessionStatus.COMPLETED,
            isStrictMode = true
        )

        assertFalse(StrictModeDevicePolicyController.shouldEnforce(session, now))
    }

    @Test
    fun doesNotApplyPoliciesWhenThereIsNoSession() {
        assertFalse(StrictModeDevicePolicyController.shouldEnforce(null, 1_800_000_000_000L))
    }

    @Test
    fun doesNotApplyPoliciesAfterSessionExpiry() {
        val now = 1_800_000_000_000L
        val session = Session(
            name = "Expired strict focus",
            durationMinutes = 60,
            startTime = now - 120_000L,
            endTime = now - 1_000L,
            status = SessionStatus.ACTIVE,
            isStrictMode = true
        )

        assertFalse(StrictModeDevicePolicyController.shouldEnforce(session, now))
    }
}
