package com.rushgames.barrier

import android.app.usage.UsageEvents
import com.rushgames.barrier.service.ForegroundUsageEventResolver
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundUsageEventResolverTest {
    @Test
    fun api26To28AcceptsForegroundTransitionAndRejectsUnknownEvent() {
        assertTrue(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.MOVE_TO_FOREGROUND,
                28
            )
        )
        assertFalse(
            ForegroundUsageEventResolver.isForegroundTransition(
                UNKNOWN_EVENT_TYPE,
                28
            )
        )
    }

    @Test
    fun api29AndLaterAcceptsForegroundTransitionAndRejectsUnknownEvent() {
        assertTrue(
            ForegroundUsageEventResolver.isForegroundTransition(
                UsageEvents.Event.ACTIVITY_RESUMED,
                29
            )
        )
        assertFalse(
            ForegroundUsageEventResolver.isForegroundTransition(
                UNKNOWN_EVENT_TYPE,
                29
            )
        )
    }

    private companion object {
        // MOVE_TO_FOREGROUND and ACTIVITY_RESUMED share the same numeric
        // event value in Android's UsageEvents API, so they cannot be
        // distinguished by passing one alias or the other to this resolver.
        const val UNKNOWN_EVENT_TYPE = Int.MAX_VALUE
    }
}
