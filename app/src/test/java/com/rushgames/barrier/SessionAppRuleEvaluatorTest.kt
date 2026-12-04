package com.rushgames.barrier

import com.rushgames.barrier.data.model.AppFilterMode
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionAppRuleEvaluator
import com.rushgames.barrier.util.FinancialAppPackages
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAppRuleEvaluatorTest {
    private fun session(
        mode: AppFilterMode,
        blocked: List<String> = emptyList(),
        allowed: List<String> = emptyList()
    ) = Session(
        name = "Test",
        durationMinutes = 30,
        appFilterMode = mode,
        blockedAppPackages = blocked,
        allowedAppPackages = allowed
    )

    @Test
    fun blockSelectedBlocksOnlySelectedPackages() {
        val rules = session(AppFilterMode.BLOCK_SELECTED, blocked = listOf("com.example.social"))
        assertTrue(SessionAppRuleEvaluator.shouldBlock("com.example.social", rules, "com.rushgames.barrier"))
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.example.mail", rules, "com.rushgames.barrier"))
    }

    @Test
    fun allowlistOnlyBlocksPackagesNotInAllowlist() {
        val rules = session(AppFilterMode.ALLOWLIST_ONLY, allowed = listOf("com.example.mail"))
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.example.mail", rules, "com.rushgames.barrier"))
        assertTrue(SessionAppRuleEvaluator.shouldBlock("com.example.social", rules, "com.rushgames.barrier"))
    }

    @Test
    fun noneModeDoesNotBlockApps() {
        assertFalse(
            SessionAppRuleEvaluator.shouldBlock(
                "com.example.social",
                session(AppFilterMode.NONE),
                "com.rushgames.barrier"
            )
        )
    }

    @Test
    fun dynamicallyResolvedHomeAndDialerPackagesAreNeverBlocked() {
        val rules = session(AppFilterMode.ALLOWLIST_ONLY, allowed = listOf("com.example.mail"))
        assertFalse(
            SessionAppRuleEvaluator.shouldBlock(
                "com.oem.home",
                rules,
                "com.rushgames.barrier",
                setOf("com.oem.home", "com.oem.dialer")
            )
        )
        assertFalse(
            SessionAppRuleEvaluator.shouldBlock(
                "com.oem.dialer",
                rules,
                "com.rushgames.barrier",
                setOf("com.oem.home", "com.oem.dialer")
            )
        )
    }

    @Test
    fun configuredFinancialAppsAreExcludedFromBothSessionModes() {
        val blockedMode = session(
            AppFilterMode.BLOCK_SELECTED,
            blocked = listOf("com.google.android.apps.nbu.paisa.user", "com.phonepe.app")
        )
        val allowlistMode = session(
            AppFilterMode.ALLOWLIST_ONLY,
            allowed = listOf("com.example.mail")
        )

        FinancialAppPackages.defaultPackages.forEach { financialPackage ->
            assertFalse(
                "Financial app should be protected in BLOCK_SELECTED: $financialPackage",
                SessionAppRuleEvaluator.shouldBlock(
                    financialPackage,
                    blockedMode,
                    "com.rushgames.barrier",
                    FinancialAppPackages.defaultPackages
                )
            )
            assertFalse(
                "Financial app should be protected in ALLOWLIST_ONLY: $financialPackage",
                SessionAppRuleEvaluator.shouldBlock(
                    financialPackage,
                    allowlistMode,
                    "com.rushgames.barrier",
                    FinancialAppPackages.defaultPackages
                )
            )
        }
    }

    @Test
    fun userCanRemoveAnAppFromTheFinancialExclusionSet() {
        val rules = session(
            AppFilterMode.BLOCK_SELECTED,
            blocked = listOf("com.google.android.apps.nbu.paisa.user")
        )
        assertTrue(
            SessionAppRuleEvaluator.shouldBlock(
                "com.google.android.apps.nbu.paisa.user",
                rules,
                "com.rushgames.barrier",
                additionalProtectedPackages = emptySet()
            )
        )
    }

    @Test
    fun essentialPackagesAndBarrierAreNeverBlocked() {
        val rules = session(
            AppFilterMode.BLOCK_SELECTED,
            blocked = listOf("com.rushgames.barrier", "com.android.settings", "com.android.systemui")
        )
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.rushgames.barrier", rules, "com.rushgames.barrier"))
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.android.settings", rules, "com.rushgames.barrier"))
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.android.systemui", rules, "com.rushgames.barrier"))
        assertFalse(SessionAppRuleEvaluator.shouldBlock("com.android.phone", rules, "com.rushgames.barrier"))
    }
}
