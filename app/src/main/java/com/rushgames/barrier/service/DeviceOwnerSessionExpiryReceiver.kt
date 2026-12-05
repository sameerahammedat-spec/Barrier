package com.rushgames.barrier.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.repository.SessionRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Best-effort expiry safety net for Device Owner suspensions if the monitoring
 * service process is reclaimed. Android cancels app alarms on force-stop, so this
 * is not a substitute for the documented recovery procedure.
 */
@AndroidEntryPoint
class DeviceOwnerSessionExpiryReceiver : BroadcastReceiver() {
    @Inject lateinit var sessionRepository: SessionRepository

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_EXPIRE) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val now = System.currentTimeMillis()
                val session = sessionRepository.getActiveSessionOnce()
                if (session != null && session.status == SessionStatus.ACTIVE && session.endTime > now) {
                    DeviceOwnerSessionExpiryAlarm.schedule(context, session.endTime)
                    Log.i(TAG, "Expiry alarm was early; retained suspensions for active session ${session.id}")
                } else {
                    if (session != null && session.endTime <= now) {
                        sessionRepository.completeSession(session.id)
                    }
                    DeviceOwnerPackageSuspender(context).releaseAll()
                    Log.i(TAG, "Session expired or inactive; released Barrier-owned package suspensions")
                }
            } catch (error: Exception) {
                Log.e(TAG, "Expiry recovery failed; attempting fail-open release", error)
                runCatching { DeviceOwnerPackageSuspender(context).releaseAll() }
                    .onFailure { Log.e(TAG, "Fail-open package release also failed", it) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_EXPIRE = "com.rushgames.barrier.action.DEVICE_OWNER_SESSION_EXPIRE"
        private const val TAG = "BarrierDeviceOwnerExpiry"
    }
}

object DeviceOwnerSessionExpiryAlarm {
    private const val REQUEST_CODE = 9235

    fun schedule(context: Context, endTimeMillis: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = pendingIntent(context)
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            endTimeMillis,
            pendingIntent
        )
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, DeviceOwnerSessionExpiryReceiver::class.java)
                .setAction(DeviceOwnerSessionExpiryReceiver.ACTION_EXPIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
