package com.rushgames.barrier.service

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.rushgames.barrier.MainActivity
import com.rushgames.barrier.data.dao.StatsDao
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.AttemptType
import com.rushgames.barrier.data.model.AppFilterMode
import com.rushgames.barrier.data.model.SessionAppRuleEvaluator
import com.rushgames.barrier.data.model.BlockedAttempt
import com.rushgames.barrier.data.model.KnownBrowsers
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.StoredDataRecoveryReporter
import com.rushgames.barrier.data.model.WebsiteFilterMode
import com.rushgames.barrier.data.repository.BlocklistRepository
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.util.ProtectedAppPackages
import com.rushgames.barrier.ui.screens.restriction.RestrictionActivity
import com.rushgames.barrier.util.PermissionManager
import com.rushgames.barrier.util.StrictModeDevicePolicyController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class BlockingService : Service() {

    companion object {
        const val CHANNEL_ID = "barrier_blocking"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
    }

    @Inject lateinit var sessionRepository: SessionRepository
    @Inject lateinit var preferences: BarrierPreferences
    @Inject lateinit var blocklistRepository: BlocklistRepository
    @Inject lateinit var statsDao: StatsDao

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val protectedPackages by lazy(LazyThreadSafetyMode.NONE) {
        ProtectedAppPackages.resolve(this)
    }
    private var monitoringJob: Job? = null

    private var lastBlockedPkg: String? = null
    private var lastBlockedTimestamp: Long = 0
    private var lastNotificationRemainingMinute: Long? = null
    private var lastUsageQueryTimestamp: Long = 0L
    private var lastForegroundEventTimestamp: Long = Long.MIN_VALUE
    private var lastKnownForegroundPackage: String? = null
    private var lastKnownForegroundClassName: String? = null
    private var lastLoggedForegroundPackage: String? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitoringLoop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                if (!PermissionManager.hasUsageStatsPermission(this)) {
                    Log.w("BlockingService", "Usage Access is unavailable; stopping app-usage monitoring")
                    stopMonitoringLoop()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startForegroundNotification()
                startMonitoringLoop()
                return START_STICKY
            }
            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private fun startForegroundNotification() {
        val accessibilityReady = PermissionManager.hasAccessibilityPermission(this)
        val message = if (accessibilityReady) {
            "Focus session active — enforcement services connected"
        } else {
            "Session is active, but Barrier Accessibility must be enabled to enforce restrictions"
        }
        if (!accessibilityReady) {
            Log.e("BlockingService", "Accessibility permission/service is unavailable; app and website restriction presentation may not work")
        }
        startForeground(NOTIFICATION_ID, buildNotification(message))
    }

    private fun startMonitoringLoop() {
        if (monitoringJob?.isActive == true) {
            Log.i("BlockingService", "Monitoring loop is already active; keeping the existing monitor")
            return
        }
        lastUsageQueryTimestamp = 0L
        lastForegroundEventTimestamp = Long.MIN_VALUE
        lastKnownForegroundPackage = null
        lastKnownForegroundClassName = null
        lastNotificationRemainingMinute = null
        lastBlockedPkg = null
        lastBlockedTimestamp = 0L
        monitoringJob = serviceScope.launch {
            if (preferences.storageRecoveryNotice.first() != null || StoredDataRecoveryReporter.hasCorruption) {
                StrictModeDevicePolicyController.clear(this@BlockingService)
                Log.e("BlockingService", "Session monitoring paused until saved session data is repaired")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            while (isActive) {
                if (!PermissionManager.hasUsageStatsPermission(this@BlockingService)) {
                    Log.w("BlockingService", "Usage Access was revoked; stopping app-usage monitoring")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }

                val activeSession = sessionRepository.getActiveSessionOnce()
                if (StoredDataRecoveryReporter.hasCorruption) {
                    StrictModeDevicePolicyController.clear(this@BlockingService)
                    Log.e("BlockingService", "Session rules paused because saved rule data is corrupt")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                if (activeSession == null) {
                    StrictModeDevicePolicyController.sync(this@BlockingService, null)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                if (activeSession.endTime <= System.currentTimeMillis()) {
                    sessionRepository.completeSession(activeSession.id)
                    StrictModeDevicePolicyController.sync(this@BlockingService, null)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                StrictModeDevicePolicyController.sync(this@BlockingService, activeSession)
                checkForegroundApp(activeSession)
                if (StoredDataRecoveryReporter.hasCorruption) {
                    StrictModeDevicePolicyController.clear(this@BlockingService)
                    Log.e("BlockingService", "Stopping monitoring after a corrupt session value was detected")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                delay(1000L) // Poll every second while an active session is enforced
            }
        }
    }

    private suspend fun checkForegroundApp(activeSession: Session) {
        if (StoredDataRecoveryReporter.hasCorruption) return
        val now = System.currentTimeMillis()

        if (now > activeSession.endTime) {
            sessionRepository.completeSession(activeSession.id)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        if (activeSession.status != SessionStatus.ACTIVE) return

        // Refresh the persistent notification only when its visible minute changes.
        val remainingMinutes = maxOf(0L, (activeSession.endTime - now) / 60_000L)
        if (lastNotificationRemainingMinute != remainingMinutes) {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.notify(
                NOTIFICATION_ID,
                buildNotification("${activeSession.name} active • ${remainingMinutes}m remaining")
            )
            lastNotificationRemainingMinute = remainingMinutes
        }

        val foregroundPackage = getForegroundPackageName() ?: run {
            Log.d("BlockingService", "No foreground package resolved from UsageEvents")
            return
        }
        if (foregroundPackage != lastLoggedForegroundPackage) {
            lastLoggedForegroundPackage = foregroundPackage
            Log.i(
                "BlockingService",
                "Foreground package=$foregroundPackage session=${activeSession.name} appMode=${activeSession.appFilterMode} blockedApps=${activeSession.blockedAppPackages.size} allowedApps=${activeSession.allowedAppPackages.size} blocklists=${activeSession.blocklistIds.size}"
            )
        }
        if (foregroundPackage == packageName) return

        val ignored = setOf(
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.settings",
            "com.android.launcher",
            "com.android.launcher3"
        )
        if (ignored.contains(foregroundPackage)) return

        if (foregroundPackage == lastBlockedPkg && (now - lastBlockedTimestamp) < 2000) {
            return
        }

        val appLabel = runCatching {
            val appInfo = packageManager.getApplicationInfo(foregroundPackage, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(foregroundPackage)

        // Use the same pure rule evaluator with the device-specific protected packages.
        val blockedBySessionRule = SessionAppRuleEvaluator.shouldBlock(
            foregroundPackage, activeSession, packageName, protectedPackages
        )
        if (blockedBySessionRule) {
            Log.w("BlockingService", "App rule matched package=$foregroundPackage mode=${activeSession.appFilterMode}")
            val reason = when (activeSession.appFilterMode) {
                AppFilterMode.BLOCK_SELECTED -> "Selected app blocked during session '${activeSession.name}'"
                AppFilterMode.ALLOWLIST_ONLY -> "App is not in the session allowlist '${activeSession.name}'"
                AppFilterMode.NONE -> "App blocked by session rule"
            }
            triggerBlock(foregroundPackage, appLabel, reason, activeSession.id)
            return
        }

        // 2. Unapproved Browser Check
        if (KnownBrowsers.ALL_KNOWN_BROWSERS.contains(foregroundPackage)) {
            if (!KnownBrowsers.SUPPORTED_BROWSERS.contains(foregroundPackage)) {
                triggerBlock(foregroundPackage, appLabel, "Unsupported Browser strictly blocked during session", activeSession.id)
                return
            }
        }

        // 3. Custom Blocklists Check
        val blocklistIds = activeSession.blocklistIds.mapNotNull { it.toLongOrNull() }
        if (blocklistIds.isNotEmpty()) {
            val blockedPackages = blocklistRepository.getBlockedPackageNamesForBlocklists(blocklistIds)
            if (blockedPackages.contains(foregroundPackage)) {
                Log.w("BlockingService", "App blocklist matched package=$foregroundPackage blocklistIds=$blocklistIds")
                triggerBlock(foregroundPackage, appLabel, "Blocked by session blocklist ('${activeSession.name}')", activeSession.id)
                return
            }
        }
    }

    private suspend fun triggerBlock(pkg: String, label: String, reason: String, sessionId: Long) {
        lastBlockedPkg = pkg
        lastBlockedTimestamp = System.currentTimeMillis()

        statsDao.insertBlockedAttempt(
            BlockedAttempt(
                sessionId = sessionId,
                type = AttemptType.APP,
                packageNameOrDomain = pkg,
                displayName = label
            )
        )

        Log.w("BlockingService", "Enforcing app restriction package=$pkg label=$label")
        val delegated = BarrierAccessibilityService.requestAppRestriction(label, reason)
        if (delegated) {
            Log.i("BlockingService", "Delegated app restriction presentation to the bound AccessibilityService")
        } else {
            Log.w("BlockingService", "AccessibilityService bridge is unavailable; attempting direct restriction launch")
            runCatching {
                RestrictionActivity.start(applicationContext, label, reason)
            }.onFailure { cause ->
                Log.e("BlockingService", "Could not launch app restriction screen for package=$pkg", cause)
            }
        }
    }

    private fun getForegroundPackageName(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val endTime = System.currentTimeMillis()
        // Seed state once from recent history, then query a small overlapping window.
        // Keeping the last foreground transition avoids losing the active app when
        // its resume event ages out of a short rolling query window.
        // Avoid scanning a full day of events on cold start; that can delay enforcement
        // after reboot. Seed from recent history, then overlap polls to tolerate jitter.
        val startTime = if (lastUsageQueryTimestamp == 0L) {
            endTime - 2L * 60L * 1000L
        } else {
            maxOf(endTime - 2L * 60L * 1000L, lastUsageQueryTimestamp - 10_000L)
        }

        return try {
            val events = usm.queryEvents(startTime, endTime) ?: return lastKnownForegroundPackage
            val event = UsageEvents.Event()

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (
                    ForegroundUsageEventResolver.isForegroundTransition(event.eventType, Build.VERSION.SDK_INT) &&
                    event.timeStamp >= lastForegroundEventTimestamp
                ) {
                    lastForegroundEventTimestamp = event.timeStamp
                    lastKnownForegroundPackage = event.packageName
                    lastKnownForegroundClassName = event.className
                } else if (
                    ForegroundUsageEventResolver.isBackgroundTransition(event.eventType, Build.VERSION.SDK_INT) &&
                    event.timeStamp >= lastForegroundEventTimestamp &&
                    ForegroundUsageEventResolver.shouldClearForeground(
                        lastKnownForegroundPackage,
                        lastKnownForegroundClassName,
                        event.packageName,
                        event.className
                    )
                ) {
                    lastForegroundEventTimestamp = event.timeStamp
                    lastKnownForegroundPackage = null
                    lastKnownForegroundClassName = null
                }
            }
            lastUsageQueryTimestamp = endTime
            lastKnownForegroundPackage
        } catch (cause: SecurityException) {
            lastKnownForegroundPackage = null
            lastKnownForegroundClassName = null
            lastUsageQueryTimestamp = 0L
            lastForegroundEventTimestamp = Long.MIN_VALUE
            Log.w("BlockingService", "Usage Access was revoked while reading app events", cause)
            null
        }
    }

    private fun stopMonitoringLoop() {
        monitoringJob?.cancel()
        monitoringJob = null
    }

    private fun buildNotification(message: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Barrier Session Monitoring")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Barrier Session",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown during active blocking sessions"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        stopMonitoringLoop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
