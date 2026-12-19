package com.example.data

import com.example.model.DnsProvider
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.SplitTunnelMode
import com.example.model.TunnelSettings
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.time.Instant
import java.util.UUID

@JsonClass(generateAdapter = true)
data class DesktopBackupPayload(
    val version: String = "1.0.0",
    val exportedAt: String = Instant.now().toString(),
    val settings: DesktopBackupSettings? = null,
    val proxies: List<DesktopBackupProxy>? = null
)

@JsonClass(generateAdapter = true)
data class DesktopBackupSettings(
    val dnsProvider: String? = null,
    val customDns: String? = null,
    val mtu: Int? = null,
    val ipv6Block: Boolean? = null,
    val quicBlock: Boolean? = null,
    val tlsFragment: Boolean? = null,
    val bypassLan: Boolean? = null,
    val autoStartOnBoot: Boolean? = null,
    val splitTunnelMode: String? = null,
    val splitTunnelApps: List<String>? = null,
    val androidSplitTunnelApps: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class DesktopBackupProxy(
    val id: String? = null,
    val name: String? = null,
    val protocol: String? = null,
    val host: String? = null,
    val port: Int? = null,
    val username: String? = null,
    val password: String? = null,
    val vlessUuid: String? = null,
    val vlessFlow: String? = null,
    val vlessSecurity: String? = null,
    val realityPublicKey: String? = null,
    val realityShortId: String? = null,
    val realityServerName: String? = null,
    val realityFingerprint: String? = null,
    val vlessTransport: String? = null,
    val vlessPath: String? = null,
    val vlessHost: String? = null
)

data class ImportedBackupResult(
    val mergedSettings: TunnelSettings,
    val importedProxies: List<ProxyServer>,
    val skippedInvalidProxies: Int
)

object DesktopBackupCodec {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val adapter = moshi.adapter(DesktopBackupPayload::class.java).indent("  ")

    fun exportToJson(
        settings: TunnelSettings,
        proxies: List<ProxyServer>,
        exportedAtIso: String = Instant.now().toString(),
        version: String = "1.0.0"
    ): String {
        val payload = DesktopBackupPayload(
            version = version,
            exportedAt = exportedAtIso,
            settings = DesktopBackupSettings(
                dnsProvider = settings.dnsProvider.wireValue,
                customDns = settings.customDns,
                mtu = settings.mtu.coerceIn(1280, 1500),
                ipv6Block = settings.ipv6Block,
                quicBlock = settings.quicBlock,
                tlsFragment = settings.tlsFragment,
                bypassLan = settings.bypassLan,
                autoStartOnBoot = settings.autoStartOnBoot,
                splitTunnelMode = settings.splitTunnelMode.wireValue,
                splitTunnelApps = settings.desktopSplitTunnelApps,
                androidSplitTunnelApps = settings.androidSplitTunnelApps.sorted()
            ),
            proxies = proxies.map { proxy ->
                DesktopBackupProxy(
                    id = proxy.id,
                    name = proxy.name,
                    protocol = proxy.protocol.wireValue,
                    host = proxy.host,
                    port = proxy.port,
                    username = proxy.username.ifBlank { null },
                    password = proxy.password.ifBlank { null },
                    vlessUuid = if (proxy.isVless) proxy.vlessUuid.ifBlank { null } else null,
                    vlessFlow = if (proxy.isVless) proxy.vlessFlow.ifBlank { null } else null,
                    vlessSecurity = if (proxy.isVless) proxy.vlessSecurity.ifBlank { null } else null,
                    realityPublicKey = if (proxy.isVless) proxy.realityPublicKey.ifBlank { null } else null,
                    realityShortId = if (proxy.isVless) proxy.realityShortId.ifBlank { null } else null,
                    realityServerName = if (proxy.isVless) proxy.realityServerName.ifBlank { null } else null,
                    realityFingerprint = if (proxy.isVless) proxy.realityFingerprint.ifBlank { null } else null,
                    vlessTransport = if (proxy.isVless) proxy.vlessTransport.ifBlank { null } else null,
                    vlessPath = if (proxy.isVless) proxy.vlessPath.ifBlank { null } else null,
                    vlessHost = if (proxy.isVless) proxy.vlessHost.ifBlank { null } else null
                )
            }
        )
        return adapter.toJson(payload)
    }

    fun importFromJson(
        rawJson: String,
        currentSettings: TunnelSettings
    ): Result<ImportedBackupResult> = runCatching {
        val payload = adapter.fromJson(rawJson)
            ?: throw IllegalArgumentException("Empty or invalid JSON backup")

        val incomingSettings = payload.settings
        // Preserve existing Android split tunnel apps when importing a desktop JSON that lacks androidSplitTunnelApps.
        val resolvedAndroidApps = if (incomingSettings?.androidSplitTunnelApps != null) {
            incomingSettings.androidSplitTunnelApps
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        } else {
            currentSettings.androidSplitTunnelApps
        }

        val resolvedDesktopApps = incomingSettings?.splitTunnelApps
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: currentSettings.desktopSplitTunnelApps

        val validProxies = mutableListOf<ProxyServer>()
        var skipped = 0
        payload.proxies.orEmpty().forEachIndexed { idx, raw ->
            val host = raw.host?.trim().orEmpty()
            val port = raw.port ?: -1
            if (ProxyValidator.isValidHost(host) && ProxyValidator.isValidPort(port)) {
                val id = raw.id?.trim().takeUnless { it.isNullOrEmpty() } ?: UUID.randomUUID().toString()
                val name = raw.name?.trim().takeUnless { it.isNullOrEmpty() } ?: "$host:$port"
                validProxies.add(
                    ProxyServer(
                        id = id,
                        name = name,
                        protocol = ProxyProtocol.fromWire(raw.protocol),
                        host = host,
                        port = port,
                        username = raw.username?.trim().orEmpty(),
                        password = raw.password.orEmpty(),
                        vlessUuid = raw.vlessUuid?.trim().orEmpty(),
                        vlessFlow = raw.vlessFlow?.trim() ?: "xtls-rprx-vision",
                        vlessSecurity = raw.vlessSecurity?.trim()?.ifBlank { "reality" } ?: "reality",
                        realityPublicKey = raw.realityPublicKey?.trim().orEmpty(),
                        realityShortId = raw.realityShortId?.trim().orEmpty(),
                        realityServerName = raw.realityServerName?.trim().orEmpty(),
                        realityFingerprint = raw.realityFingerprint?.trim()?.ifBlank { "chrome" } ?: "chrome",
                        vlessTransport = raw.vlessTransport?.trim()?.ifBlank { "tcp" } ?: "tcp",
                        vlessPath = raw.vlessPath?.trim().orEmpty(),
                        vlessHost = raw.vlessHost?.trim().orEmpty(),
                        sortOrder = idx
                    )
                )
            } else {
                skipped++
            }
        }

        val nextActiveProxyId = when {
            validProxies.any { it.id == currentSettings.activeProxyId } -> currentSettings.activeProxyId
            validProxies.isNotEmpty() -> validProxies.first().id
            else -> currentSettings.activeProxyId
        }

        val merged = currentSettings.copy(
            activeProxyId = nextActiveProxyId,
            dnsProvider = incomingSettings?.dnsProvider?.let { DnsProvider.fromWire(it) }
                ?: currentSettings.dnsProvider,
            customDns = incomingSettings?.customDns?.trim() ?: currentSettings.customDns,
            mtu = incomingSettings?.mtu?.coerceIn(1280, 1500) ?: currentSettings.mtu,
            ipv6Block = incomingSettings?.ipv6Block ?: currentSettings.ipv6Block,
            quicBlock = incomingSettings?.quicBlock ?: currentSettings.quicBlock,
            tlsFragment = incomingSettings?.tlsFragment ?: currentSettings.tlsFragment,
            bypassLan = incomingSettings?.bypassLan ?: currentSettings.bypassLan,
            autoStartOnBoot = incomingSettings?.autoStartOnBoot ?: currentSettings.autoStartOnBoot,
            splitTunnelMode = incomingSettings?.splitTunnelMode?.let { SplitTunnelMode.fromWire(it) }
                ?: currentSettings.splitTunnelMode,
            desktopSplitTunnelApps = resolvedDesktopApps,
            androidSplitTunnelApps = resolvedAndroidApps
        )

        ImportedBackupResult(
            mergedSettings = merged,
            importedProxies = validProxies,
            skippedInvalidProxies = skipped
        )
    }
}
