package com.rushgames.barrier.service

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.Intent
import android.os.IBinder
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import com.rushgames.barrier.util.FinancialAppPackages
import com.rushgames.barrier.ui.screens.restriction.RestrictionActivity
import com.rushgames.barrier.util.PermissionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class BlockingService : Service() {

    companion object {
        const val CHANNEL_ID = "barrier_blocking"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        private const val DEVICE_OWNER_RECONCILE_INTERVAL_MS = 30_000L
    }

    @Inject lateinit var sessionRepository: SessionRepository
    @Inject lateinit var preferences: BarrierPreferences
    @Inject lateinit var blocklistRepository: BlocklistRepository
    @Inject lateinit var statsDao: StatsDao

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deviceOwnerSuspender by lazy(LazyThreadSafetyMode.NONE) { DeviceOwnerPackageSuspender(this) }
    private val protectedPackages by lazy(LazyThreadSafetyMode.NONE) {
        ProtectedAppPackages.resolve(this)
    }
    private var monitoringJob: Job? = null

    private var lastBlockedPkg: String? = null
    private var lastBlockedTimestamp: Long = 0
    private var lastOverlayPermissionWarningAt: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appBlockOverlay by lazy(LazyThreadSafetyMode.NONE) { AppBlockOverlay(this) }
    private var lastNotificationRemainingMinute: Long? = null
    private var lastDeviceOwnerReconcileAt: Long = 0L
    private var lastDeviceOwnerSessionId: Long? = null
    private var lastUsageQueryTimestamp: Long = 0L
    private var lastForegroundEventTimestamp: Long = Long.MIN_VALUE
    private var lastKnownForegroundPackage: String? = null
    private var lastKnownForegroundClassName: String? = null

    private data class ForegroundApp(val packageName: String, val className: String?)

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
                if (!deviceOwnerSuspender.isDeviceOwner() && !PermissionManager.hasUsageStatsPermission(this)) {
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
        val notification = buildNotification("Focus session active — monitoring app activity")
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun startMonitoringLoop() {
        monitoringJob?.cancel()
        lastUsageQueryTimestamp = 0L
        lastForegroundEventTimestamp = Long.MIN_VALUE
        lastKnownForegroundPackage = null
        lastKnownForegroundClassName = null
        lastNotificationRemainingMinute = null
        lastDeviceOwnerReconcileAt = 0L
        lastDeviceOwnerSessionId = null
        lastBlockedPkg = null
        lastBlockedTimestamp = 0L
        monitoringJob = serviceScope.launch {
            if (preferences.storageRecoveryNotice.first() != null || StoredDataRecoveryReporter.hasCorruption) {
                Log.e("BlockingService", "Session monitoring paused until saved session data is repaired")
                deviceOwnerSuspender.releaseAll()
                DeviceOwnerSessionExpiryAlarm.cancel(this@BlockingService)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            while (isActive) {
                if (!deviceOwnerSuspender.isDeviceOwner() && !PermissionManager.hasUsageStatsPermission(this@BlockingService)) {
                    Log.w("BlockingService", "Usage Access was revoked; stopping app-usage monitoring")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }

                val activeSession = sessionRepository.getActiveSessionOnce()
                if (StoredDataRecoveryReporter.hasCorruption) {
                    Log.e("BlockingService", "Session rules paused because saved rule data is corrupt")
                    deviceOwnerSuspender.releaseAll()
                    DeviceOwnerSessionExpiryAlarm.cancel(this@BlockingService)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                if (activeSession == null) {
                    deviceOwnerSuspender.releaseAll()
                    DeviceOwnerSessionExpiryAlarm.cancel(this@BlockingService)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                if (activeSession.endTime <= System.currentTimeMillis()) {
                    deviceOwnerSuspender.releaseAll()
                    DeviceOwnerSessionExpiryAlarm.cancel(this@BlockingService)
                    sessionRepository.completeSession(activeSession.id)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }
                try {
                    checkForegroundApp(activeSession)
                } catch (error: Exception) {
                    Log.e("BlockingService", "Session enforcement cycle failed; releasing Barrier-owned package suspensions before retry", error)
                    deviceOwnerSuspender.releaseAll()
                    lastDeviceOwnerSessionId = null
                    lastDeviceOwnerReconcileAt = 0L
                }
                if (StoredDataRecoveryReporter.hasCorruption) {
                    Log.e("BlockingService", "Stopping monitoring after a corrupt session value was detected")
                    deviceOwnerSuspender.releaseAll()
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
            deviceOwnerSuspender.releaseAll()
            DeviceOwnerSessionExpiryAlarm.cancel(this)
            sessionRepository.completeSession(activeSession.id)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        if (deviceOwnerSuspender.isDeviceOwner()) {
            if (activeSession.status != SessionStatus.ACTIVE || activeSession.endTime <= now) {
                deviceOwnerSuspender.releaseAll()
                DeviceOwnerSessionExpiryAlarm.cancel(this)
                lastDeviceOwnerSessionId = null
                lastDeviceOwnerReconcileAt = 0L
                dismissAppRestriction()
                return
            }

            // Package enumeration and policy calls are intentionally throttled.
            // A new session is reconciled immediately; installed-app/rule changes
            // are picked up on the next periodic refresh.
            if (lastDeviceOwnerSessionId != activeSession.id) {
                DeviceOwnerSessionExpiryAlarm.schedule(this, activeSession.endTime)
            }
            val needsReconcile = lastDeviceOwnerSessionId != activeSession.id ||
                now - lastDeviceOwnerReconcileAt >= DEVICE_OWNER_RECONCILE_INTERVAL_MS
            if (needsReconcile) {
                val blocklistIds = activeSession.blocklistIds.mapNotNull { it.toLongOrNull() }
                val blocklistPackages = if (blocklistIds.isEmpty()) emptySet() else
                    blocklistRepository.getBlockedPackageNamesForBlocklists(blocklistIds)
                val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val launchablePackages = packageManager.queryIntentActivities(
                    launcherIntent,
                    android.content.pm.PackageManager.MATCH_ALL
                ).mapNotNull { it.activityInfo?.packageName }.toSet()
                val installedPackages = packageManager.getInstalledApplications(0)
                    .filter { it.packageName in launchablePackages }
                    .map { info ->
                        DeviceOwnerSuspensionPlanner.InstalledPackage(
                            packageName = info.packageName,
                            isSystemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        )
                    }
                val financialPackages =
                    FinancialAppPackages.defaultPackages + preferences.financialAppExclusions.first()
                val desiredPackages = DeviceOwnerSuspensionPlanner.plan(
                    session = activeSession,
                    installedPackages = installedPackages,
                    barrierPackageName = packageName,
                    protectedPackages = protectedPackages,
                    financialPackages = financialPackages,
                    blocklistPackages = blocklistPackages,
                    now = now
                )
                when (val result = deviceOwnerSuspender.reconcile(desiredPackages, activeSession.id)) {
                    DeviceOwnerPackageSuspender.Result.NotDeviceOwner ->
                        Log.e("BlockingService", "Device Owner status changed; package suspension is unavailable")
                    is DeviceOwnerPackageSuspender.Result.Applied -> {
                        if (result.failedToSuspend.isNotEmpty() || result.failedToRelease.isNotEmpty()) {
                            Log.w("BlockingService", "Device Owner enforcement partial: desired=${desiredPackages.size}, owned=${result.suspendedByBarrier.size}, suspendFailures=${result.failedToSuspend}, releaseFailures=${result.failedToRelease}")
                        } else {
                            Log.i("BlockingService", "Device Owner enforcement reconciled: desired=${desiredPackages.size}, suspendedByBarrier=${result.suspendedByBarrier.size}")
                        }
                    }
                }
                lastDeviceOwnerSessionId = activeSession.id
                lastDeviceOwnerReconcileAt = now
            }
            dismissAppRestriction()
            return
        }

        if (activeSession.status != SessionStatus.ACTIVE) {
            dismissAppRestriction()
            return
        }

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

        val foregroundApp = getForegroundApp()
        val foregroundPackage = foregroundApp?.packageName
        if (foregroundPackage.isNullOrBlank()) {
            dismissAppRestriction()
            return
        }
        if (foregroundPackage == packageName) {
            // The restriction Activity itself belongs to Barrier. Keep it visible
            // while it is the top activity; dismiss only after another app takes over.
            if (foregroundApp.className != RestrictionActivity::class.java.name) {
                dismissAppRestriction()
            }
            return
        }

        // Financial exclusions are internal safeguards. Never apply Barrier rules
        // to these apps, and remove any app-block screen before the payment app opens.
        val protectedFinancialPackages =
            FinancialAppPackages.defaultPackages + preferences.financialAppExclusions.first()
        if (foregroundPackage in protectedFinancialPackages) {
            dismissAppRestriction()
            return
        }

        val ignored = setOf(
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.settings",
            "com.android.launcher",
            "com.android.launcher3"
        )
        if (foregroundPackage in ignored) {
            dismissAppRestriction()
            return
        }

        val appLabel = runCatching {
            val appInfo = packageManager.getApplicationInfo(foregroundPackage, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(foregroundPackage)

        var blockReason: String? = null

        if (SessionAppRuleEvaluator.shouldBlock(foregroundPackage, activeSession, packageName, protectedPackages)) {
            blockReason = when (activeSession.appFilterMode) {
                AppFilterMode.BLOCK_SELECTED -> "Selected app blocked during session '${activeSession.name}'"
                AppFilterMode.ALLOWLIST_ONLY -> "App is not in the session allowlist '${activeSession.name}'"
                AppFilterMode.NONE -> "App blocked by session rule"
            }
        } else if (
            KnownBrowsers.ALL_KNOWN_BROWSERS.contains(foregroundPackage) &&
            !KnownBrowsers.SUPPORTED_BROWSERS.contains(foregroundPackage)
        ) {
            blockReason = "Unsupported Browser strictly blocked during session"
        } else {
            val blocklistIds = activeSession.blocklistIds.mapNotNull { it.toLongOrNull() }
            if (blocklistIds.isNotEmpty()) {
                val blockedPackages = blocklistRepository.getBlockedPackageNamesForBlocklists(blocklistIds)
                if (foregroundPackage in blockedPackages) {
                    blockReason = "Blocked by session blocklist ('${activeSession.name}')"
                }
            }
        }

        if (blockReason != null) {
            triggerBlock(foregroundPackage, appLabel, blockReason, activeSession.id)
        } else {
            dismissAppRestriction()
        }
    }

    private suspend fun triggerBlock(pkg: String, label: String, reason: String, sessionId: Long) {
        val isNewBlockedApp = lastBlockedPkg != pkg
        lastBlockedPkg = pkg
        lastBlockedTimestamp = System.currentTimeMillis()

        if (isNewBlockedApp) {
            runCatching {
                statsDao.insertBlockedAttempt(
                    BlockedAttempt(
                        sessionId = sessionId,
                        type = AttemptType.APP,
                        packageNameOrDomain = pkg,
                        displayName = label
                    )
                )
            }.onFailure { Log.e("BlockingService", "Could not save blocked app attempt", it) }
        }

        val displayed = withContext(Dispatchers.Main.immediate) {
            appBlockOverlay.show(label, reason, pkg)
        }
        if (!displayed) {
            val now = System.currentTimeMillis()
            if (now - lastOverlayPermissionWarningAt >= 60_000L) {
                lastOverlayPermissionWarningAt = now
                Log.e(
                    "BlockingService",
                    "Cannot enforce app block for $pkg: Display over other apps permission is missing or overlay was rejected"
                )
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    buildNotification("App blocking needs Display over other apps permission")
                )
            }
        }
    }

    private fun dismissAppRestriction() {
        lastBlockedPkg = null
        lastBlockedTimestamp = 0L
        mainHandler.post { appBlockOverlay.dismiss() }
    }

    private fun getForegroundApp(): ForegroundApp? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val endTime = System.currentTimeMillis()
        // Seed state once from recent history, then query a small overlapping window.
        // Keeping the last foreground transition avoids losing the active app when
        // its resume event ages out of a short rolling query window.
        val startTime = if (lastUsageQueryTimestamp == 0L) {
            endTime - 24L * 60L * 60L * 1000L
        } else {
            maxOf(endTime - 24L * 60L * 60L * 1000L, lastUsageQueryTimestamp - 10_000L)
        }

        return try {
            val events = usm.queryEvents(startTime, endTime) ?: return lastKnownForegroundPackage?.let { ForegroundApp(it, lastKnownForegroundClassName) }
            val event = UsageEvents.Event()

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.timeStamp >= lastForegroundEventTimestamp) {
                    when {
                        ForegroundUsageEventResolver.isForegroundTransition(event.eventType, Build.VERSION.SDK_INT) -> {
                            lastForegroundEventTimestamp = event.timeStamp
                            lastKnownForegroundPackage = event.packageName
                            lastKnownForegroundClassName = event.className
                            Log.d(
                                "BlockingService",
                                "UsageStats RESUMED package=${event.packageName} activity=${event.className} at=${event.timeStamp}"
                            )
                        }
                        ForegroundUsageEventResolver.isBackgroundTransition(event.eventType, Build.VERSION.SDK_INT) &&
                            ForegroundUsageEventResolver.shouldClearForeground(
                                currentPackage = lastKnownForegroundPackage,
                                currentClassName = lastKnownForegroundClassName,
                                eventPackage = event.packageName,
                                eventClassName = event.className
                            ) -> {
                            lastForegroundEventTimestamp = event.timeStamp
                            Log.d(
                                "BlockingService",
                                "UsageStats PAUSED current foreground package=${event.packageName} activity=${event.className}"
                            )
                            lastKnownForegroundPackage = null
                            lastKnownForegroundClassName = null
                        }
                    }
                }
            }
            lastUsageQueryTimestamp = endTime
            lastKnownForegroundPackage?.let { ForegroundApp(it, lastKnownForegroundClassName) }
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
        deviceOwnerSuspender.releaseAll()
        DeviceOwnerSessionExpiryAlarm.cancel(this)
        lastDeviceOwnerSessionId = null
        lastDeviceOwnerReconcileAt = 0L
        dismissAppRestriction()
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
        deviceOwnerSuspender.releaseAll()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
