package com.example

import com.example.core.VlessUriParser
import com.example.model.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VlessUriParserTest {

    @Test
    fun parsesStandard3xUiRealityShareUri() {
        val uri = "vless://b831381d-6324-4d53-ad4f-8cda48b30811@203.0.113.42:443" +
            "?type=tcp&security=reality&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789abcdef0" +
            "&fp=firefox&sni=www.microsoft.com&sid=a1b2c3d4&flow=xtls-rprx-vision#Germany%20VPS"

        val parsed = VlessUriParser.parse(uri).getOrThrow()

        assertEquals(ProxyProtocol.VLESS, parsed.protocol)
        assertEquals("Germany VPS", parsed.name)
        assertEquals("203.0.113.42", parsed.host)
        assertEquals(443, parsed.port)
        assertEquals("b831381d-6324-4d53-ad4f-8cda48b30811", parsed.vlessUuid)
        assertEquals("xtls-rprx-vision", parsed.vlessFlow)
        assertEquals("reality", parsed.vlessSecurity)
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWxYz0123456789abcdef0", parsed.realityPublicKey)
        assertEquals("a1b2c3d4", parsed.realityShortId)
        assertEquals("www.microsoft.com", parsed.realityServerName)
        assertEquals("firefox", parsed.realityFingerprint)
        assertEquals("tcp", parsed.vlessTransport)
    }

    @Test
    fun parsesIpv6AndWsTransportUri() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:8443" +
            "?type=ws&security=tls&sni=cdn.example.com&path=%2Fws&host=cdn.example.com#IPv6Node"

        val parsed = VlessUriParser.parse(uri).getOrThrow()

        assertEquals("2001:db8::1", parsed.host)
        assertEquals(8443, parsed.port)
        assertEquals("ws", parsed.vlessTransport)
        assertEquals("tls", parsed.vlessSecurity)
        assertEquals("/ws", parsed.vlessPath)
        assertEquals("cdn.example.com", parsed.vlessHost)
    }

    @Test
    fun rejectsMalformedVlessUri() {
        assertTrue(VlessUriParser.parse("socks5://1.2.3.4:1080").isFailure)
        assertTrue(VlessUriParser.parse("vless://not-a-uuid@1.2.3.4:443?security=reality&pbk=abc&sni=a.com").isFailure)
        assertTrue(VlessUriParser.parse("vless://b831381d-6324-4d53-ad4f-8cda48b30811@1.2.3.4:443?security=reality").isFailure)
    }
}
