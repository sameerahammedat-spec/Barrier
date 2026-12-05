package com.rushgames.barrier.service

import com.rushgames.barrier.data.model.AppFilterMode
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceOwnerSuspensionPlannerTest {

    private val now = 1_000_000L

    private fun activeSession(
        mode: AppFilterMode,
        allowed: List<String> = emptyList(),
        blocked: List<String> = emptyList()
    ) = Session(
        name = "Test focus",
        durationMinutes = 30,
        startTime = now,
        endTime = now + 30 * 60_000L,
        status = SessionStatus.ACTIVE,
        appFilterMode = mode,
        allowedAppPackages = allowed,
        blockedAppPackages = blocked
    )

    private val installed = listOf(
        DeviceOwnerSuspensionPlanner.InstalledPackage("com.example.social", false),
        DeviceOwnerSuspensionPlanner.InstalledPackage("com.example.mail", false),
        DeviceOwnerSuspensionPlanner.InstalledPackage("com.example.system", true),
        DeviceOwnerSuspensionPlanner.InstalledPackage("com.rushgames.barrier", false),
        DeviceOwnerSuspensionPlanner.InstalledPackage("com.example.bank", false, isFinancialApp = true)
    )

    @Test
    fun blockSelectedSuspendsOnlySelectedInstalledThirdPartyPackages() {
        val result = DeviceOwnerSuspensionPlanner.plan(
            session = activeSession(AppFilterMode.BLOCK_SELECTED, blocked = listOf("com.example.social", "com.not.installed")),
            installedPackages = installed,
            barrierPackageName = "com.rushgames.barrier",
            protectedPackages = emptySet(),
            financialPackages = setOf("com.example.bank"),
            blocklistPackages = emptySet(),
            now = now
        )
        assertEquals(setOf("com.example.social"), result)
    }

    @Test
    fun allowlistOnlySuspendsOtherThirdPartyAppsButKeepsProtectedPackages() {
        val result = DeviceOwnerSuspensionPlanner.plan(
            session = activeSession(AppFilterMode.ALLOWLIST_ONLY, allowed = listOf("com.example.mail")),
            installedPackages = installed,
            barrierPackageName = "com.rushgames.barrier",
            protectedPackages = emptySet(),
            financialPackages = setOf("com.example.bank"),
            blocklistPackages = emptySet(),
            now = now
        )
        assertEquals(setOf("com.example.social"), result)
    }

    @Test
    fun blocklistRulesApplyEvenWhenAppFilterModeIsNone() {
        val result = DeviceOwnerSuspensionPlanner.plan(
            session = activeSession(AppFilterMode.NONE),
            installedPackages = installed,
            barrierPackageName = "com.rushgames.barrier",
            protectedPackages = emptySet(),
            financialPackages = emptySet(),
            blocklistPackages = setOf("com.example.mail"),
            now = now
        )
        assertEquals(setOf("com.example.mail"), result)
    }

    @Test
    fun financeCategoryAppsAreNeverSuspendedEvenIfExplicitlySelected() {
        val result = DeviceOwnerSuspensionPlanner.plan(
            session = activeSession(AppFilterMode.BLOCK_SELECTED, blocked = listOf("com.example.bank")),
            installedPackages = installed,
            barrierPackageName = "com.rushgames.barrier",
            protectedPackages = emptySet(),
            financialPackages = emptySet(),
            blocklistPackages = emptySet(),
            now = now
        )
        assertEquals(emptySet<String>(), result)
    }

    @Test
    fun expiredOrInactiveSessionSuspendsNothing() {
        val expired = activeSession(AppFilterMode.ALLOWLIST_ONLY).copy(endTime = now)
        val result = DeviceOwnerSuspensionPlanner.plan(
            session = expired,
            installedPackages = installed,
            barrierPackageName = "com.rushgames.barrier",
            protectedPackages = emptySet(),
            financialPackages = emptySet(),
            blocklistPackages = emptySet(),
            now = now
        )
        assertEquals(emptySet<String>(), result)
    }
}
