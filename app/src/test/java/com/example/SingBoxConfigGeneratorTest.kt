package com.example

import com.example.core.SingBoxConfigGenerator
import com.example.model.DnsProvider
import com.example.model.DomainMatchType
import com.example.model.DomainRule
import com.example.model.DomainRuleAction
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.TunnelSettings
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingBoxConfigGeneratorTest {

    private val moshi = Moshi.Builder().build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val adapter = moshi.adapter<Map<String, Any>>(mapType)

    @Suppress("UNCHECKED_CAST")
    @Test
    fun generatesValidSingBoxV112Socks5ConfigWithOrderedRules() {
        val proxy = ProxyServer(
            id = "p1",
            name = "DE Node",
            protocol = ProxyProtocol.SOCKS5,
            host = "198.51.100.10",
            port = 1080,
            username = "alice",
            password = "superSecretPassword!"
        )
        val settings = TunnelSettings(
            dnsProvider = DnsProvider.TCP,
            mtu = 1400,
            ipv6Block = true,
            quicBlock = true,
            bypassLan = true
        )
        val domainRules = listOf(
            DomainRule(id = "d1", pattern = ".ru", matchType = DomainMatchType.SUFFIX, action = DomainRuleAction.DIRECT)
        )

        val json = SingBoxConfigGenerator.generate(
            proxy = proxy,
            settings = settings,
            domainRules = domainRules,
            redactPasswords = false
        )

        val root = adapter.fromJson(json)!!
        val dns = root["dns"] as Map<String, Any>
        val servers = dns["servers"] as List<Map<String, Any>>
        val remoteDns = servers.first { it["tag"] == "dns-remote" }
        val directDns = servers.first { it["tag"] == "dns-direct" }

        // Strict v1.12+: no deprecated "address" field in DNS servers
        assertFalse(remoteDns.containsKey("address"))
        assertFalse(directDns.containsKey("address"))
        assertEquals("tcp", remoteDns["type"])
        assertEquals("1.1.1.1", remoteDns["server"])
        assertEquals("proxy", remoteDns["detour"])
        assertEquals("local", directDns["type"])
        assertEquals("ipv4_only", dns["strategy"])

        val inbounds = root["inbounds"] as List<Map<String, Any>>
        val tunInbound = inbounds.first { it["type"] == "tun" }
        assertEquals("gvisor", tunInbound["stack"])
        assertEquals(listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126"), tunInbound["address"])

        val route = root["route"] as Map<String, Any>
        assertEquals("dns-direct", route["default_domain_resolver"])

        val rules = route["rules"] as List<Map<String, Any>>
        // Verify exact required order
        assertEquals("sniff", rules[0]["action"])
        assertEquals("dns", rules[1]["protocol"])
        assertEquals("hijack-dns", rules[1]["action"])
        assertEquals(53.0, rules[2]["port"])
        assertEquals("hijack-dns", rules[2]["action"])
        assertEquals(true, rules[3]["ip_is_private"])
        assertEquals("direct", rules[3]["outbound"])
        assertEquals(listOf("198.51.100.10/32"), rules[4]["ip_cidr"])
        assertEquals("direct", rules[4]["outbound"])
        assertEquals(listOf("::/0"), rules[5]["ip_cidr"])
        assertEquals("reject", rules[5]["action"])
        assertEquals("quic", rules[6]["protocol"])
        assertEquals("reject", rules[6]["action"])
        assertEquals("udp", rules[7]["network"])
        assertEquals(443.0, rules[7]["port"])
        assertEquals("reject", rules[7]["action"])
        assertEquals(listOf(".ru"), rules[8]["domain_suffix"])
        assertEquals("direct", rules[8]["outbound"])
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun httpConnectRejectsAllUdpAndRedactsPasswordForDisplay() {
        val proxy = ProxyServer(
            id = "p2",
            name = "HTTP Proxy",
            protocol = ProxyProtocol.HTTP,
            host = "proxy.example.com",
            port = 8080,
            username = "bob",
            password = "TopSecret999"
        )
        val settings = TunnelSettings(
            dnsProvider = DnsProvider.CLOUDFLARE,
            ipv6Block = false,
            quicBlock = false,
            bypassLan = false
        )

        val redactedJson = SingBoxConfigGenerator.generate(
            proxy = proxy,
            settings = settings,
            redactPasswords = true
        )

        assertFalse(redactedJson.contains("TopSecret999"))
        assertTrue(redactedJson.contains("\"password\": \"***\""))

        val root = adapter.fromJson(redactedJson)!!
        val route = root["route"] as Map<String, Any>
        val rules = route["rules"] as List<Map<String, Any>>

        // Proxy domain routed direct
        assertTrue(rules.any { it["domain"] == listOf("proxy.example.com") && it["outbound"] == "direct" })
        // HTTP proxy forces QUIC + UDP 443 + all UDP reject
        assertTrue(rules.any { it["protocol"] == "quic" && it["action"] == "reject" })
        assertTrue(rules.any { it["network"] == "udp" && it["port"] == null && it["action"] == "reject" })
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun generatesValidVlessRealityOutboundAndTlsFragmentRule() {
        val vlessProxy = ProxyServer(
            id = "v1",
            name = "FI VPS",
            protocol = ProxyProtocol.VLESS,
            host = "198.51.100.77",
            port = 443,
            vlessUuid = "b831381d-6324-4d53-ad4f-8cda48b30811",
            vlessFlow = "xtls-rprx-vision",
            vlessSecurity = "reality",
            realityPublicKey = "SecretRealityPublicKeyValue123456",
            realityShortId = "a1b2c3d4",
            realityServerName = "www.microsoft.com",
            realityFingerprint = "chrome"
        )
        val settings = TunnelSettings(
            tlsFragment = true,
            ipv6Block = true,
            quicBlock = false
        )

        val rawJson = SingBoxConfigGenerator.generate(vlessProxy, settings, redactPasswords = false)
        val root = adapter.fromJson(rawJson)!!

        val inbounds = root["inbounds"] as List<Map<String, Any>>
        assertTrue(inbounds.any { it["tag"] == "local-socks" && it["listen"] == "127.0.0.1" })

        val outbounds = root["outbounds"] as List<Map<String, Any>>
        val proxyOut = outbounds.first { it["tag"] == "proxy" }
        assertEquals("vless", proxyOut["type"])
        assertEquals("b831381d-6324-4d53-ad4f-8cda48b30811", proxyOut["uuid"])
        assertEquals("xtls-rprx-vision", proxyOut["flow"])
        assertEquals("xudp", proxyOut["packet_encoding"])

        val tls = proxyOut["tls"] as Map<String, Any>
        assertEquals(true, tls["enabled"])
        assertEquals("www.microsoft.com", tls["server_name"])
        val reality = tls["reality"] as Map<String, Any>
        assertEquals(true, reality["enabled"])
        assertEquals("SecretRealityPublicKeyValue123456", reality["public_key"])
        assertEquals("a1b2c3d4", reality["short_id"])

        val route = root["route"] as Map<String, Any>
        val rules = route["rules"] as List<Map<String, Any>>
        assertTrue(
            rules.any {
                it["protocol"] == "tls" &&
                    it["action"] == "route-options" &&
                    it["tls_fragment"] == true &&
                    it["tls_record_fragment"] == true
            }
        )

        // Verify redaction hides UUID and Reality public key
        val redacted = SingBoxConfigGenerator.generate(vlessProxy, settings, redactPasswords = true)
        assertFalse(redacted.contains("b831381d-6324-4d53-ad4f-8cda48b30811"))
        assertFalse(redacted.contains("SecretRealityPublicKeyValue123456"))
    }
}
