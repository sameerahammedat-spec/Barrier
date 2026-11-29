package com.rushgames.barrier.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.rushgames.barrier.data.dao.StatsDao
import com.rushgames.barrier.data.datastore.BarrierPreferences
import com.rushgames.barrier.data.model.AttemptType
import com.rushgames.barrier.data.model.BlockedAttempt
import com.rushgames.barrier.data.model.Session
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.model.StoredDataRecoveryReporter
import com.rushgames.barrier.data.model.WebsiteFilterMode
import com.rushgames.barrier.data.repository.BlocklistRepository
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.filter.AdultContentFilter
import com.rushgames.barrier.filter.WebsiteDomainMatcher
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.inject.Inject

/**
 * DNS-only local VPN layer.
 *
 * Only DNS packets addressed to Barrier's private DNS endpoint are routed into the TUN
 * interface. Other device traffic is not routed through this service. This avoids the
 * dangerous "capture all traffic but do not forward it" failure mode.
 *
 * Current transport support is IPv4/UDP DNS. DNS-over-TCP, IPv6 DNS transports, DoH/DoT,
 * already-cached browser connections and fragmented DNS packets are not intercepted yet.
 * Browser Accessibility enforcement remains enabled as the complementary fast path.
 */
@AndroidEntryPoint
class BarrierVpnService : VpnService() {

    companion object {
        const val ACTION_START_VPN = "com.rushgames.barrier.action.START_VPN"
        const val ACTION_STOP_VPN = "com.rushgames.barrier.action.STOP_VPN"
        private const val TAG = "BarrierVPN"
        private const val CHANNEL_ID = "barrier_dns_filter"
        private const val NOTIFICATION_ID = 1101
        private const val TUN_ADDRESS = "10.111.0.2"
        private const val DNS_ADDRESS = "10.111.0.1"
        private const val RULE_CACHE_MS = 1_000L
        private const val DNS_TIMEOUT_MS = 1_000
        private const val MAX_PACKET_SIZE = 32_767
        private val UPSTREAM_DNS = listOf("1.1.1.1", "8.8.8.8")
    }

    @Inject lateinit var sessionRepository: SessionRepository
    @Inject lateinit var blocklistRepository: BlocklistRepository
    @Inject lateinit var preferences: BarrierPreferences
    @Inject lateinit var statsDao: StatsDao

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var tunnel: ParcelFileDescriptor? = null
    private var tunnelJob: Job? = null
    private var watchdogJob: Job? = null
    @Volatile private var cachedRules: RuleSnapshot? = null
    private val connectivityManager by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (tunnel != null) runCatching { setUnderlyingNetworks(arrayOf(network)) }
        }

        override fun onLost(network: Network) {
            // Let Android select the replacement default network during Wi-Fi/mobile handover.
            if (tunnel != null) runCatching { setUnderlyingNetworks(null) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { Log.w(TAG, "Could not observe network handovers", it) }
    }

    private data class RuleSnapshot(
        val session: Session?,
        val globalAdultProtection: Boolean,
        val blockedDomains: List<String>,
        val loadedAt: Long
    ) {
        val hasWebsiteRules: Boolean
            get() = globalAdultProtection || session?.let {
                it.blockAdultContent ||
                    it.websiteFilterMode == WebsiteFilterMode.ADULT_PROTECTION ||
                    it.blockedWebsites.isNotEmpty() ||
                    it.allowedWebsites.isNotEmpty() ||
                    blockedDomains.isNotEmpty()
            } == true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_VPN -> {
                stopTunnel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START_VPN, null -> {
                createNotificationChannel()
                startForeground(NOTIFICATION_ID, buildNotification("Filtering DNS for the active focus session"))
                startTunnelIfNeeded()
                return START_STICKY
            }
            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private fun startTunnelIfNeeded() {
        if (tunnelJob?.isActive == true) return
        tunnelJob = serviceScope.launch {
            try {
                val initialRules = loadRules(force = true)
                if (!initialRules.hasWebsiteRules) {
                    Log.i(TAG, "No active website rules; VPN DNS filter is not needed")
                    stopSelf()
                    return@launch
                }

                val descriptor = Builder()
                    .setSession("Barrier Website DNS Filter")
                    .setMtu(1500)
                    .addAddress(InetAddress.getByName(TUN_ADDRESS), 32)
                    .addDnsServer(InetAddress.getByName(DNS_ADDRESS))
                    .addRoute(InetAddress.getByName(DNS_ADDRESS), 32)
                    .establish()

                if (descriptor == null) {
                    Log.e(TAG, "Android did not establish the VPN interface")
                    stopSelf()
                    return@launch
                }

                tunnel = descriptor
                connectivityManager.activeNetwork?.let { setUnderlyingNetworks(arrayOf(it)) }
                Log.i(TAG, "DNS-only VPN established; only the private DNS endpoint is routed")

                watchdogJob?.cancel()
                watchdogJob = serviceScope.launch {
                    while (isActive) {
                        delay(2_000)
                        val rules = loadRules(force = true)
                        if (!rules.hasWebsiteRules) {
                            Log.i(TAG, "No active website rules remain; stopping DNS VPN")
                            stopSelf()
                            break
                        }
                    }
                }

                val input = FileInputStream(descriptor.fileDescriptor)
                val output = FileOutputStream(descriptor.fileDescriptor)
                val packetBuffer = ByteArray(MAX_PACKET_SIZE)
                val outputMutex = Mutex()
                val inFlightQueries = Semaphore(16)
                while (isActive && tunnel === descriptor) {
                    val count = input.read(packetBuffer)
                    if (count <= 0) continue
                    val query = DnsPacketCodec.parseIpv4UdpDnsQuery(packetBuffer, count) ?: continue

                    // Forward independent DNS lookups concurrently; serialize only TUN writes.
                    serviceScope.launch {
                        inFlightQueries.withPermit {
                            val response = try {
                                processDnsQuery(query)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Log.w(TAG, "DNS query processing failed", error)
                                null
                            } ?: return@withPermit
                            outputMutex.withLock {
                                if (tunnel === descriptor) {
                                    runCatching {
                                        output.write(response)
                                        output.flush()
                                    }.onFailure { Log.w(TAG, "Could not write DNS response to TUN", it) }
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "DNS VPN stopped after a packet or tunnel error", error)
            } finally {
                stopTunnel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private suspend fun processDnsQuery(query: DnsPacketCodec.Query): ByteArray? {
        val domain = WebsiteDomainMatcher.normalizeDomain(query.domain) ?: return null
        val rules = loadRules()
        val session = rules.session
        val blockedByList = session != null &&
            (session.websiteFilterMode == WebsiteFilterMode.BLOCKLIST ||
                session.websiteFilterMode == WebsiteFilterMode.COMBINED) &&
            WebsiteDomainMatcher.matchesAny(domain, rules.blockedDomains)
        val blockedByAllowlist = session != null &&
            (session.websiteFilterMode == WebsiteFilterMode.ALLOWLIST_ONLY ||
                session.websiteFilterMode == WebsiteFilterMode.COMBINED) &&
            session.allowedWebsites.isNotEmpty() &&
            !WebsiteDomainMatcher.matchesAny(domain, session.allowedWebsites)
        val adultResult = if (rules.globalAdultProtection || session?.let {
                it.blockAdultContent || it.websiteFilterMode == WebsiteFilterMode.ADULT_PROTECTION
            } == true
        ) AdultContentFilter.evaluateUrlOrDomainFast(domain) else null

        val adultBlocked = adultResult?.isAdult == true
        if (blockedByList || blockedByAllowlist || adultBlocked) {
            val reason = when {
                blockedByList -> "Blocked by session website list"
                blockedByAllowlist -> "Not present in session website allowlist"
                else -> "Adult domain filter: ${adultResult?.reason.orEmpty()}"
            }
            Log.w(TAG, "DNS blocked host=$domain reason=$reason")
            runCatching {
                statsDao.insertBlockedAttempt(
                    BlockedAttempt(
                        sessionId = session?.id,
                        type = AttemptType.WEBSITE,
                        packageNameOrDomain = domain,
                        displayName = domain
                    )
                )
            }.onFailure { Log.e(TAG, "Could not save DNS block event", it) }
            return DnsPacketCodec.buildNxDomainResponse(query)
        }

        val upstreamResponse = forwardDns(query.dnsPayload)
        if (upstreamResponse == null) {
            // Fail open: remove the VPN route so Android can return to its normal DNS path
            // rather than leaving device-wide name resolution trapped behind a dead proxy.
            Log.e(TAG, "All upstream DNS resolvers failed; disabling the local DNS VPN")
            stopSelf()
            return null
        }
        return DnsPacketCodec.buildForwardedResponse(query, upstreamResponse)
    }

    private suspend fun loadRules(force: Boolean = false): RuleSnapshot {
        val now = System.currentTimeMillis()
        val cached = cachedRules
        if (!force && cached != null && now - cached.loadedAt < RULE_CACHE_MS) return cached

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
            blocklistRepository.getBlockedWebsiteDomainsForBlocklists(
                session!!.blocklistIds.mapNotNull(String::toLongOrNull)
            )
        } else emptyList()
        val blockedDomains = if (session != null && shouldLoadBlocklist) {
            (session.blockedWebsites + reusableDomains).distinct()
        } else emptyList()

        return RuleSnapshot(session, globalAdult, blockedDomains, now).also { cachedRules = it }
    }

    private fun forwardDns(payload: ByteArray): ByteArray? {
        for (upstream in UPSTREAM_DNS) {
            runCatching {
                DatagramSocket().use { socket ->
                    if (!protect(socket)) error("Could not protect DNS socket from VPN routing")
                    socket.soTimeout = DNS_TIMEOUT_MS
                    val address = InetAddress.getByName(upstream)
                    socket.connect(address, 53)
                    socket.send(DatagramPacket(payload, payload.size))
                    val responseBuffer = ByteArray(4_096)
                    val responsePacket = DatagramPacket(responseBuffer, responseBuffer.size)
                    socket.receive(responsePacket)
                    val response = responsePacket.data.copyOfRange(
                        responsePacket.offset,
                        responsePacket.offset + responsePacket.length
                    )
                    if (response.size < 12 ||
                        response[0] != payload[0] || response[1] != payload[1] ||
                        (response[2].toInt() and 0x80) == 0
                    ) error("Upstream DNS returned an invalid response")
                    response
                }
            }.onSuccess { return it }
                .onFailure { Log.w(TAG, "Upstream DNS $upstream failed", it) }
        }
        return null
    }

    private fun stopTunnel() {
        watchdogJob?.cancel()
        watchdogJob = null
        tunnelJob?.cancel()
        tunnelJob = null
        runCatching { tunnel?.close() }
        tunnel = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Barrier Website Protection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Local DNS filtering while a Barrier focus session is active"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Barrier Website Protection")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setSilent(true)
            .build()

    override fun onRevoke() {
        Log.w(TAG, "Android revoked VPN consent")
        stopTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
        stopTunnel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
