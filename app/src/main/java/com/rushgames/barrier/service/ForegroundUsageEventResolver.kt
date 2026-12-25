package com.rushgames.barrier.service

import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.os.Build

/**
 * Resolves activity-level foreground/background transitions across Android versions.
 *
 * Android 10+ reports ACTIVITY_RESUMED / ACTIVITY_PAUSED. Older supported
 * versions report MOVE_TO_FOREGROUND / MOVE_TO_BACKGROUND.
 */
object ForegroundUsageEventResolver {
    @SuppressLint("InlinedApi")
    fun isForegroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
        }

    @SuppressLint("InlinedApi")
    fun isBackgroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_PAUSED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_BACKGROUND
        }

    /**
     * A delayed PAUSED event from an older Activity must not clear a newer
     * Activity in the same package. If the platform omits either class name,
     * fall back to package-level matching.
     */
    fun shouldClearForeground(
        currentPackage: String?,
        currentClassName: String?,
        eventPackage: String?,
        eventClassName: String?
    ): Boolean {
        if (currentPackage.isNullOrBlank() || eventPackage != currentPackage) return false
        if (currentClassName.isNullOrBlank() || eventClassName.isNullOrBlank()) return true
        return eventClassName == currentClassName
    }
}
