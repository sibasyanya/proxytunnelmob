package com.example.model

import androidx.compose.runtime.Immutable

@Immutable
data class StableList<out T>(val items: List<T> = emptyList()) : List<T> by items

enum class ProxyProtocol(val wireValue: String, val displayLabel: String) {
    SOCKS5("socks5", "SOCKS5"),
    HTTP("http", "HTTP CONNECT"),
    VLESS("vless", "VLESS Reality");

    companion object {
        fun fromWire(value: String?): ProxyProtocol =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: SOCKS5
    }
}

enum class DnsProvider(val wireValue: String) {
    CLOUDFLARE("cloudflare"),
    GOOGLE("google"),
    QUAD9("quad9"),
    TCP("tcp"),
    CUSTOM("custom");

    companion object {
        fun fromWire(value: String?): DnsProvider =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: CLOUDFLARE
    }
}

enum class SplitTunnelMode(val wireValue: String) {
    BLACKLIST("blacklist"),
    WHITELIST("whitelist");

    companion object {
        fun fromWire(value: String?): SplitTunnelMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: BLACKLIST
    }
}

enum class ThemeMode(val wireValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromWire(value: String?): ThemeMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

enum class AppLanguage(val wireValue: String) {
    RU("ru"),
    EN("en");

    companion object {
        fun fromWire(value: String?): AppLanguage =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: RU
    }
}

enum class DomainMatchType(val wireValue: String) {
    SUFFIX("suffix"),
    DOMAIN("domain"),
    KEYWORD("keyword");

    companion object {
        fun fromWire(value: String?): DomainMatchType =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: SUFFIX
    }
}

enum class DomainRuleAction(val wireValue: String) {
    DIRECT("direct"),
    PROXY("proxy"),
    REJECT("reject");

    companion object {
        fun fromWire(value: String?): DomainRuleAction =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: DIRECT
    }
}

enum class TunnelStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

enum class AppFilterTab {
    USER,
    SYSTEM,
    ALL,
    SELECTED
}

@Immutable
data class ProxyServer(
    val id: String,
    val name: String,
    val protocol: ProxyProtocol = ProxyProtocol.SOCKS5,
    val host: String,
    val port: Int = 1080,
    val username: String = "",
    val password: String = "",
    val vlessUuid: String = "",
    val vlessFlow: String = "xtls-rprx-vision",
    val vlessSecurity: String = "reality",
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val realityServerName: String = "",
    val realityFingerprint: String = "chrome",
    val vlessTransport: String = "tcp",
    val vlessPath: String = "",
    val vlessHost: String = "",
    val lastLatencyMs: Int? = null,
    val lastError: String? = null,
    val sortOrder: Int = 0
) {
    val isVless: Boolean
        get() = protocol == ProxyProtocol.VLESS

    val hasAuth: Boolean
        get() = if (isVless) vlessUuid.isNotBlank() else (username.isNotBlank() || password.isNotBlank())

    val endpointLabel: String
        get() = "$host:$port"
}

@Immutable
data class DomainRule(
    val id: String,
    val pattern: String,
    val matchType: DomainMatchType = DomainMatchType.SUFFIX,
    val action: DomainRuleAction = DomainRuleAction.DIRECT
)

@Immutable
data class TunnelSettings(
    val activeProxyId: String = "",
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    val customDns: String = "",
    val mtu: Int = 1400,
    val ipv6Block: Boolean = true,
    val quicBlock: Boolean = true,
    val tlsFragment: Boolean = false,
    val bypassLan: Boolean = true,
    val autoStartOnBoot: Boolean = false,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.BLACKLIST,
    val desktopSplitTunnelApps: List<String> = emptyList(),
    val androidSplitTunnelApps: Set<String> = emptySet(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.RU
)

@Immutable
data class TrafficPoint(
    val rxBytesPerSec: Long,
    val txBytesPerSec: Long,
    val timestampMs: Long
)

@Immutable
data class TrafficStatsSnapshot(
    val rxSpeedBps: Long = 0L,
    val txSpeedBps: Long = 0L,
    val totalRxBytes: Long = 0L,
    val totalTxBytes: Long = 0L,
    val history: StableList<TrafficPoint> = StableList()
)

@Immutable
data class ExternalIpInfo(
    val ip: String = "",
    val country: String = "",
    val city: String = "",
    val isp: String = "",
    val viaProxy: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

@Immutable
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

@Immutable
data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: String,
    val message: String
)

@Immutable
data class ProxyCheckStatus(
    val proxyId: String,
    val isChecking: Boolean = false,
    val latencyMs: Int? = null,
    val errorMessage: String? = null
)
