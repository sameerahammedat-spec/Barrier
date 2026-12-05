package com.rushgames.barrier.service

import android.app.usage.UsageEvents
import android.os.Build

/**
 * Maps foreground/background lifecycle events across Android versions.
 *
 * API 29+ exposes ACTIVITY_RESUMED/ACTIVITY_PAUSED. API 26–28 expose
 * MOVE_TO_FOREGROUND/MOVE_TO_BACKGROUND. Android currently aliases these
 * event values, but keeping the API-aware mapping documents the contract.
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
}
