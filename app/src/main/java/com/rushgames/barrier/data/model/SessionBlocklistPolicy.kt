package com.rushgames.barrier.data.model

/**
 * Strict Mode protects only reusable blocklists attached to the currently active
 * strict session. Locked Mode intentionally does not freeze blocklist contents.
 */
object SessionBlocklistPolicy {
    fun isProtectedByActiveStrictSession(blocklistId: Long, activeSession: Session?): Boolean {
        if (blocklistId <= 0L || activeSession == null) return false
        if (activeSession.status != SessionStatus.ACTIVE || !activeSession.isStrictMode) return false
        return activeSession.blocklistIds.any { it.toLongOrNull() == blocklistId }
    }
}
