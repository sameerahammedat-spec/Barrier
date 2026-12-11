package com.rushgames.barrier.worker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.service.BlockingService
import com.rushgames.barrier.util.StrictModeDevicePolicyController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Independent expiry safety-net for Device Owner restrictions.
 *
 * WorkManager remains the primary session-expiration mechanism. This alarm is a
 * second reconciliation trigger so policy cleanup is not dependent on the
 * foreground monitoring service staying alive.
 */
object StrictModeExpiryAlarm {
    private const val ACTION_EXPIRE = "com.rushgames.barrier.action.STRICT_MODE_EXPIRY"
    private const val EXTRA_SESSION_ID = "session_id"

    fun schedule(context: Context, sessionId: Long, endTime: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, StrictModeExpiryReceiver::class.java).apply {
            action = ACTION_EXPIRE
            putExtra(EXTRA_SESSION_ID, sessionId)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode(sessionId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endTime, pendingIntent)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, endTime, pendingIntent)
            }
        } catch (error: SecurityException) {
            // Inexact alarm fallback is available on supported Android releases.
            Log.w("BarrierStrictExpiry", "Could not schedule the strict-session expiry alarm", error)
            runCatching { alarmManager.set(AlarmManager.RTC_WAKEUP, endTime, pendingIntent) }
        }
    }

    private fun requestCode(sessionId: Long): Int = (sessionId xor (sessionId ushr 32)).toInt()

    internal fun isExpiryAction(action: String?): Boolean = action == ACTION_EXPIRE
}

@AndroidEntryPoint
class StrictModeExpiryReceiver : BroadcastReceiver() {
    @Inject lateinit var sessionRepository: SessionRepository

    override fun onReceive(context: Context, intent: Intent?) {
        if (!StrictModeExpiryAlarm.isExpiryAction(intent?.action)) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                sessionRepository.completeExpiredSessions(System.currentTimeMillis())
                val activeSession = sessionRepository.getActiveSessionOnce()
                val result = StrictModeDevicePolicyController.sync(appContext, activeSession)
                Log.i("BarrierStrictExpiry", "Expiry reconciliation completed: $result")
                if (activeSession != null && activeSession.isStrictMode &&
                    activeSession.endTime > System.currentTimeMillis()
                ) {
                    // Handles early delivery after a wall-clock change without losing cleanup.
                    StrictModeExpiryAlarm.schedule(appContext, activeSession.id, activeSession.endTime)
                }
                if (activeSession == null) {
                    appContext.stopService(Intent(appContext, BlockingService::class.java))
                }
            } catch (error: Exception) {
                Log.e("BarrierStrictExpiry", "Could not reconcile expired strict session", error)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
