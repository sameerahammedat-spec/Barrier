package com.rushgames.barrier.util

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.UserManager
import android.util.Log
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.receiver.BarrierDeviceAdminReceiver

/**
 * Applies Android-managed restrictions for an explicitly configured Strict Mode session.
 *
 * These restrictions are available only when Barrier has been provisioned as the
 * Device Owner and its Device Admin receiver is active. Ordinary Device Admin
 * activation is not sufficient. Android does not expose a public Device Owner
 * user restriction for disabling Accessibility configuration, so this controller
 * deliberately does not claim to lock that Settings page.
 *
 * The restrictions are time-bounded by the persisted session end time and must be
 * synchronized on service start, boot, and session completion.
 */
object StrictModeDevicePolicyController {
    private const val TAG = "BarrierStrictPolicy"

    private val strictModeRestrictions = listOf(
        UserManager.DISALLOW_INSTALL_APPS,
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_APPS_CONTROL
    )

    enum class SyncResult {
        APPLIED,
        CLEARED,
        NOT_DEVICE_OWNER,
        FAILED
    }

    fun sync(context: Context, session: Session?): SyncResult {
        val appContext = context.applicationContext
        val policyManager = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as? DevicePolicyManager ?: return SyncResult.FAILED
        val admin = ComponentName(appContext, BarrierDeviceAdminReceiver::class.java)

        if (!policyManager.isDeviceOwnerApp(appContext.packageName) ||
            !policyManager.isAdminActive(admin)
        ) {
            // Do not pretend legacy Device Admin can enforce these system restrictions.
            return SyncResult.NOT_DEVICE_OWNER
        }

        val shouldEnforce = shouldEnforce(session, System.currentTimeMillis())

        return try {
            if (shouldEnforce) {
                strictModeRestrictions.forEach { restriction ->
                    policyManager.addUserRestriction(admin, restriction)
                }
                Log.i(TAG, "Device Owner Strict Mode restrictions applied until session expiry")
                SyncResult.APPLIED
            } else {
                clear(policyManager, admin)
                SyncResult.CLEARED
            }
        } catch (securityException: SecurityException) {
            Log.e(TAG, "Android rejected Strict Mode device policy update", securityException)
            SyncResult.FAILED
        } catch (exception: RuntimeException) {
            Log.e(TAG, "Could not synchronize Strict Mode device policies", exception)
            SyncResult.FAILED
        }
    }


    internal fun shouldEnforce(session: Session?, now: Long): Boolean =
        session?.let {
            it.status == SessionStatus.ACTIVE && it.isStrictMode && now < it.endTime
        } == true

    fun clear(context: Context): SyncResult {
        val appContext = context.applicationContext
        val policyManager = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as? DevicePolicyManager ?: return SyncResult.FAILED
        val admin = ComponentName(appContext, BarrierDeviceAdminReceiver::class.java)

        if (!policyManager.isDeviceOwnerApp(appContext.packageName) ||
            !policyManager.isAdminActive(admin)
        ) {
            return SyncResult.NOT_DEVICE_OWNER
        }

        return try {
            clear(policyManager, admin)
            SyncResult.CLEARED
        } catch (securityException: SecurityException) {
            Log.e(TAG, "Android rejected Strict Mode policy cleanup", securityException)
            SyncResult.FAILED
        } catch (exception: RuntimeException) {
            Log.e(TAG, "Could not clear Strict Mode device policies", exception)
            SyncResult.FAILED
        }
    }

    private fun clear(policyManager: DevicePolicyManager, admin: ComponentName) {
        strictModeRestrictions.forEach { restriction ->
            policyManager.clearUserRestriction(admin, restriction)
        }
        Log.i(TAG, "Device Owner Strict Mode restrictions cleared")
    }
}
