package com.example

import com.example.data.DesktopBackupCodec
import com.example.model.DnsProvider
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.SplitTunnelMode
import com.example.model.TunnelSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopBackupCodecTest {

    @Test
    fun importsDesktopJsonWithoutOverwritingLocalAndroidSplitApps() {
        val currentAndroidSettings = TunnelSettings(
            dnsProvider = DnsProvider.CLOUDFLARE,
            mtu = 1400,
            ipv6Block = true,
            quicBlock = true,
            bypassLan = true,
            splitTunnelMode = SplitTunnelMode.BLACKLIST,
            androidSplitTunnelApps = setOf("com.android.chrome", "ru.sberbankmobile")
        )

        // JSON exported from Windows desktop ProxyTunnel (has splitTunnelApps .exe, no androidSplitTunnelApps)
        val desktopJson = """
            {
              "version": "1.0.0",
              "exportedAt": "2026-12-18T10:00:00Z",
              "settings": {
                "dnsProvider": "quad9",
                "customDns": "",
                "mtu": 1360,
                "ipv6Block": true,
                "quicBlock": false,
                "bypassLan": true,
                "splitTunnelMode": "blacklist",
                "splitTunnelApps": ["chrome.exe", "discord.exe"]
              },
              "proxies": [
                {
                  "id": "nl-01",
                  "name": "Amsterdam SOCKS5",
                  "protocol": "socks5",
                  "host": "203.0.113.5",
                  "port": 1080,
                  "username": "user1",
                  "password": "secret"
                },
                {
                  "id": "de-02",
                  "name": "Frankfurt HTTP",
                  "protocol": "http",
                  "host": "proxy.de.example.com",
                  "port": 8080
                }
              ]
            }
        """.trimIndent()

        val result = DesktopBackupCodec.importFromJson(desktopJson, currentAndroidSettings).getOrThrow()

        assertEquals(2, result.importedProxies.size)
        assertEquals(0, result.skippedInvalidProxies)
        assertEquals(ProxyProtocol.SOCKS5, result.importedProxies[0].protocol)
        assertEquals("user1", result.importedProxies[0].username)
        assertEquals(ProxyProtocol.HTTP, result.importedProxies[1].protocol)

        val merged = result.mergedSettings
        assertEquals(DnsProvider.QUAD9, merged.dnsProvider)
        assertEquals(1360, merged.mtu)
        assertEquals(false, merged.quicBlock)
        // Desktop .exe list preserved
        assertEquals(listOf("chrome.exe", "discord.exe"), merged.desktopSplitTunnelApps)
        // Local Android split tunnel apps MUST NOT be wiped!
        assertEquals(setOf("com.android.chrome", "ru.sberbankmobile"), merged.androidSplitTunnelApps)
    }

    @Test
    fun roundTripsExportAndImportPreservingBothDesktopAndAndroidLists() {
        val settings = TunnelSettings(
            dnsProvider = DnsProvider.TCP,
            mtu = 1420,
            ipv6Block = true,
            quicBlock = true,
            bypassLan = true,
            autoStartOnBoot = true,
            splitTunnelMode = SplitTunnelMode.WHITELIST,
            desktopSplitTunnelApps = listOf("telegram.exe"),
            androidSplitTunnelApps = setOf("org.telegram.messenger")
        )
        val proxies = listOf(
            ProxyServer(
                id = "srv-1",
                name = "Primary",
                protocol = ProxyProtocol.SOCKS5,
                host = "198.51.100.7",
                port = 1080,
                username = "u",
                password = "p"
            )
        )

        val json = DesktopBackupCodec.exportToJson(
            settings = settings,
            proxies = proxies,
            exportedAtIso = "2026-12-18T12:00:00Z"
        )
        assertTrue(json.contains("\"splitTunnelApps\""))
        assertTrue(json.contains("\"androidSplitTunnelApps\""))

        val reimported = DesktopBackupCodec.importFromJson(json, TunnelSettings()).getOrThrow()
        assertEquals(DnsProvider.TCP, reimported.mergedSettings.dnsProvider)
        assertEquals(1420, reimported.mergedSettings.mtu)
        assertEquals(SplitTunnelMode.WHITELIST, reimported.mergedSettings.splitTunnelMode)
        assertEquals(listOf("telegram.exe"), reimported.mergedSettings.desktopSplitTunnelApps)
        assertEquals(setOf("org.telegram.messenger"), reimported.mergedSettings.androidSplitTunnelApps)
        assertEquals(1, reimported.importedProxies.size)
        assertEquals("Primary", reimported.importedProxies[0].name)
    }
}
