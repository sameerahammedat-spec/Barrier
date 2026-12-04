package com.rushgames.barrier.service

import android.app.usage.UsageEvents
import android.os.Build

/**
 * Maps the foreground transition event supported by the running Android version.
 * ACTIVITY_RESUMED was added in API 29; API 26–28 report MOVE_TO_FOREGROUND.
 */
object ForegroundUsageEventResolver {
    fun isForegroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
        }
}
