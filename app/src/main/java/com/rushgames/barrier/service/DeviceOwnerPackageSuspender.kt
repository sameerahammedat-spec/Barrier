package com.rushgames.barrier.service

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.rushgames.barrier.receiver.BarrierDeviceAdminReceiver

/**
 * Owns only the packages that this Barrier installation successfully suspended.
 * Existing suspensions created by another policy controller are never claimed or
 * unsuspended by Barrier.
 */
class DeviceOwnerPackageSuspender(context: Context) {
    private val appContext = context.applicationContext
    private val policyManager =
        appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val packageManager = appContext.packageManager
    private val admin = ComponentName(appContext, BarrierDeviceAdminReceiver::class.java)
    private val preferences =
        appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun isDeviceOwner(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            policyManager.isDeviceOwnerApp(appContext.packageName)

    @Synchronized
    fun reconcile(desiredPackages: Set<String>, sessionId: Long? = null): Result {
        if (!isDeviceOwner()) return Result.NotDeviceOwner
        val desired = desiredPackages.filter { it.isNotBlank() && it != appContext.packageName }.toSet()
        val owned = preferences.getStringSet(KEY_OWNED_PACKAGES, emptySet()).orEmpty().toMutableSet()
        val toRelease = owned - desired
        val toAcquire = desired - owned

        val releaseFailures = releasePackages(toRelease)
        owned.removeAll(toRelease - releaseFailures)

        // Re-apply suspension if an owned app was uninstalled/reinstalled or its
        // suspension was otherwise cleared while it remained in the desired rules.
        val ownedNeedingRestore = owned.intersect(desired).filterNot(::isPackageSuspended).toSet()

        // Do not take ownership of a package already suspended by another controller.
        val packagesToSuspend = (toAcquire + ownedNeedingRestore).filterNot(::isPackageSuspended).toSet()

        val suspendFailures = suspendPackages(packagesToSuspend)
        owned.addAll(packagesToSuspend - suspendFailures)
        val policyApplied = suspendFailures.isEmpty() && releaseFailures.isEmpty()
        val stateSaved = preferences.edit()
            .putStringSet(KEY_OWNED_PACKAGES, owned)
            .putBoolean(KEY_LAST_RECONCILE_SUCCESS, policyApplied)
            .putLong(KEY_LAST_RECONCILE_AT, System.currentTimeMillis())
            .putInt(KEY_LAST_RECONCILE_COUNT, owned.size)
            .putLong(KEY_LAST_RECONCILE_SESSION_ID, sessionId ?: NO_SESSION_ID)
            .commit()
        if (!stateSaved) {
            Log.e(TAG, "Could not persist Barrier-owned suspended package state; recovery may require administrator action")
            preferences.edit().putBoolean(KEY_LAST_RECONCILE_SUCCESS, false).apply()
        }

        return Result.Applied(
            suspendedByBarrier = owned.toSet(),
            failedToSuspend = suspendFailures,
            failedToRelease = releaseFailures
        )
    }

    @Synchronized
    fun releaseAll(): Result = reconcile(emptySet())

    fun hasSuccessfulReconcile(sessionId: Long): Boolean =
        preferences.getBoolean(KEY_LAST_RECONCILE_SUCCESS, false) &&
            preferences.getLong(KEY_LAST_RECONCILE_AT, 0L) > 0L &&
            preferences.getInt(KEY_LAST_RECONCILE_COUNT, 0) > 0 &&
            preferences.getLong(KEY_LAST_RECONCILE_SESSION_ID, NO_SESSION_ID) == sessionId

    private fun isPackageSuspended(packageName: String): Boolean =
        runCatching {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                packageManager.isPackageSuspended(packageName)
        }.getOrDefault(false)

    private fun suspendPackages(packages: Set<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val failures = mutableSetOf<String>()
        packages.toList().chunked(MAX_BATCH_SIZE).forEach { batch ->
            try {
                policyManager.setPackagesSuspended(admin, batch.toTypedArray(), true).forEach(failures::add)
            } catch (error: SecurityException) {
                Log.e(TAG, "Device Owner permission rejected package suspension", error)
                failures += batch
            } catch (error: RuntimeException) {
                Log.e(TAG, "Package suspension failed for batch", error)
                failures += batch
            }
        }
        return failures
    }

    private fun releasePackages(packages: Set<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val failures = mutableSetOf<String>()
        val installed = packages.filter { packageName ->
            runCatching {
                packageManager.getApplicationInfo(packageName, 0)
                true
            }.getOrElse { false }
        }.toSet()

        // Uninstalled packages cannot remain suspended; drop them from our ownership set.
        packages.toList().chunked(MAX_BATCH_SIZE).forEach { batch ->
            val present = batch.filter { it in installed }
            if (present.isEmpty()) return@forEach
            try {
                policyManager.setPackagesSuspended(admin, present.toTypedArray(), false).forEach(failures::add)
            } catch (error: SecurityException) {
                Log.e(TAG, "Device Owner permission rejected package unsuspension", error)
                failures += present
            } catch (error: RuntimeException) {
                Log.e(TAG, "Package unsuspension failed for batch", error)
                failures += present
            }
        }
        return failures
    }

    sealed interface Result {
        data object NotDeviceOwner : Result
        data class Applied(
            val suspendedByBarrier: Set<String>,
            val failedToSuspend: Set<String>,
            val failedToRelease: Set<String>
        ) : Result
    }

    private companion object {
        const val TAG = "BarrierDeviceOwner"
        const val PREFERENCES_NAME = "device_owner_suspensions"
        const val KEY_OWNED_PACKAGES = "owned_packages"
        const val KEY_LAST_RECONCILE_SUCCESS = "last_reconcile_success"
        const val KEY_LAST_RECONCILE_AT = "last_reconcile_at"
        const val KEY_LAST_RECONCILE_COUNT = "last_reconcile_count"
        const val KEY_LAST_RECONCILE_SESSION_ID = "last_reconcile_session_id"
        const val NO_SESSION_ID = -1L
        const val MAX_BATCH_SIZE = 50
    }
}
