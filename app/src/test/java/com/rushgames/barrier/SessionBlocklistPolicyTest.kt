package com.rushgames.barrier

import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionBlocklistPolicy
import com.rushgames.barrier.data.model.SessionStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBlocklistPolicyTest {

    private fun session(
        status: SessionStatus = SessionStatus.ACTIVE,
        isLocked: Boolean = false,
        isStrictMode: Boolean = false,
        blocklistIds: List<String> = listOf("42")
    ) = Session(
        name = "Focus",
        durationMinutes = 60,
        status = status,
        isLocked = isLocked,
        isStrictMode = isStrictMode,
        blocklistIds = blocklistIds
    )

    @Test
    fun activeStrictSessionProtectsAttachedBlocklist() {
        assertTrue(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session(isStrictMode = true)
            )
        )
    }

    @Test
    fun activeStrictSessionDoesNotProtectUnattachedBlocklist() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                99L,
                session(isStrictMode = true)
            )
        )
    }

    @Test
    fun lockedModeAloneDoesNotFreezeBlocklist() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session(isLocked = true, isStrictMode = false)
            )
        )
    }

    @Test
    fun ordinarySessionDoesNotProtectBlocklist() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session()
            )
        )
    }

    @Test
    fun completedStrictSessionNoLongerProtectsBlocklist() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session(status = SessionStatus.COMPLETED, isStrictMode = true)
            )
        )
    }

    @Test
    fun cancelledStrictSessionDoesNotProtectBlocklist() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session(status = SessionStatus.CANCELLED, isStrictMode = true)
            )
        )
    }

    @Test
    fun invalidBlocklistIdIsNeverProtected() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                0L,
                session(isStrictMode = true)
            )
        )
    }

    @Test
    fun malformedSessionBlocklistIdsAreIgnored() {
        assertFalse(
            SessionBlocklistPolicy.isProtectedByActiveStrictSession(
                42L,
                session(isStrictMode = true, blocklistIds = listOf("not-a-number"))
            )
        )
    }
}
