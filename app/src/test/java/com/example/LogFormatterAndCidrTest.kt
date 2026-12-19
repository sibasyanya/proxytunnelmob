package com.example

import com.example.core.CidrRouteCalculator
import com.example.core.LogFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogFormatterAndCidrTest {

    @Test
    fun stripsAnsiCodesAndMasksPasswords() {
        val raw = "\u001B[32mINFO\u001B[0m connected with \"password\": \"MyPass123\" Proxy-Authorization: Basic dXNlcjpwYXNz"
        val sanitized = LogFormatter.sanitizeSecrets(raw, listOf("MyPass123", "extraSecret"))

        assertFalse(sanitized.contains("\u001B"))
        assertFalse(sanitized.contains("MyPass123"))
        assertFalse(sanitized.contains("dXNlcjpwYXNz"))
        assertTrue(sanitized.contains("INFO"))
        assertTrue(sanitized.contains("***"))
    }

    @Test
    fun formatsBytesSpeedAndLatencyWithSpaceBeforeUnits() {
        assertEquals("0 Б", LogFormatter.formatBytes(0L, isRussian = true))
        assertEquals("1.5 КБ", LogFormatter.formatBytes(1536L, isRussian = true))
        assertEquals("2.5 МБ", LogFormatter.formatBytes(2_621_440L, isRussian = true))
        assertEquals("140 КБ/с", LogFormatter.formatSpeed(143_360L, isRussian = true))
        assertEquals("15 мс", LogFormatter.formatLatency(15, isRussian = true))

        assertEquals("1.5 KB", LogFormatter.formatBytes(1536L, isRussian = false))
        assertEquals("140 KB/s", LogFormatter.formatSpeed(143_360L, isRussian = false))
        assertEquals("15 ms", LogFormatter.formatLatency(15, isRussian = false))
    }

    @Test
    fun excludesProxyIpAndPrivateLanSubnetsFromTunRoutes() {
        val proxyIp = "198.51.100.42"
        val routes = CidrRouteCalculator.computeIncludedIpv4Routes(
            bypassLan = true,
            excludedIpv4Host = proxyIp
        )

        assertTrue(routes.isNotEmpty())
        val proxyLong = CidrRouteCalculator.ipv4ToLong(proxyIp)!!
        val lanRouterLong = CidrRouteCalculator.ipv4ToLong("192.168.1.1")!!
        val publicCloudflareLong = CidrRouteCalculator.ipv4ToLong("1.1.1.1")!!

        fun isCovered(ip: Long): Boolean = routes.any { block ->
            val start = CidrRouteCalculator.ipv4ToLong(block.address)!!
            val count = 1L shl (32 - block.prefixLength)
            ip in start until (start + count)
        }

        // Proxy IP and private LAN router must NOT be routed into TUN
        assertFalse(isCovered(proxyLong))
        assertFalse(isCovered(lanRouterLong))
        // Public Internet IP MUST be routed into TUN
        assertTrue(isCovered(publicCloudflareLong))
    }
}
