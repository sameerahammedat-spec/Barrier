package com.rushgames.barrier.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundUsageEventResolverTest {

    @Test
    fun delayedPauseFromPreviousActivityDoesNotClearNewActivityInSamePackage() {
        assertFalse(
            ForegroundUsageEventResolver.shouldClearForeground(
                currentPackage = "com.example.reader",
                currentClassName = "com.example.reader.HomeActivity",
                eventPackage = "com.example.reader",
                eventClassName = "com.example.reader.SplashActivity"
            )
        )
    }

    @Test
    fun pauseFromCurrentActivityClearsForegroundPackage() {
        assertTrue(
            ForegroundUsageEventResolver.shouldClearForeground(
                currentPackage = "com.example.reader",
                currentClassName = "com.example.reader.HomeActivity",
                eventPackage = "com.example.reader",
                eventClassName = "com.example.reader.HomeActivity"
            )
        )
    }

    @Test
    fun pauseFromDifferentPackageDoesNotClearForegroundPackage() {
        assertFalse(
            ForegroundUsageEventResolver.shouldClearForeground(
                currentPackage = "com.example.reader",
                currentClassName = "com.example.reader.HomeActivity",
                eventPackage = "com.example.mail",
                eventClassName = "com.example.mail.InboxActivity"
            )
        )
    }

    @Test
    fun missingActivityClassFallsBackToPackageMatching() {
        assertTrue(
            ForegroundUsageEventResolver.shouldClearForeground(
                currentPackage = "com.example.reader",
                currentClassName = "com.example.reader.HomeActivity",
                eventPackage = "com.example.reader",
                eventClassName = null
            )
        )
    }
}
