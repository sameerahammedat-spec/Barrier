package com.rushgames.barrier.billing

/**
 * Server-verified subscription entitlement. This is not derived from a local
 * countdown or a user-editable preference.
 */
enum class SubscriptionAccessStatus {
    UNKNOWN,
    TRIAL,
    ACTIVE,
    CANCELED_BUT_VALID,
    GRACE_PERIOD,
    PENDING,
    ON_HOLD,
    PAUSED,
    EXPIRED,
    REVOKED
}

data class SubscriptionEntitlement(
    val status: SubscriptionAccessStatus = SubscriptionAccessStatus.UNKNOWN,
    val productId: String? = null,
    val expiresAtEpochMillis: Long? = null,
    val verifiedAtEpochMillis: Long? = null
) {
    fun grantsFullAccess(nowEpochMillis: Long = System.currentTimeMillis()): Boolean {
        val expiry = expiresAtEpochMillis ?: return false
        val verifiedAt = verifiedAtEpochMillis ?: return false
        if (expiry <= nowEpochMillis || verifiedAt > nowEpochMillis) return false
        return status in setOf(
            SubscriptionAccessStatus.TRIAL,
            SubscriptionAccessStatus.ACTIVE,
            SubscriptionAccessStatus.CANCELED_BUT_VALID,
            SubscriptionAccessStatus.GRACE_PERIOD
        )
    }
}
