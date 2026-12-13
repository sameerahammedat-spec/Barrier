package com.rushgames.barrier.billing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionEntitlementTest {
    private val now = 1_800_000_000_000L
    private val future = now + 60_000L

    @Test
    fun activeTrialWithFutureExpiryGrantsFullAccess() {
        val entitlement = SubscriptionEntitlement(
            status = SubscriptionAccessStatus.TRIAL,
            productId = "barrier_premium_yearly",
            expiresAtEpochMillis = future,
            verifiedAtEpochMillis = now - 1_000L
        )
        assertTrue(entitlement.grantsFullAccess(now))
    }

    @Test
    fun canceledSubscriptionRemainsEntitledUntilExpiry() {
        val entitlement = SubscriptionEntitlement(
            status = SubscriptionAccessStatus.CANCELED_BUT_VALID,
            expiresAtEpochMillis = future,
            verifiedAtEpochMillis = now - 1_000L
        )
        assertTrue(entitlement.grantsFullAccess(now))
    }

    @Test
    fun expiredSubscriptionDoesNotGrantAccess() {
        val entitlement = SubscriptionEntitlement(
            status = SubscriptionAccessStatus.ACTIVE,
            expiresAtEpochMillis = now - 1L,
            verifiedAtEpochMillis = now - 1_000L
        )
        assertFalse(entitlement.grantsFullAccess(now))
    }

    @Test
    fun pendingPurchaseDoesNotGrantAccess() {
        val entitlement = SubscriptionEntitlement(
            status = SubscriptionAccessStatus.PENDING,
            expiresAtEpochMillis = future,
            verifiedAtEpochMillis = now - 1_000L
        )
        assertFalse(entitlement.grantsFullAccess(now))
    }

    @Test
    fun unverifiedOrMissingExpiryDoesNotGrantAccess() {
        assertFalse(
            SubscriptionEntitlement(
                status = SubscriptionAccessStatus.ACTIVE,
                expiresAtEpochMillis = future,
                verifiedAtEpochMillis = null
            ).grantsFullAccess(now)
        )
        assertFalse(
            SubscriptionEntitlement(
                status = SubscriptionAccessStatus.ACTIVE,
                expiresAtEpochMillis = null,
                verifiedAtEpochMillis = now - 1_000L
            ).grantsFullAccess(now)
        )
    }
}
