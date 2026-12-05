package com.rushgames.barrier.service

import com.rushgames.barrier.data.model.KnownBrowsers
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionAppRuleEvaluator
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.model.AppFilterMode

/**
 * Produces the complete set of installed third-party packages that a fully managed
 * Barrier device should suspend for the current session. This is deliberately
 * independent of UsageStats foreground detection.
 */
internal object DeviceOwnerSuspensionPlanner {

    data class InstalledPackage(
        val packageName: String,
        val isSystemApp: Boolean,
        val isFinancialApp: Boolean = false
    )

    fun plan(
        session: Session,
        installedPackages: Collection<InstalledPackage>,
        barrierPackageName: String,
        protectedPackages: Set<String>,
        financialPackages: Set<String>,
        blocklistPackages: Set<String>,
        now: Long
    ): Set<String> {
        if (session.status != SessionStatus.ACTIVE || session.endTime <= now) return emptySet()

        val protected = protectedPackages + financialPackages + barrierPackageName
        return installedPackages.asSequence()
            // Do not suspend system packages through the generic allowlist rule.
            // Explicitly selected system apps are also excluded for device safety.
            .filterNot { it.isSystemApp || it.isFinancialApp }
            .map { it.packageName }
            .filter { it.isNotBlank() && it !in protected }
            .filter { packageName ->
                SessionAppRuleEvaluator.shouldBlock(
                    packageName = packageName,
                    session = session,
                    barrierPackageName = barrierPackageName,
                    additionalProtectedPackages = protected
                ) ||
                    packageName in blocklistPackages ||
                    (packageName in KnownBrowsers.ALL_KNOWN_BROWSERS &&
                        packageName !in KnownBrowsers.SUPPORTED_BROWSERS)
            }
            .toSet()
    }
}
