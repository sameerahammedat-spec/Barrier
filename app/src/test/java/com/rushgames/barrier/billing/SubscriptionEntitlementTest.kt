package com.rushgames.barrier.billing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionEntitlementTest {
    private val now = 1_800_000_000_000L
    private val future = now + 60_000L
    private val verifiedAt = now - 1_000L

    private fun entitlement(
        status: SubscriptionAccessStatus,
        expiry: Long? = future,
        verified: Long? = verifiedAt,
        productId: String? = PlayBillingManager.PRODUCT_ID
    ) = SubscriptionEntitlement(
        status = status,
        productId = productId,
        expiresAtEpochMillis = expiry,
        verifiedAtEpochMillis = verified
    )

    @Test
    fun everyCurrentlyEntitledStatusGrantsAccessWithFutureExpiry() {
        listOf(
            SubscriptionAccessStatus.TRIAL,
            SubscriptionAccessStatus.ACTIVE,
            SubscriptionAccessStatus.CANCELED_BUT_VALID,
            SubscriptionAccessStatus.GRACE_PERIOD
        ).forEach { status ->
            assertTrue("$status should grant access", entitlement(status).grantsFullAccess(now))
        }
    }

    @Test
    fun missingOrUnexpectedProductIdNeverGrantsAccess() {
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, productId = null).grantsFullAccess(now))
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, productId = "another_product").grantsFullAccess(now))
    }

    @Test
    fun pendingAndNonEntitledStatusesDoNotGrantAccess() {
        listOf(
            SubscriptionAccessStatus.UNKNOWN,
            SubscriptionAccessStatus.PENDING,
            SubscriptionAccessStatus.ON_HOLD,
            SubscriptionAccessStatus.PAUSED,
            SubscriptionAccessStatus.EXPIRED,
            SubscriptionAccessStatus.REVOKED
        ).forEach { status ->
            assertFalse("$status must not grant access", entitlement(status).grantsFullAccess(now))
        }
    }

    @Test
    fun expiryAtOrBeforeCurrentTimeDoesNotGrantAccess() {
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, expiry = now).grantsFullAccess(now))
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, expiry = now - 1L).grantsFullAccess(now))
    }

    @Test
    fun missingExpiryOrVerificationTimestampFailsClosed() {
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, expiry = null).grantsFullAccess(now))
        assertFalse(entitlement(SubscriptionAccessStatus.ACTIVE, verified = null).grantsFullAccess(now))
    }

    @Test
    fun futureVerificationTimestampFailsClosed() {
        assertFalse(
            entitlement(
                SubscriptionAccessStatus.ACTIVE,
                verified = now + 1L
            ).grantsFullAccess(now)
        )
    }

    @Test
    fun accessIsGrantedImmediatelyBeforeExpiry() {
        val expiry = now + 1L
        assertTrue(
            entitlement(SubscriptionAccessStatus.ACTIVE, expiry = expiry)
                .grantsFullAccess(now)
        )
        assertFalse(
            entitlement(SubscriptionAccessStatus.ACTIVE, expiry = expiry)
                .grantsFullAccess(expiry)
        )
    }
}
