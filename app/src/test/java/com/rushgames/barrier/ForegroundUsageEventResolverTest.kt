package com.rushgames.barrier

import android.app.usage.UsageEvents
import com.rushgames.barrier.service.ForegroundUsageEventResolver
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundUsageEventResolverTest {
    @Test
    fun api26To28AcceptsForegroundAndBackgroundTransitions() {
        assertTrue(ForegroundUsageEventResolver.isForegroundTransition(UsageEvents.Event.MOVE_TO_FOREGROUND, 28))
        assertTrue(ForegroundUsageEventResolver.isBackgroundTransition(UsageEvents.Event.MOVE_TO_BACKGROUND, 28))
        assertFalse(ForegroundUsageEventResolver.isBackgroundTransition(UNKNOWN_EVENT_TYPE, 28))
    }

    @Test
    fun api29AndLaterAcceptsResumedAndPausedTransitions() {
        assertTrue(ForegroundUsageEventResolver.isForegroundTransition(UsageEvents.Event.ACTIVITY_RESUMED, 29))
        assertTrue(ForegroundUsageEventResolver.isBackgroundTransition(UsageEvents.Event.ACTIVITY_PAUSED, 29))
        assertFalse(ForegroundUsageEventResolver.isBackgroundTransition(UNKNOWN_EVENT_TYPE, 29))
        assertFalse(ForegroundUsageEventResolver.isBackgroundTransition(UsageEvents.Event.ACTIVITY_STOPPED, 29))
    }

    @Test
    fun matchingActivityPauseClearsCurrentForeground() {
        assertTrue(ForegroundUsageEventResolver.shouldClearForeground(
            "com.example.app", "com.example.app.HomeActivity",
            "com.example.app", "com.example.app.HomeActivity"
        ))
    }

    @Test
    fun delayedPauseFromOlderActivityDoesNotClearNewerActivity() {
        assertFalse(ForegroundUsageEventResolver.shouldClearForeground(
            "com.example.app", "com.example.app.SettingsActivity",
            "com.example.app", "com.example.app.HomeActivity"
        ))
    }

    @Test
    fun pauseFromDifferentPackageDoesNotClearCurrentForeground() {
        assertFalse(ForegroundUsageEventResolver.shouldClearForeground(
            "com.example.app", "com.example.app.HomeActivity",
            "com.other.app", "com.other.app.MainActivity"
        ))
    }

    @Test
    fun missingActivityClassFallsBackToPackageMatching() {
        assertTrue(ForegroundUsageEventResolver.shouldClearForeground(
            "com.example.app", "com.example.app.HomeActivity",
            "com.example.app", null
        ))
        assertFalse(ForegroundUsageEventResolver.shouldClearForeground(
            "com.example.app", "com.example.app.HomeActivity",
            "com.other.app", null
        ))
    }

    private companion object {
        const val UNKNOWN_EVENT_TYPE = Int.MAX_VALUE
    }
}
