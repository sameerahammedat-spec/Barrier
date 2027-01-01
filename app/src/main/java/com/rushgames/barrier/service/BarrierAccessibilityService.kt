package com.rushgames.barrier.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.rushgames.barrier.data.dao.StatsDao
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.AttemptType
import com.rushgames.barrier.data.model.BlockedAttempt
import com.rushgames.barrier.data.model.KnownBrowsers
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
import com.rushgames.barrier.util.PermissionManager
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
import kotlinx.coroutines.flow.first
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

        private val mutableConnectionStatus = MutableStateFlow(false)
        val connectionStatus: StateFlow<Boolean> = mutableConnectionStatus.asStateFlow()

        @Volatile
        private var connectedInstance: BarrierAccessibilityService? = null

        /**
         * UsageStats monitoring runs in a foreground service, which is not by itself
         * a reliable Android background-activity-launch exemption. Delegate app
         * restriction presentation to this system-bound AccessibilityService.
         * Its event package scope remains restricted to supported browsers.
         */
        fun requestAppRestriction(appName: String, reason: String): Boolean {
            val service = connectedInstance ?: return false
            service.presentRestriction(appName, reason)
            return true
        }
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
    private var lastCaptureDiagnosticAt = 0L

    private data class BrowserSnapshot(
        val packageName: String,
        val url: String,
        val pageText: String
    )

    private data class RuleSnapshot(
        val session: Session?,
        val globalAdultProtection: Boolean,
        val blockedDomains: List<String>,
        val loadedAt: Long
    )

    override fun onServiceConnected() {
        super.onServiceConnected()

        // Keep Accessibility scoped to browser website checks only.
        val scopedInfo = serviceInfo
        // Include address-bar text changes so URL rules can be evaluated as soon as
        // a supported browser exposes the destination, not only after page content changes.
        scopedInfo.eventTypes =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        scopedInfo.packageNames = KnownBrowsers.SUPPORTED_BROWSERS.toTypedArray()
        // The browser URL extractor needs resource IDs; do not inherit broader flags.
        scopedInfo.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        scopedInfo.notificationTimeout = 100
        setServiceInfo(scopedInfo)

        // A service reconnect must start with fresh rules and fresh browser-event state.
        cachedRules = null
        lastInspectedKey = null
        lastInspectedAt = 0L
        lastBlockedKey = null
        lastBlockedAt = 0L
        lastContentCaptureAt = 0L

        inspectionJob?.cancel()
        inspectionJob = serviceScope.launch {
            for (snapshot in inspections) {
                if (!isActive) break
                runCatching { inspectSnapshot(snapshot) }
                    .onFailure { Log.e(TAG, "Website inspection failed safely", it) }
            }
        }
        connectedInstance = this
        mutableConnectionStatus.value = true
        Log.i(TAG, "Accessibility enforcement connected; refreshing active-session monitor")

        // Force Stop terminates app-owned services. When Accessibility is bound again
        // after the user re-enables it, restore the foreground app monitor as well.
        serviceScope.launch {
            val activeSession = runCatching { sessionRepository.getActiveSessionOnce() }
                .onFailure { Log.e(TAG, "Could not read active session during Accessibility recovery", it) }
                .getOrNull()
            if (activeSession?.status == SessionStatus.ACTIVE &&
                activeSession.endTime > System.currentTimeMillis() &&
                PermissionManager.hasUsageStatsPermission(this@BarrierAccessibilityService)
            ) {
                runCatching {
                    val monitorIntent = Intent(this@BarrierAccessibilityService, BlockingService::class.java)
                        .setAction(BlockingService.ACTION_START)
                    startForegroundService(monitorIntent)
                }.onFailure {
                    Log.e(TAG, "Could not restart app enforcement after Accessibility reconnect", it)
                }
            } else {
                Log.i(TAG, "No unexpired active session with Usage Access; monitor recovery not required")
            }
        }

        Log.i(TAG, "Browser URL enforcement connected for ${KnownBrowsers.SUPPORTED_BROWSERS.size} supported browsers")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // First operation after the null check: reject every non-browser package.
        // Do not inspect event type, password state, text, source, or window nodes
        // for banking, payment, or any other non-browser application.
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in KnownBrowsers.SUPPORTED_BROWSERS) return

        val eventType = event.eventType
        val supportedEvent =
            eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        if (!supportedEvent) return

        // Address-bar text changes are the earliest accessibility signal available
        // to this browser-only approach. Do not throttle them behind page-content events.
        if (eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            val now = System.currentTimeMillis()
            if (now - lastContentCaptureAt < CONTENT_EVENT_THROTTLE_MS) return
            lastContentCaptureAt = now
        }

        // Accessibility nodes are read on the service callback thread. Only immutable
        // strings cross to the IO worker, avoiding stale node handles and overlapping scans.
        val root = rootInActiveWindow ?: run {
            logCaptureDiagnostic("No active browser accessibility window for package=$packageName")
            return
        }
        // Window switches can race event delivery. Reject a root from any package other
        // than the supported browser that emitted this event (including financial apps).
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
            runCatching { captureBrowserSnapshot(packageName, root) }
                .onFailure { Log.w(TAG, "Could not inspect browser accessibility tree", it) }
                .getOrNull()
        } finally {
            root.recycle()
        } ?: run {
            logCaptureDiagnostic("Could not extract a usable address-bar URL from browser=$packageName")
            return
        }

        inspections.trySend(snapshot)
    }

    private fun captureBrowserSnapshot(
        packageName: String,
        root: AccessibilityNodeInfo?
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
                    val hint = node.hintText?.toString()?.trim().orEmpty()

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
            Log.d(TAG, "Browser URL observed but no active website rule is enabled")
            return
        }

        val domain = Level1UrlFilter.extractDomain(snapshot.url)
        if (domain.isBlank()) {
            Log.w(TAG, "URL snapshot did not contain a valid domain")
            return
        }
        Log.i(
            TAG,
            "Website rule evaluation domain=$domain session=${session?.name ?: "none"} mode=${session?.websiteFilterMode ?: "none"} blockedDomains=${rules.blockedDomains.size} allowedDomains=${session?.allowedWebsites?.size ?: 0} adultProtection=${rules.globalAdultProtection || session?.blockAdultContent == true || session?.websiteFilterMode == WebsiteFilterMode.ADULT_PROTECTION}"
        )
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

        return RuleSnapshot(session, globalAdult, blockedDomains, now).also { cachedRules = it }
    }

    private fun presentRestriction(appName: String, reason: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                RestrictionActivity.start(this, appName, reason)
            }.onFailure {
                Log.e(TAG, "Could not present restriction for $appName", it)
            }
        }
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

        presentRestriction("Website ($domain)", reason)
    }

    private fun logCaptureDiagnostic(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastCaptureDiagnosticAt >= 5_000L) {
            lastCaptureDiagnosticAt = now
            Log.w(TAG, message)
        }
    }

    override fun onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (connectedInstance === this) connectedInstance = null
        mutableConnectionStatus.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (connectedInstance === this) connectedInstance = null
        mutableConnectionStatus.value = false
        inspectionJob?.cancel()
        inspections.close()
        serviceScope.cancel()
        super.onDestroy()
    }
}
