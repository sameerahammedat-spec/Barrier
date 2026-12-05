package com.rushgames.barrier

import android.app.usage.UsageEvents
import com.rushgames.barrier.service.ForegroundUsageEventResolver
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundUsageEventResolverTest {
    @Test
    fun api26To28RecognizesForegroundAndBackgroundTransitions() {
        assertTrue(ForegroundUsageEventResolver.isForegroundTransition(UsageEvents.Event.MOVE_TO_FOREGROUND, 28))
        assertTrue(ForegroundUsageEventResolver.isBackgroundTransition(UsageEvents.Event.MOVE_TO_BACKGROUND, 28))
        assertFalse(ForegroundUsageEventResolver.isForegroundTransition(UNKNOWN_EVENT_TYPE, 28))
        assertFalse(ForegroundUsageEventResolver.isBackgroundTransition(UNKNOWN_EVENT_TYPE, 28))
    }

    @Test
    fun api29AndLaterRecognizesActivityResumeAndPauseTransitions() {
        assertTrue(ForegroundUsageEventResolver.isForegroundTransition(UsageEvents.Event.ACTIVITY_RESUMED, 29))
        assertTrue(ForegroundUsageEventResolver.isBackgroundTransition(UsageEvents.Event.ACTIVITY_PAUSED, 29))
        assertFalse(ForegroundUsageEventResolver.isForegroundTransition(UNKNOWN_EVENT_TYPE, 29))
        assertFalse(ForegroundUsageEventResolver.isBackgroundTransition(UNKNOWN_EVENT_TYPE, 29))
    }

    private companion object {
        const val UNKNOWN_EVENT_TYPE = Int.MAX_VALUE
    }
}
