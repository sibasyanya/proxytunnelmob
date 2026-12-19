package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.CidrRouteCalculator
import com.example.core.LogFormatter
import com.example.core.ProxyHealthChecker
import com.example.core.SingBoxConfigGenerator
import com.example.data.ProxyRepository
import com.example.data.ProxyTunnelDatabase
import com.example.data.ProxyValidator
import com.example.data.SettingsRepository
import com.example.model.AppLanguage
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.SplitTunnelMode
import com.example.model.TunnelSettings
import com.example.model.TunnelStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ProxyVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startJob: Job? = null
    private var statsJob: Job? = null

    private var tunInterface: ParcelFileDescriptor? = null
    private var singBoxBridge: SingBoxCoreBridge? = null
    private var kotlinTunEngine: KotlinTunEngine? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var screenReceiver: BroadcastReceiver? = null
    private val isScreenInteractive = MutableStateFlow(true)

    private lateinit var cachedOpenIntent: PendingIntent
    private lateinit var cachedStopIntent: PendingIntent

    private var activeProxy: ProxyServer? = null
    private var activeSettings: TunnelSettings? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        cachedOpenIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        cachedStopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ProxyVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive.value = pm?.isInteractive ?: true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel(clearError = true)
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                startJob?.cancel()
                startJob = serviceScope.launch {
                    tearDownEnginesOnly()
                    startTunnelInternal()
                }
                return START_STICKY
            }
            else -> {
                startJob?.cancel()
                startJob = serviceScope.launch {
                    startTunnelInternal()
                }
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        TunnelRuntimeState.appendLog("WARN", "VPN permission revoked by system")
        stopTunnel(clearError = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel(clearError = false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startTunnelInternal() {
        val db = ProxyTunnelDatabase.getInstance(applicationContext)
        val proxyRepo = ProxyRepository(db.proxyServerDao(), db.domainRuleDao())
        val settingsRepo = SettingsRepository(applicationContext)

        val settings = settingsRepo.getSettingsOnce()
        val allProxies = proxyRepo.getAllProxiesOnce()
        val domainRules = proxyRepo.getAllDomainRulesOnce()
        val isRussian = settings.language == AppLanguage.RU

        TunnelRuntimeState.registerSensitivePasswords(
            allProxies.flatMap { listOf(it.password, it.vlessUuid, it.realityPublicKey) }
        )

        val proxy = allProxies.firstOrNull { it.id == settings.activeProxyId } ?: allProxies.firstOrNull()
        if (proxy == null) {
            val msg = if (isRussian) "Не выбран прокси-сервер" else "No proxy server selected"
            TunnelRuntimeState.appendLog("ERROR", msg)
            TunnelRuntimeState.setStatus(TunnelStatus.ERROR, error = msg)
            stopSelf()
            return
        }

        activeProxy = proxy
        activeSettings = settings
        val configHash = TunnelRuntimeState.computeTunnelConfigHash(settings)

        TunnelRuntimeState.setStatus(
            status = TunnelStatus.CONNECTING,
            proxyId = proxy.id,
            configHash = configHash
        )
        startForegroundWithNotification(
            buildNotification(
                title = if (isRussian) "Подключение..." else "Connecting...",
                content = "${proxy.name} (${proxy.endpointLabel})",
                isRussian = isRussian
            )
        )
        requestTileSync()

        TunnelRuntimeState.appendLog(
            "INFO",
            "Connecting to ${proxy.protocol.displayLabel} ${proxy.host}:${proxy.port}"
        )

        // Verify real upstream proxy reachability & authentication before routing traffic
        val precheck = ProxyHealthChecker.testProxy(proxy, isRussian)
        if (!precheck.success) {
            val err = precheck.errorMessage
                ?: if (isRussian) "Ошибка подключения к прокси" else "Proxy connection failed"
            TunnelRuntimeState.appendLog("ERROR", "Proxy handshake failed: $err")
            TunnelRuntimeState.setStatus(TunnelStatus.ERROR, error = err)
            stopForegroundCompat()
            requestTileSync()
            stopSelf()
            return
        }
        precheck.latencyMs?.let { ms ->
            proxyRepo.updateProxyHealth(proxy.id, ms, null)
            TunnelRuntimeState.appendLog("INFO", "Proxy handshake verified ($ms ms)")
        }

        val singBoxJson = SingBoxConfigGenerator.generate(
            proxy = proxy,
            settings = settings,
            domainRules = domainRules,
            redactPasswords = false
        )

        registerNetworkCallback()
        registerScreenStateReceiver()

        val bridge = SingBoxCoreBridge(
            context = applicationContext,
            vpnService = this,
            onOpenTun = {
                val pfd = establishTun(proxy, settings)
                tunInterface = pfd
                pfd?.detachFd() ?: -1
            },
            onLog = { level, msg ->
                TunnelRuntimeState.appendLog(level, msg)
            }
        )

        // For SOCKS5/HTTP with TLS fragmentation enabled, use the built-in TUN engine so
        // inner TLS ClientHello records are split right across the SNI AFTER the SOCKS5/HTTP handshake.
        val preferKotlinForSocksTlsFragment = settings.tlsFragment && proxy.protocol != ProxyProtocol.VLESS

        val startedWithLibbox = if (!preferKotlinForSocksTlsFragment && bridge.isAvailable()) {
            TunnelRuntimeState.appendLog("INFO", "Initializing sing-box v1.12+ native libbox core")
            val ok = bridge.start(singBoxJson)
            if (ok) {
                singBoxBridge = bridge
            }
            ok
        } else {
            false
        }

        if (!startedWithLibbox && proxy.protocol == ProxyProtocol.VLESS) {
            val err = if (isRussian) {
                "Для VLESS Reality требуется нативное ядро sing-box (libbox.aar) из GitHub-сборки"
            } else {
                "VLESS Reality requires the native sing-box core (libbox.aar) from GitHub Releases"
            }
            TunnelRuntimeState.appendLog("ERROR", err)
            TunnelRuntimeState.setStatus(TunnelStatus.ERROR, error = err)
            unregisterNetworkCallback()
            stopForegroundCompat()
            requestTileSync()
            stopSelf()
            return
        }

        val engineLabel = if (startedWithLibbox) {
            "sing-box libbox v1.12+"
        } else {
            val pfd = establishTun(proxy, settings)
            if (pfd == null) {
                val err = if (isRussian) "Не удалось создать TUN-интерфейс" else "Failed to create TUN interface"
                TunnelRuntimeState.appendLog("ERROR", err)
                TunnelRuntimeState.setStatus(TunnelStatus.ERROR, error = err)
                stopForegroundCompat()
                requestTileSync()
                stopSelf()
                return
            }
            tunInterface = pfd
            val engine = KotlinTunEngine(
                vpnService = this,
                tunFd = pfd,
                proxy = proxy,
                settings = settings,
                onLog = { level, msg -> TunnelRuntimeState.appendLog(level, msg) }
            )
            kotlinTunEngine = engine
            engine.start()
            if (settings.tlsFragment) {
                TunnelRuntimeState.appendLog(
                    "INFO",
                    "Started built-in TUN engine with TLS ClientHello SNI fragmentation"
                )
                "ProxyTunnel TUN (TLS-Fragment)"
            } else {
                TunnelRuntimeState.appendLog(
                    "INFO",
                    "Started built-in TUN engine (sing-box config ready; bundle app/libs/libbox.aar for native libbox)"
                )
                "ProxyTunnel TUN"
            }
        }

        TunnelRuntimeState.setStatus(
            status = TunnelStatus.CONNECTED,
            engineName = engineLabel,
            error = null,
            proxyId = proxy.id,
            configHash = configHash
        )
        TunnelRuntimeState.appendLog(
            "INFO",
            "Tunnel active ($engineLabel), MTU=${settings.mtu}, BypassLAN=${settings.bypassLan}, IPv6Block=${settings.ipv6Block}, TLSFragment=${settings.tlsFragment}"
        )
        requestTileSync()
        startTrafficMonitor(proxy, isRussian, startedWithLibbox)
    }

    private fun establishTun(proxy: ProxyServer, settings: TunnelSettings): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("ProxyTunnel")
            .setMtu(settings.mtu.coerceIn(1280, 1500))
            .addAddress("172.19.0.1", 30)
            // Always capture IPv6 into TUN so carrier/Wi-Fi IPv6 never bypasses the proxy.
            // When ipv6Block is true, the engine rejects IPv6 immediately, triggering instant Happy Eyeballs IPv4 fallback.
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)

        // DNS server routed inside TUN
        val dnsIp = SingBoxConfigGenerator.resolveDnsTargetIp(settings)
        if (ProxyValidator.isIpv4(dnsIp)) {
            builder.addDnsServer(dnsIp)
        } else {
            builder.addDnsServer("1.1.1.1")
        }

        // CRITICAL Loop Prevention #3 + Bypass LAN:
        // Exclude proxy IPv4 /32 and private LAN CIDRs from TUN routes
        val excludedProxyIpv4 = if (ProxyValidator.isIpv4(proxy.host.trim())) proxy.host.trim() else null
        val routes = CidrRouteCalculator.computeIncludedIpv4Routes(
            bypassLan = settings.bypassLan,
            excludedIpv4Host = excludedProxyIpv4
        )
        for (route in routes) {
            builder.addRoute(route.address, route.prefixLength)
        }

        // CRITICAL Loop Prevention #2 + Split Tunneling
        val ownPackage = applicationContext.packageName
        when (settings.splitTunnelMode) {
            SplitTunnelMode.BLACKLIST -> {
                runCatching { builder.addDisallowedApplication(ownPackage) }
                for (pkg in settings.androidSplitTunnelApps) {
                    if (pkg.isNotBlank() && pkg != ownPackage) {
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
            }
            SplitTunnelMode.WHITELIST -> {
                val allowed = settings.androidSplitTunnelApps
                    .filter { it.isNotBlank() && it != ownPackage }
                if (allowed.isEmpty()) {
                    // Fallback to excluding only self if whitelist is empty so Builder stays valid
                    runCatching { builder.addDisallowedApplication(ownPackage) }
                } else {
                    for (pkg in allowed) {
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        return builder.establish()
    }

    private fun startTrafficMonitor(
        proxy: ProxyServer,
        isRussian: Boolean,
        useDeviceStats: Boolean
    ) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            val baseRx = if (useDeviceStats) TrafficStats.getTotalRxBytes().coerceAtLeast(0L) else 0L
            val baseTx = if (useDeviceStats) TrafficStats.getTotalTxBytes().coerceAtLeast(0L) else 0L
            var prevRx = 0L
            var prevTx = 0L
            var prevSampleTimeMs = System.currentTimeMillis()
            var lastNotificationContent = ""
            var lastNotificationUpdateMs = 0L
            var consecutiveIdleTicks = 0

            val title = if (isRussian) {
                "Подключено: ${proxy.name}"
            } else {
                "Connected: ${proxy.name}"
            }

            fun readCurrentTotals(): Pair<Long, Long> {
                val engine = kotlinTunEngine
                return if (engine != null && !useDeviceStats) {
                    engine.getTotalRxBytes() to engine.getTotalTxBytes()
                } else {
                    val nowRx = TrafficStats.getTotalRxBytes().coerceAtLeast(baseRx)
                    val nowTx = TrafficStats.getTotalTxBytes().coerceAtLeast(baseTx)
                    (nowRx - baseRx).coerceAtLeast(0L) to (nowTx - baseTx).coerceAtLeast(0L)
                }
            }

            while (isActive && TunnelRuntimeState.status.value == TunnelStatus.CONNECTED) {
                // Zero-wakeup deep sleep while screen is OFF
                if (!isScreenInteractive.value) {
                    val (totRx, totTx) = readCurrentTotals()
                    val totalText = LogFormatter.formatBytes(totRx + totTx, isRussian)
                    val sleepContent = "${proxy.endpointLabel}  •  $totalText"
                    if (sleepContent != lastNotificationContent) {
                        updateNotification(buildNotification(title, sleepContent, isRussian))
                        lastNotificationContent = sleepContent
                    }
                    // Suspend completely with zero CPU wakeups until screen turns back on
                    isScreenInteractive.first { it }
                    val (wakeRx, wakeTx) = readCurrentTotals()
                    prevRx = wakeRx
                    prevTx = wakeTx
                    prevSampleTimeMs = System.currentTimeMillis()
                    consecutiveIdleTicks = 0
                    continue
                }

                val uiVisible = TunnelRuntimeState.isUiVisible.value
                val pollIntervalMs = when {
                    uiVisible -> 1000L
                    consecutiveIdleTicks >= 2 -> 10_000L
                    else -> 3_000L
                }

                // Wait for pollIntervalMs, or wake immediately if screen turns off or UI becomes visible
                withTimeoutOrNull(pollIntervalMs) {
                    combine(isScreenInteractive, TunnelRuntimeState.isUiVisible) { screen, ui ->
                        screen to ui
                    }.drop(1).first()
                }

                if (!isActive || TunnelRuntimeState.status.value != TunnelStatus.CONNECTED) break
                if (!isScreenInteractive.value) continue

                val nowMs = System.currentTimeMillis()
                val elapsedMs = (nowMs - prevSampleTimeMs).coerceAtLeast(250L)
                val (currentTotalRx, currentTotalTx) = readCurrentTotals()
                val rxSpeed = ((currentTotalRx - prevRx).coerceAtLeast(0L) * 1000L) / elapsedMs
                val txSpeed = ((currentTotalTx - prevTx).coerceAtLeast(0L) * 1000L) / elapsedMs
                prevRx = currentTotalRx
                prevTx = currentTotalTx
                prevSampleTimeMs = nowMs

                if (rxSpeed == 0L && txSpeed == 0L) {
                    consecutiveIdleTicks = (consecutiveIdleTicks + 1).coerceAtMost(10)
                } else {
                    consecutiveIdleTicks = 0
                }

                // Update live chart StateFlow when UI is visible (or once on speed transition)
                if (TunnelRuntimeState.isUiVisible.value || consecutiveIdleTicks <= 1) {
                    TunnelRuntimeState.updateTraffic(
                        rxSpeedBps = rxSpeed,
                        txSpeedBps = txSpeed,
                        totalRxBytes = currentTotalRx,
                        totalTxBytes = currentTotalTx
                    )
                }

                // Throttle NotificationManager Binder IPC: at most once every 3s, and skip if unchanged
                if (nowMs - lastNotificationUpdateMs >= 2900L) {
                    val totalText = LogFormatter.formatBytes(currentTotalRx + currentTotalTx, isRussian)
                    val content = if (rxSpeed == 0L && txSpeed == 0L) {
                        "${proxy.endpointLabel}  •  $totalText"
                    } else {
                        val downText = LogFormatter.formatSpeed(rxSpeed, isRussian)
                        val upText = LogFormatter.formatSpeed(txSpeed, isRussian)
                        "↓ $downText  ↑ $upText  •  $totalText"
                    }
                    if (content != lastNotificationContent) {
                        updateNotification(buildNotification(title, content, isRussian))
                        lastNotificationContent = content
                        lastNotificationUpdateMs = nowMs
                    }
                }
            }
        }
    }

    private fun registerScreenStateReceiver() {
        unregisterScreenStateReceiver()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive.value = pm?.isInteractive ?: true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> isScreenInteractive.value = true
                    Intent.ACTION_SCREEN_OFF -> isScreenInteractive.value = false
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        }
    }

    private fun unregisterScreenStateReceiver() {
        val r = screenReceiver ?: return
        screenReceiver = null
        runCatching { unregisterReceiver(r) }
    }

    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                setUnderlyingNetworks(arrayOf(network))
                val caps = cm.getNetworkCapabilities(network)
                val transport = when {
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Cellular"
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
                    else -> "Network"
                }
                TunnelRuntimeState.appendLog("INFO", "Underlying network switched: $transport")
            }

            override fun onLost(network: Network) {
                setUnderlyingNetworks(null)
                TunnelRuntimeState.appendLog("WARN", "Underlying network lost, awaiting reconnect")
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun tearDownEnginesOnly() {
        statsJob?.cancel()
        statsJob = null
        unregisterNetworkCallback()
        unregisterScreenStateReceiver()
        singBoxBridge?.stop()
        singBoxBridge = null
        kotlinTunEngine?.stop()
        kotlinTunEngine = null
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun stopTunnel(clearError: Boolean) {
        startJob?.cancel()
        startJob = null
        tearDownEnginesOnly()
        if (clearError || TunnelRuntimeState.status.value != TunnelStatus.ERROR) {
            TunnelRuntimeState.setStatus(TunnelStatus.DISCONNECTED, error = null)
        }
        TunnelRuntimeState.appendLog("INFO", "Tunnel disconnected")
        stopForegroundCompat()
        requestTileSync()
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (isChannelCreated) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.vpn_notification_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
        isChannelCreated = true
    }

    private fun buildNotification(title: String, content: String, isRussian: Boolean): Notification {
        val disconnectLabel = if (isRussian) "Отключить" else "Disconnect"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(cachedOpenIntent)
            .addAction(0, disconnectLabel, cachedStopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundWithNotification(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun requestTileSync() {
        runCatching {
            TileService.requestListeningState(
                applicationContext,
                ComponentName(applicationContext, ProxyTileService::class.java)
            )
        }
    }

    companion object {
        const val ACTION_START = "com.example.vpn.ACTION_START"
        const val ACTION_STOP = "com.example.vpn.ACTION_STOP"
        const val ACTION_RESTART = "com.example.vpn.ACTION_RESTART"

        private const val CHANNEL_ID = "proxytunnel_vpn_status"
        private const val NOTIFICATION_ID = 1042

        @Volatile
        private var isChannelCreated = false

        fun startService(context: Context) {
            val intent = Intent(context, ProxyVpnService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, ProxyVpnService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun restartService(context: Context) {
            val intent = Intent(context, ProxyVpnService::class.java).setAction(ACTION_RESTART)
            context.startForegroundService(intent)
        }
    }
}
