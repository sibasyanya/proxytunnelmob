package com.example.core

import com.example.data.ProxyValidator
import com.example.model.DnsProvider
import com.example.model.DomainMatchType
import com.example.model.DomainRule
import com.example.model.DomainRuleAction
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.TunnelSettings
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types

object SingBoxConfigGenerator {

    const val LOCAL_SOCKS_PORT = 10808

    private val moshi = Moshi.Builder().build()
    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java
    )
    private val mapAdapter = moshi.adapter<Map<String, Any>>(mapType).indent("  ")

    fun resolveDnsTargetIp(settings: TunnelSettings): String {
        return when (settings.dnsProvider) {
            DnsProvider.CLOUDFLARE -> "1.1.1.1"
            DnsProvider.GOOGLE -> "8.8.8.8"
            DnsProvider.QUAD9 -> "9.9.9.9"
            DnsProvider.TCP -> "1.1.1.1"
            DnsProvider.CUSTOM -> {
                val raw = settings.customDns.trim()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .substringBefore('/')
                if (raw.isNotEmpty()) raw else "1.1.1.1"
            }
        }
    }

    /**
     * Generates a strict sing-box v1.12+ JSON configuration:
     * - DNS servers use `type` + `server` (never deprecated `address`)
     * - `route.default_domain_resolver` is set to `"dns-direct"`
     * - Ordered routing rules: sniff -> hijack-dns -> port 53 hijack -> private bypass ->
     *   proxy bypass -> IPv6 reject -> QUIC/UDP 443 reject -> HTTP UDP reject -> custom domain rules
     */
    fun generate(
        proxy: ProxyServer,
        settings: TunnelSettings,
        domainRules: List<DomainRule> = emptyList(),
        redactPasswords: Boolean = false
    ): String {
        val dnsRemote = buildRemoteDnsServer(settings)
        val dnsDirect = linkedMapOf<String, Any>(
            "tag" to "dns-direct",
            "type" to "local"
        )

        val dnsConfig = linkedMapOf<String, Any>(
            "servers" to listOf(dnsRemote, dnsDirect),
            "final" to "dns-remote",
            "strategy" to if (settings.ipv6Block) "ipv4_only" else "prefer_ipv4",
            "independent_cache" to true
        )

        // Always bind an IPv6 TUN address so Android captures ::/0 inside TUN;
        // when ipv6Block is enabled, route rule rejects ::/0 immediately instead of leaking via carrier IPv6.
        val tunAddresses = listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126")

        val tunInbound = linkedMapOf<String, Any>(
            "type" to "tun",
            "tag" to "tun-in",
            "interface_name" to "tun0",
            "address" to tunAddresses,
            "mtu" to settings.mtu.coerceIn(1280, 1500),
            "auto_route" to true,
            "strict_route" to true,
            "stack" to "gvisor"
        )

        val inbounds = mutableListOf<Map<String, Any>>(tunInbound)
        if (proxy.protocol == ProxyProtocol.VLESS) {
            // Expose local loopback SOCKS5 so the app's ExternalIpChecker can verify the live VPS exit IP
            inbounds.add(
                linkedMapOf(
                    "type" to "socks",
                    "tag" to "local-socks",
                    "listen" to "127.0.0.1",
                    "listen_port" to LOCAL_SOCKS_PORT
                )
            )
        }

        val proxyOutbound = buildProxyOutbound(proxy, redactPasswords)

        val directOutbound = linkedMapOf<String, Any>(
            "type" to "direct",
            "tag" to "direct"
        )

        val routeRules = mutableListOf<Map<String, Any>>()

        // 1) Protocol sniff
        routeRules.add(linkedMapOf("action" to "sniff"))

        // 2) DNS protocol hijack
        routeRules.add(
            linkedMapOf(
                "protocol" to "dns",
                "action" to "hijack-dns"
            )
        )

        // 3) Port 53 hijack (prevents DNS leaks to local router 192.168.x.1:53)
        routeRules.add(
            linkedMapOf(
                "port" to 53,
                "action" to "hijack-dns"
            )
        )

        // 3b) Optional TLS ClientHello fragmentation (DPI bypass)
        if (settings.tlsFragment) {
            routeRules.add(
                linkedMapOf(
                    "protocol" to "tls",
                    "action" to "route-options",
                    "tls_fragment" to true,
                    "tls_record_fragment" to true,
                    "tls_fragment_fallback_delay" to "500ms"
                )
            )
        }

        // 4) Bypass LAN private subnets
        if (settings.bypassLan) {
            routeRules.add(
                linkedMapOf(
                    "ip_is_private" to true,
                    "outbound" to "direct"
                )
            )
        }

        // 5) Direct route for the proxy server itself to prevent routing loops
        val trimmedHost = proxy.host.trim()
        if (ProxyValidator.isIpv4(trimmedHost)) {
            routeRules.add(
                linkedMapOf(
                    "ip_cidr" to listOf("$trimmedHost/32"),
                    "outbound" to "direct"
                )
            )
        } else if (trimmedHost.isNotEmpty()) {
            routeRules.add(
                linkedMapOf(
                    "domain" to listOf(trimmedHost),
                    "outbound" to "direct"
                )
            )
        }

        // 6) IPv6 leak block
        if (settings.ipv6Block) {
            routeRules.add(
                linkedMapOf(
                    "ip_cidr" to listOf("::/0"),
                    "action" to "reject"
                )
            )
        }

        // 7) QUIC & UDP 443 reject
        if (settings.quicBlock || proxy.protocol == ProxyProtocol.HTTP) {
            routeRules.add(
                linkedMapOf(
                    "protocol" to "quic",
                    "action" to "reject"
                )
            )
            routeRules.add(
                linkedMapOf(
                    "network" to "udp",
                    "port" to 443,
                    "action" to "reject"
                )
            )
        }

        // 8) Reject all UDP when HTTP CONNECT proxy is selected (HTTP CONNECT is TCP-only)
        if (proxy.protocol == ProxyProtocol.HTTP) {
            routeRules.add(
                linkedMapOf(
                    "network" to "udp",
                    "action" to "reject"
                )
            )
        }

        // 9) Optional user domain routing rules
        domainRules.forEach { rule ->
            val normalized = ProxyValidator.normalizeDomainPattern(rule.pattern)
            if (normalized.isNotEmpty()) {
                val entry = linkedMapOf<String, Any>()
                when (rule.matchType) {
                    DomainMatchType.SUFFIX -> entry["domain_suffix"] = listOf(normalized)
                    DomainMatchType.DOMAIN -> entry["domain"] = listOf(normalized.removePrefix("."))
                    DomainMatchType.KEYWORD -> entry["domain_keyword"] = listOf(normalized)
                }
                when (rule.action) {
                    DomainRuleAction.DIRECT -> entry["outbound"] = "direct"
                    DomainRuleAction.PROXY -> entry["outbound"] = "proxy"
                    DomainRuleAction.REJECT -> entry["action"] = "reject"
                }
                routeRules.add(entry)
            }
        }

        val routeConfig = linkedMapOf<String, Any>(
            "rules" to routeRules,
            "final" to "proxy",
            "auto_detect_interface" to true,
            "default_domain_resolver" to "dns-direct"
        )

        val root = linkedMapOf<String, Any>(
            "log" to linkedMapOf(
                "level" to "warn",
                "timestamp" to true
            ),
            "dns" to dnsConfig,
            "inbounds" to inbounds,
            "outbounds" to listOf(proxyOutbound, directOutbound),
            "route" to routeConfig
        )

        return mapAdapter.toJson(root)
    }

    private fun buildProxyOutbound(proxy: ProxyServer, redactPasswords: Boolean): Map<String, Any> {
        if (proxy.protocol == ProxyProtocol.VLESS) {
            val outbound = linkedMapOf<String, Any>(
                "type" to "vless",
                "tag" to "proxy",
                "server" to proxy.host.trim(),
                "server_port" to proxy.port,
                "uuid" to if (redactPasswords) "***" else proxy.vlessUuid.trim(),
                "packet_encoding" to "xudp"
            )

            val transportType = proxy.vlessTransport.trim().lowercase().ifBlank { "tcp" }
            if (transportType == "tcp" && proxy.vlessFlow.isNotBlank()) {
                outbound["flow"] = proxy.vlessFlow.trim()
            }

            val security = proxy.vlessSecurity.trim().lowercase().ifBlank { "reality" }
            if (security == "reality" || security == "tls") {
                val tls = linkedMapOf<String, Any>(
                    "enabled" to true,
                    "server_name" to proxy.realityServerName.trim().ifBlank { proxy.host.trim() },
                    "utls" to linkedMapOf(
                        "enabled" to true,
                        "fingerprint" to proxy.realityFingerprint.trim().ifBlank { "chrome" }
                    )
                )
                if (security == "reality") {
                    tls["reality"] = linkedMapOf(
                        "enabled" to true,
                        "public_key" to if (redactPasswords) "***" else proxy.realityPublicKey.trim(),
                        "short_id" to proxy.realityShortId.trim()
                    )
                }
                outbound["tls"] = tls
            }

            when (transportType) {
                "ws" -> {
                    val ws = linkedMapOf<String, Any>(
                        "type" to "ws",
                        "path" to proxy.vlessPath.trim().ifBlank { "/" }
                    )
                    if (proxy.vlessHost.isNotBlank()) {
                        ws["headers"] = linkedMapOf("Host" to proxy.vlessHost.trim())
                    }
                    outbound["transport"] = ws
                }
                "grpc" -> {
                    outbound["transport"] = linkedMapOf(
                        "type" to "grpc",
                        "service_name" to proxy.vlessPath.trim()
                    )
                }
                "httpupgrade" -> {
                    val hu = linkedMapOf<String, Any>(
                        "type" to "httpupgrade",
                        "path" to proxy.vlessPath.trim().ifBlank { "/" }
                    )
                    if (proxy.vlessHost.isNotBlank()) {
                        hu["host"] = proxy.vlessHost.trim()
                    }
                    outbound["transport"] = hu
                }
            }
            return outbound
        }

        val proxyOutbound = linkedMapOf<String, Any>(
            "type" to if (proxy.protocol == ProxyProtocol.SOCKS5) "socks" else "http",
            "tag" to "proxy",
            "server" to proxy.host.trim(),
            "server_port" to proxy.port
        )
        if (proxy.protocol == ProxyProtocol.SOCKS5) {
            proxyOutbound["version"] = "5"
        }
        if (proxy.username.isNotBlank()) {
            proxyOutbound["username"] = proxy.username
        }
        if (proxy.password.isNotBlank()) {
            proxyOutbound["password"] = if (redactPasswords) "***" else proxy.password
        }
        return proxyOutbound
    }

    private fun buildRemoteDnsServer(settings: TunnelSettings): Map<String, Any> {
        return when (settings.dnsProvider) {
            DnsProvider.CLOUDFLARE -> linkedMapOf(
                "tag" to "dns-remote",
                "type" to "https",
                "server" to "1.1.1.1",
                "path" to "/dns-query",
                "detour" to "proxy"
            )
            DnsProvider.GOOGLE -> linkedMapOf(
                "tag" to "dns-remote",
                "type" to "https",
                "server" to "8.8.8.8",
                "path" to "/dns-query",
                "detour" to "proxy"
            )
            DnsProvider.QUAD9 -> linkedMapOf(
                "tag" to "dns-remote",
                "type" to "https",
                "server" to "9.9.9.9",
                "path" to "/dns-query",
                "detour" to "proxy"
            )
            DnsProvider.TCP -> linkedMapOf(
                "tag" to "dns-remote",
                "type" to "tcp",
                "server" to "1.1.1.1",
                "detour" to "proxy"
            )
            DnsProvider.CUSTOM -> {
                val raw = settings.customDns.trim()
                if (raw.startsWith("https://")) {
                    val withoutScheme = raw.removePrefix("https://")
                    val host = withoutScheme.substringBefore('/').ifBlank { "1.1.1.1" }
                    val path = if (withoutScheme.contains('/')) {
                        "/" + withoutScheme.substringAfter('/')
                    } else {
                        "/dns-query"
                    }
                    linkedMapOf(
                        "tag" to "dns-remote",
                        "type" to "https",
                        "server" to host,
                        "path" to path,
                        "detour" to "proxy"
                    )
                } else {
                    val server = raw.ifBlank { "1.1.1.1" }
                    linkedMapOf(
                        "tag" to "dns-remote",
                        "type" to "tcp",
                        "server" to server,
                        "detour" to "proxy"
                    )
                }
            }
        }
    }
}
