package com.rushgames.barrier.billing

/**
 * Server-verified subscription entitlement. This is not derived from a local
 * countdown or a user-editable preference.
 */
enum class SubscriptionAccessStatus {
    UNKNOWN, TRIAL, ACTIVE, CANCELED_BUT_VALID, GRACE_PERIOD,
    PENDING, ON_HOLD, PAUSED, EXPIRED, REVOKED
}

data class SubscriptionEntitlement(
    val status: SubscriptionAccessStatus = SubscriptionAccessStatus.UNKNOWN,
    val productId: String? = null,
    val expiresAtEpochMillis: Long? = null,
    val verifiedAtEpochMillis: Long? = null
) {
    /**
     * Access requires Barrier's exact yearly product, a server-verified
     * access-granting state, and a strictly future expiry. Missing or
     * unexpected server fields fail closed.
     */
    fun grantsFullAccess(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        if (productId != PlayBillingManager.PRODUCT_ID) return false
        val expiry = expiresAtEpochMillis ?: return false
        val verifiedAt = verifiedAtEpochMillis ?: return false
        if (expiry <= nowEpochMillis || verifiedAt > nowEpochMillis) return false
        return status in ACCESS_GRANTING_STATUSES
    }

    private companion object {
        val ACCESS_GRANTING_STATUSES = setOf(
            SubscriptionAccessStatus.TRIAL,
            SubscriptionAccessStatus.ACTIVE,
            SubscriptionAccessStatus.CANCELED_BUT_VALID,
            SubscriptionAccessStatus.GRACE_PERIOD
        )
    }
}
