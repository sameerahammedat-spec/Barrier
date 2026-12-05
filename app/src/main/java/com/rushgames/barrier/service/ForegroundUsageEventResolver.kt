package com.rushgames.barrier.service

import android.app.usage.UsageEvents
import android.os.Build

/**
 * Maps foreground/background lifecycle events across Android versions.
 *
 * On Android 10+, PAUSED is an activity-level transition, not necessarily a
 * package-level transition. An app can resume a replacement Activity before
 * the previous Activity reports PAUSED. Only let a matching Activity clear
 * the foreground state; otherwise rapid transitions inside one app can make
 * UsageStats enforcement lose the package that is actually on screen.
 */
object ForegroundUsageEventResolver {
    fun isForegroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
        }

    fun isBackgroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_PAUSED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_BACKGROUND
        }

    /**
     * A delayed PAUSED event from an older Activity must not clear a newer
     * resumed Activity belonging to the same package.
     *
     * Some OEM event records omit className. In that case, retain the legacy
     * package-level comparison rather than making foreground state immortal.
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
