package com.example.vpn

import com.example.core.LogFormatter
import com.example.model.LogEntry
import com.example.model.StableList
import com.example.model.TrafficPoint
import com.example.model.TrafficStatsSnapshot
import com.example.model.TunnelSettings
import com.example.model.TunnelStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

object TunnelRuntimeState {

    private const val MAX_LOG_ENTRIES = 250
    private const val MAX_HISTORY_POINTS = 20
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val logIdGen = AtomicLong(1L)
    private val knownPasswords = CopyOnWriteArraySet<String>()
    private val logLock = Any()
    private val logRing = ArrayDeque<LogEntry>(MAX_LOG_ENTRIES + 1)

    private val _status = MutableStateFlow(TunnelStatus.DISCONNECTED)
    val status: StateFlow<TunnelStatus> = _status.asStateFlow()

    private val _activeEngineName = MutableStateFlow("")
    val activeEngineName: StateFlow<String> = _activeEngineName.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _connectedProxyId = MutableStateFlow<String?>(null)
    val connectedProxyId: StateFlow<String?> = _connectedProxyId.asStateFlow()

    private val _connectedConfigHash = MutableStateFlow<Int?>(null)
    val connectedConfigHash: StateFlow<Int?> = _connectedConfigHash.asStateFlow()

    private val _trafficStats = MutableStateFlow(TrafficStatsSnapshot())
    val trafficStats: StateFlow<TrafficStatsSnapshot> = _trafficStats.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _isUiVisible = MutableStateFlow(false)
    val isUiVisible: StateFlow<Boolean> = _isUiVisible.asStateFlow()

    fun setUiVisible(visible: Boolean) {
        _isUiVisible.value = visible
    }

    fun registerSensitivePasswords(passwords: Collection<String>) {
        knownPasswords.clear()
        passwords.filter { it.length >= 2 }.forEach { knownPasswords.add(it) }
    }

    fun setStatus(
        status: TunnelStatus,
        engineName: String? = null,
        error: String? = null,
        proxyId: String? = _connectedProxyId.value,
        configHash: Int? = _connectedConfigHash.value
    ) {
        _status.value = status
        if (engineName != null) _activeEngineName.value = engineName
        _errorMessage.value = error
        if (status == TunnelStatus.DISCONNECTED || status == TunnelStatus.ERROR) {
            _connectedProxyId.value = null
            _connectedConfigHash.value = null
            _trafficStats.value = TrafficStatsSnapshot()
        } else {
            _connectedProxyId.value = proxyId
            _connectedConfigHash.value = configHash
        }
    }

    fun updateTraffic(
        rxSpeedBps: Long,
        txSpeedBps: Long,
        totalRxBytes: Long,
        totalTxBytes: Long
    ) {
        val currentHistory = _trafficStats.value.history.items
        val nextHistory = (currentHistory + TrafficPoint(
            rxBytesPerSec = rxSpeedBps.coerceAtLeast(0L),
            txBytesPerSec = txSpeedBps.coerceAtLeast(0L),
            timestampMs = System.currentTimeMillis()
        )).takeLast(MAX_HISTORY_POINTS)

        _trafficStats.value = TrafficStatsSnapshot(
            rxSpeedBps = rxSpeedBps.coerceAtLeast(0L),
            txSpeedBps = txSpeedBps.coerceAtLeast(0L),
            totalRxBytes = totalRxBytes.coerceAtLeast(0L),
            totalTxBytes = totalTxBytes.coerceAtLeast(0L),
            history = StableList(nextHistory)
        )
    }

    fun appendLog(level: String, rawMessage: String) {
        val sanitized = LogFormatter.sanitizeSecrets(rawMessage, knownPasswords).trim()
        if (sanitized.isEmpty()) return
        val entry = LogEntry(
            id = logIdGen.getAndIncrement(),
            timestamp = LocalTime.now().format(TIME_FORMAT),
            level = level.uppercase(),
            message = sanitized
        )
        val snapshot = synchronized(logLock) {
            if (logRing.size >= MAX_LOG_ENTRIES) {
                logRing.removeFirst()
            }
            logRing.addLast(entry)
            logRing.toList()
        }
        _logs.value = snapshot
    }

    fun clearLogs() {
        synchronized(logLock) {
            logRing.clear()
        }
        _logs.value = emptyList()
    }

    fun exportLogsText(): String {
        val lines = _logs.value.map { entry ->
            "[${entry.timestamp}] [${entry.level}] ${LogFormatter.sanitizeSecrets(entry.message, knownPasswords)}"
        }
        return lines.joinToString("\n")
    }

    fun computeTunnelConfigHash(settings: TunnelSettings): Int {
        var h = settings.splitTunnelMode.hashCode()
        h = 31 * h + settings.androidSplitTunnelApps.sorted().hashCode()
        h = 31 * h + settings.bypassLan.hashCode()
        h = 31 * h + settings.ipv6Block.hashCode()
        h = 31 * h + settings.quicBlock.hashCode()
        h = 31 * h + settings.tlsFragment.hashCode()
        h = 31 * h + settings.dnsProvider.hashCode()
        h = 31 * h + settings.customDns.hashCode()
        h = 31 * h + settings.mtu.hashCode()
        return h
    }
}
