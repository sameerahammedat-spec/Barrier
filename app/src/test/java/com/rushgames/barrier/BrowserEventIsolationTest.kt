package com.rushgames.barrier

import com.rushgames.barrier.service.BrowserEventIsolation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserEventIsolationTest {
    private val browsers = setOf("com.android.chrome", "com.microsoft.emmx")

    @Test
    fun inspectsOnlyWhenRootMatchesSupportedEventPackage() {
        assertTrue(
            BrowserEventIsolation.shouldInspectRoot(
                "com.android.chrome",
                "com.android.chrome",
                browsers
            )
        )
    }

    @Test
    fun rejectsRootFromDifferentPackageDuringWindowSwitch() {
        assertFalse(
            BrowserEventIsolation.shouldInspectRoot(
                "com.android.chrome",
                "com.google.android.apps.nbu.paisa.user",
                browsers
            )
        )
    }

    @Test
    fun rejectsFinancialEventPackageEvenIfRootMatches() {
        assertFalse(
            BrowserEventIsolation.shouldInspectRoot(
                "com.google.android.apps.nbu.paisa.user",
                "com.google.android.apps.nbu.paisa.user",
                browsers
            )
        )
    }

    @Test
    fun rejectsMissingPackageNames() {
        assertFalse(BrowserEventIsolation.shouldInspectRoot(null, "com.android.chrome", browsers))
        assertFalse(BrowserEventIsolation.shouldInspectRoot("com.android.chrome", null, browsers))
    }
}
