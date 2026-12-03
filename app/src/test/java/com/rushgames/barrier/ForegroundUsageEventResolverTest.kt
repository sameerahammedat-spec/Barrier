package com.rushgames.barrier

import android.app.usage.UsageEvents
import com.rushgames.barrier.service.ForegroundUsageEventResolver
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundUsageEventResolverTest {
    @Test
    fun api26To28UsesMoveToForeground() {
        assertTrue(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.MOVE_TO_FOREGROUND,
                28
            )
        )
        assertFalse(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.ACTIVITY_RESUMED,
                28
            )
        )
    }

    @Test
    fun api29AndLaterUsesActivityResumed() {
        assertTrue(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.ACTIVITY_RESUMED,
                29
            )
        )
        assertFalse(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.MOVE_TO_FOREGROUND,
                29
            )
        )
    }
}
