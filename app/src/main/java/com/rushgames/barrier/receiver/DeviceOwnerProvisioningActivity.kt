package com.rushgames.barrier.receiver

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.os.Bundle
import android.util.Log

/**
 * Device Policy Controller provisioning entry point.
 *
 * Android 12+ invokes GET_PROVISIONING_MODE and ADMIN_POLICY_COMPLIANCE during
 * QR/NFC/zero-touch fully-managed provisioning. This does not self-promote an
 * already configured phone to Device Owner; Android's managed provisioning flow
 * must establish ownership.
 */
class DeviceOwnerProvisioningActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            DevicePolicyManager.ACTION_GET_PROVISIONING_MODE -> {
                setResult(
                    RESULT_OK,
                    intent.apply {
                        putExtra(
                            DevicePolicyManager.EXTRA_PROVISIONING_MODE,
                            DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
                        )
                    }
                )
                finish()
            }

            DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE -> {
                val isOwner = getSystemService(DevicePolicyManager::class.java)
                    ?.isDeviceOwnerApp(packageName) == true
                Log.i(TAG, "Provisioning compliance callback; deviceOwner=$isOwner")
                setResult(if (isOwner) RESULT_OK else RESULT_CANCELED)
                finish()
            }

            else -> {
                Log.w(TAG, "Unsupported provisioning action: ${intent?.action}")
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    private companion object {
        const val TAG = "BarrierProvisioning"
    }
}
