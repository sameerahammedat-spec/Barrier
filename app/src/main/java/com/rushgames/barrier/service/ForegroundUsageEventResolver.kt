package com.rushgames.barrier.service

import android.annotation.SuppressLint
import android.app.usage.UsageEvents
import android.os.Build

/**
 * Maps the foreground transition event supported by the running Android version.
 * ACTIVITY_RESUMED was added in API 29; API 26–28 report MOVE_TO_FOREGROUND.
 */
object ForegroundUsageEventResolver {
    @SuppressLint("InlinedApi") // API 29 constant is only evaluated on API 29+.
    fun isForegroundTransition(eventType: Int, sdkInt: Int): Boolean =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            eventType == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
        }
}
