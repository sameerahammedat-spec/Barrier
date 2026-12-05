package com.rushgames.barrier.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.rushgames.barrier.data.dao.StatsDao
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.AppFilterMode
import com.rushgames.barrier.data.model.AttemptType
import com.rushgames.barrier.data.model.BlockedAttempt
import com.rushgames.barrier.data.model.KnownBrowsers
import com.rushgames.barrier.data.model.SessionAppRuleEvaluator
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.model.StoredDataRecoveryReporter
import com.rushgames.barrier.data.model.WebsiteFilterMode
import com.rushgames.barrier.data.repository.BlocklistRepository
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.filter.AdultContentFilter
import com.rushgames.barrier.filter.BrowserUrlExtractor
import com.rushgames.barrier.filter.Level1UrlFilter
import com.rushgames.barrier.filter.Level3ContentAnalyzer
import com.rushgames.barrier.filter.WebsiteDomainMatcher
import com.rushgames.barrier.ui.screens.restriction.RestrictionActivity
import com.rushgames.barrier.util.FinancialAppPackages
import com.rushgames.barrier.util.ProtectedAppPackages
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BarrierAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "BarrierAccessibility"
        private const val RULE_CACHE_MS = 750L
        private const val URL_DEBOUNCE_MS = 350L
        private const val CONTENT_EVENT_THROTTLE_MS = 100L
        private const val MAX_NODE_COUNT = 350
        private const val MAX_PAGE_TEXT_CHARS = 12_000
        private const val BLOCK_REPROMPT_MS = 1_500L
        private const val PAYMENT_PAUSE_CHANNEL_ID = "barrier_payment_safety"
        private const val PAYMENT_PAUSE_NOTIFICATION_ID = 1002
        private const val APP_BLOCK_REPROMPT_MS = 1_500L

        private val mutableConnectionStatus = MutableStateFlow(false)
        val connectionStatus: StateFlow<Boolean> = mutableConnectionStatus.asStateFlow()
    }

    @Inject lateinit var sessionRepository: SessionRepository
    @Inject lateinit var blocklistRepository: BlocklistRepository
    @Inject lateinit var preferences: BarrierPreferences
    @Inject lateinit var statsDao: StatsDao

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inspections = Channel<BrowserSnapshot>(Channel.CONFLATED)
    private var inspectionJob: Job? = null
    private var cachedRules: RuleSnapshot? = null
    private var lastInspectedKey: String? = null
    private var lastInspectedAt = 0L
    private var lastContentCaptureAt = 0L
    private var lastBlockedKey: String? = null
    private var lastBlockedAt = 0L
    private var lastBlockedAppPackage: String? = null
    private var lastBlockedAppAt = 0L
    private val appEventSequence = AtomicLong(0L)
    private val appInspectionMutex = Mutex()

    @Volatile
    private var financialAppExclusions: Set<String> = emptySet()

    private val protectedAppPackages: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        ProtectedAppPackages.resolve(this)
    }

    private data class BrowserSnapshot(
        val packageName: String,
        val url: String,
        val pageText: String
    )

    private data class RuleSnapshot(
        val session: Session?,
        val globalAdultProtection: Boolean,
        val blockedDomains: List<String>,
        val blockedPackages: List<String>,
        val loadedAt: Long
    )

    override fun onServiceConnected() {
        super.onServiceConnected()

        /*
         * App enforcement requires foreground window-state events from apps.
         * Website tree inspection remains limited to supported browsers below:
         * rootInActiveWindow is never requested for non-browser packages.
         *
         * Financial apps are observed only at package-transition level so Barrier
         * can request disableSelf(). This is NOT a concealment mechanism: banking
         * apps can still see Barrier in Android's system-wide enabled-service list.
         */
        val scopedInfo = serviceInfo
        scopedInfo.eventTypes =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        scopedInfo.packageNames = null
        scopedInfo.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        scopedInfo.notificationTimeout = 50
        setServiceInfo(scopedInfo)

        serviceScope.launch {
            preferences.financialAppExclusions.collect { exclusions ->
                financialAppExclusions = exclusions.toSet()
            }
        }

        inspectionJob?.cancel()
        inspectionJob = serviceScope.launch {
            for (snapshot in inspections) {
                if (!isActive) break
                runCatching { inspectSnapshot(snapshot) }
                    .onFailure { Log.e(TAG, "Website inspection failed safely", it) }
            }
        }
        mutableConnectionStatus.value = true
        Log.i(
            TAG,
            "Accessibility app enforcement and supported-browser website enforcement connected"
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        val eventType = event.eventType

        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) return

        // Never inspect or block configured financial apps. A foreground transition
        // asks Android to disable this service. A bank may nevertheless have detected
        // the enabled service before this callback arrives.
        if (packageName in (FinancialAppPackages.defaultPackages + financialAppExclusions)) {
            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                pauseForFinancialApp(packageName)
            }
            return
        }

        // App rules use package-level window transitions only. No app window content
        // or AccessibilityNodeInfo is requested for non-browser packages.
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            packageName != this.packageName
        ) {
            val sequence = appEventSequence.incrementAndGet()
            serviceScope.launch {
                runCatching { inspectAppPackage(packageName, sequence) }
                    .onFailure { Log.e(TAG, "App rule inspection failed safely", it) }
            }
        }

        // Only supported browsers are allowed to reach the window-tree extraction path.
        if (packageName !in KnownBrowsers.SUPPORTED_BROWSERS) return

        if (
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            val now = System.currentTimeMillis()
            if (now - lastContentCaptureAt < CONTENT_EVENT_THROTTLE_MS) return
            lastContentCaptureAt = now
        }

        if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && event.isPassword) return

        val root = rootInActiveWindow ?: return
        if (!BrowserEventIsolation.shouldInspectRoot(
                packageName,
                root.packageName?.toString(),
                KnownBrowsers.SUPPORTED_BROWSERS.toSet()
            )
        ) {
            root.recycle()
            return
        }
        val snapshot = try {
            runCatching { captureBrowserSnapshot(packageName, root, event) }
                .onFailure { Log.w(TAG, "Could not inspect browser accessibility tree", it) }
                .getOrNull()
        } finally {
            root.recycle()
        } ?: return

        inspections.trySend(snapshot)
    }

    private suspend fun inspectAppPackage(packageName: String, sequence: Long) {
        appInspectionMutex.withLock {
            if (sequence != appEventSequence.get()) return

            val now = System.currentTimeMillis()
            val rules = loadRuleSnapshot(now)
            if (sequence != appEventSequence.get()) return

            val session = rules.session
            if (session == null) {
                dismissAppRestriction()
                return
            }

            val protectedPackages =
                protectedAppPackages + FinancialAppPackages.defaultPackages + financialAppExclusions
            if (SessionAppRuleEvaluator.isProtectedPackage(
                    packageName,
                    this.packageName,
                    protectedPackages
                )
            ) {
                dismissAppRestriction()
                return
            }

            val unsupportedBrowser = packageName in KnownBrowsers.ALL_KNOWN_BROWSERS &&
                packageName !in KnownBrowsers.SUPPORTED_BROWSERS
            val blockedBySessionRule = SessionAppRuleEvaluator.shouldBlock(
                packageName,
                session,
                this.packageName,
                protectedPackages
            )
            val blockedByList = packageName in rules.blockedPackages

            val reason = when {
                unsupportedBrowser ->
                    "Unsupported browser blocked during session '${session.name}'"
                blockedBySessionRule -> when (session.appFilterMode) {
                    AppFilterMode.BLOCK_SELECTED ->
                        "Selected app blocked during session '${session.name}'"
                    AppFilterMode.ALLOWLIST_ONLY ->
                        "App is not in the session allowlist '${session.name}'"
                    AppFilterMode.NONE -> "App blocked by session rule"
                }
                blockedByList -> "Blocked by session app blocklist ('${session.name}')"
                else -> null
            }

            if (reason == null) {
                dismissAppRestriction()
                return
            }

            if (lastBlockedAppPackage == packageName &&
                now - lastBlockedAppAt < APP_BLOCK_REPROMPT_MS
            ) return

            lastBlockedAppPackage = packageName
            lastBlockedAppAt = now
            val label = runCatching {
                val info = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(packageName)

            runCatching {
                statsDao.insertBlockedAttempt(
                    BlockedAttempt(
                        sessionId = session.id,
                        type = AttemptType.APP,
                        packageNameOrDomain = packageName,
                        displayName = label
                    )
                )
            }.onFailure { Log.e(TAG, "Could not record blocked app attempt", it) }

            runCatching {
                RestrictionActivity.start(
                    applicationContext,
                    label,
                    reason,
                    RestrictionActivity.SOURCE_APP
                )
            }.onFailure { Log.e(TAG, "Could not launch app restriction screen", it) }
        }
    }

    private fun dismissAppRestriction() {
        lastBlockedAppPackage = null
        lastBlockedAppAt = 0L
        RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_APP)
    }

    private fun pauseForFinancialApp(packageName: String) {
        Log.i(TAG, "Pausing optional browser Accessibility service after financial app foreground event")
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    PAYMENT_PAUSE_CHANNEL_ID,
                    "Payment safety",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Explains when Barrier pauses its optional browser service for payment compatibility"
                }
            )
        }

        val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val settingsPendingIntent = PendingIntent.getActivity(
            this,
            PAYMENT_PAUSE_NOTIFICATION_ID,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, PAYMENT_PAUSE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Barrier Browser Filter paused")
            .setContentText("A payment or banking app was opened. Re-enable Browser Filter after you finish.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Barrier has disabled its Accessibility service after detecting a configured payment or banking app. " +
                        "App blocking falls back to Usage Access while that monitor is active. " +
                        "Re-enable Barrier Accessibility manually after payment if you want app and website enforcement."
                )
            )
            .setContentIntent(settingsPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_manage,
                "Accessibility settings",
                settingsPendingIntent
            )
            .setAutoCancel(true)
            .build()
        manager.notify(PAYMENT_PAUSE_NOTIFICATION_ID, notification)

        // Android does not provide a supported API for an app to re-enable its own
        // Accessibility service. The user must turn it on again in system settings.
        disableSelf()
    }

    private fun captureBrowserSnapshot(
        packageName: String,
        root: AccessibilityNodeInfo?,
        event: AccessibilityEvent
    ): BrowserSnapshot? {
        if (root?.packageName?.toString() != packageName) return null

        val addressBarCandidates = mutableListOf<String>()
        val fallbackCandidates = mutableListOf<String>()
        val pageText = StringBuilder()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        if (root != null) queue.add(root)
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < MAX_NODE_COUNT) {
                val node = queue.removeFirst()
                visited++
                try {
                    // Password nodes are never read, even in a supported browser.
                    if (node.isPassword) continue

                    val viewId = runCatching { node.viewIdResourceName }.getOrNull()
                    val isAddressBar = BrowserUrlExtractor.isAddressBarViewId(viewId) ||
                        node.className?.toString()?.contains("EditText", ignoreCase = true) == true
                    val text = node.text?.toString()?.trim().orEmpty()
                    val description = node.contentDescription?.toString()?.trim().orEmpty()
                    val hint = if (android.os.Build.VERSION.SDK_INT >= 26) {
                        node.hintText?.toString()?.trim().orEmpty()
                    } else ""

                    if (text.isNotEmpty()) {
                        if (pageText.length < MAX_PAGE_TEXT_CHARS) {
                            pageText.append(text.take(MAX_PAGE_TEXT_CHARS - pageText.length)).append(' ')
                        }
                        (if (isAddressBar) addressBarCandidates else fallbackCandidates).add(text)
                    }
                    if (description.isNotEmpty()) {
                        (if (isAddressBar) addressBarCandidates else fallbackCandidates).add(description)
                    }
                    if (hint.isNotEmpty() && isAddressBar) addressBarCandidates.add(hint)

                    for (index in 0 until node.childCount) {
                        val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
                        queue.add(child)
                    }
                } finally {
                    if (node !== root) node.recycle()
                }
            }
        } finally {
            // Also release nodes still queued when traversal exits early or throws.
            while (queue.isNotEmpty()) {
                runCatching { queue.removeFirst().recycle() }
            }
        }

        val url = BrowserUrlExtractor.selectBestCandidate(addressBarCandidates, fallbackCandidates)
            ?: return null
        return BrowserSnapshot(packageName, url, pageText.toString())
    }

    private suspend fun inspectSnapshot(snapshot: BrowserSnapshot) {
        val now = System.currentTimeMillis()
        val snapshotKey = "${snapshot.packageName}|${snapshot.url}"
        if (snapshotKey == lastInspectedKey && now - lastInspectedAt < URL_DEBOUNCE_MS) return
        lastInspectedKey = snapshotKey
        lastInspectedAt = now

        val rules = loadRuleSnapshot(now)
        val session = rules.session
        if (session == null && !rules.globalAdultProtection) {
            RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_WEBSITE)
            return
        }

        val domain = Level1UrlFilter.extractDomain(snapshot.url)
        if (domain.isBlank()) {
            RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_WEBSITE)
            return
        }
        val blockKey = "${snapshot.packageName}|$domain"

        // Check explicit domain rules first: this is the fastest and most deterministic path.
        if (session != null) {
            val blocksByDomain = session.websiteFilterMode == WebsiteFilterMode.BLOCKLIST ||
                session.websiteFilterMode == WebsiteFilterMode.COMBINED
            if (blocksByDomain && WebsiteDomainMatcher.matchesAny(domain, rules.blockedDomains)) {
                blockWebsite(domain, "Blocked Website List ('${session.name}')", session.id, snapshot.packageName)
                return
            }

            val allowlistMode = session.websiteFilterMode == WebsiteFilterMode.ALLOWLIST_ONLY ||
                session.websiteFilterMode == WebsiteFilterMode.COMBINED
            if (allowlistMode && session.allowedWebsites.isNotEmpty() &&
                !WebsiteDomainMatcher.matchesAny(domain, session.allowedWebsites)
            ) {
                blockWebsite(domain, "Website Allowlist Mode ('${session.name}')", session.id, snapshot.packageName)
                return
            }
        }

        val sessionAdultProtection = session?.let {
            it.blockAdultContent || it.websiteFilterMode == WebsiteFilterMode.ADULT_PROTECTION
        } == true
        if (rules.globalAdultProtection || sessionAdultProtection) {
            val fastResult = AdultContentFilter.evaluateUrlOrDomainFast(snapshot.url)
            val pageResult = if (!fastResult.isAdult && snapshot.pageText.isNotBlank()) {
                Level3ContentAnalyzer.analyzeContent(
                    Level3ContentAnalyzer.ExtractedWebPageContent(
                        url = snapshot.url,
                        bodyText = snapshot.pageText
                    )
                )
            } else null

            if (fastResult.isAdult || pageResult?.isAdultContent == true) {
                val reason = if (fastResult.isAdult) {
                    "Adult URL filter: ${fastResult.reason}"
                } else {
                    "Adult page-content filter: ${pageResult?.reason.orEmpty()}"
                }
                blockWebsite(domain, reason, session?.id, snapshot.packageName)
                return
            }
        }

        if (lastBlockedKey == blockKey) lastBlockedKey = null
        RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_WEBSITE)
    }

    private suspend fun loadRuleSnapshot(now: Long): RuleSnapshot {
        val cached = cachedRules
        if (cached != null && now - cached.loadedAt < RULE_CACHE_MS) return cached

        var session = sessionRepository.getActiveSessionOnce()
        if (preferences.storageRecoveryNotice.first() != null || StoredDataRecoveryReporter.hasCorruption) {
            session = null
        }
        if (session != null && session.status == SessionStatus.ACTIVE && now >= session.endTime) {
            sessionRepository.completeSession(session.id)
            session = null
        }
        if (session?.status != SessionStatus.ACTIVE) session = null

        val globalAdult = preferences.adultProtection.first()
        val shouldLoadBlocklist = session != null &&
            (session.websiteFilterMode == WebsiteFilterMode.BLOCKLIST ||
                session.websiteFilterMode == WebsiteFilterMode.COMBINED)
        val reusableDomains = if (shouldLoadBlocklist) {
            val ids = session!!.blocklistIds.mapNotNull(String::toLongOrNull)
            blocklistRepository.getBlockedWebsiteDomainsForBlocklists(ids)
        } else emptyList()

        val blockedDomains = if (session != null && shouldLoadBlocklist) {
            (session.blockedWebsites + reusableDomains).distinct()
        } else emptyList()

        val blocklistIds = session?.blocklistIds?.mapNotNull(String::toLongOrNull).orEmpty()
        val blockedPackages = if (session != null && blocklistIds.isNotEmpty()) {
            blocklistRepository.getBlockedPackageNamesForBlocklists(blocklistIds).distinct()
        } else emptyList()

        return RuleSnapshot(
            session = session,
            globalAdultProtection = globalAdult,
            blockedDomains = blockedDomains,
            blockedPackages = blockedPackages,
            loadedAt = now
        ).also { cachedRules = it }
    }

    private suspend fun blockWebsite(domain: String, reason: String, sessionId: Long?, browserPackage: String) {
        val blockKey = "$browserPackage|$domain"
        val now = System.currentTimeMillis()
        if (lastBlockedKey == blockKey && now - lastBlockedAt < BLOCK_REPROMPT_MS) return
        lastBlockedKey = blockKey
        lastBlockedAt = now
        Log.w(TAG, "Blocking website host=$domain browser=$browserPackage reason=$reason")

        runCatching {
            statsDao.insertBlockedAttempt(
                BlockedAttempt(
                    sessionId = sessionId,
                    type = AttemptType.WEBSITE,
                    packageNameOrDomain = domain,
                    displayName = domain
                )
            )
        }.onFailure { Log.e(TAG, "Could not save blocked website attempt", it) }

        runCatching {
            RestrictionActivity.start(
                applicationContext,
                "Website ($domain)",
                reason,
                RestrictionActivity.SOURCE_WEBSITE
            )
        }.onFailure { Log.e(TAG, "Could not launch website restriction screen", it) }
    }

    override fun onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        mutableConnectionStatus.value = false
        RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_WEBSITE)
        dismissAppRestriction()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mutableConnectionStatus.value = false
        inspectionJob?.cancel()
        inspections.close()
        serviceScope.cancel()
        RestrictionActivity.dismiss(applicationContext, RestrictionActivity.SOURCE_WEBSITE)
        dismissAppRestriction()
        super.onDestroy()
    }
}
