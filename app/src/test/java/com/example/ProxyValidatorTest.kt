package com.example

import com.example.data.ProxyValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyValidatorTest {

    @Test
    fun validatesHostsCorrectly() {
        assertTrue(ProxyValidator.isValidHost("198.51.100.1"))
        assertTrue(ProxyValidator.isValidHost("proxy.example.com"))
        assertTrue(ProxyValidator.isValidHost("sub-1.node.example.org"))
        assertTrue(ProxyValidator.isValidHost("2001:db8::1"))

        assertFalse(ProxyValidator.isValidHost(""))
        assertFalse(ProxyValidator.isValidHost("   "))
        assertFalse(ProxyValidator.isValidHost("http://proxy.example.com"))
        assertFalse(ProxyValidator.isValidHost("invalid host"))
        assertFalse(ProxyValidator.isValidHost("-bad.example.com"))
    }

    @Test
    fun validatesPortsAndForm() {
        assertTrue(ProxyValidator.isValidPort(1))
        assertTrue(ProxyValidator.isValidPort(1080))
        assertTrue(ProxyValidator.isValidPort(65535))
        assertFalse(ProxyValidator.isValidPort(0))
        assertFalse(ProxyValidator.isValidPort(-1))
        assertFalse(ProxyValidator.isValidPort(65536))

        val validForm = ProxyValidator.validateProxyForm("198.51.100.4", "1080")
        assertTrue(validForm.isValid)
        assertFalse(validForm.hostError)
        assertFalse(validForm.portError)
        assertEquals(1080, validForm.parsedPort)

        val badPort = ProxyValidator.validateProxyForm("example.com", "70000")
        assertFalse(badPort.isValid)
        assertFalse(badPort.hostError)
        assertTrue(badPort.portError)

        val badHost = ProxyValidator.validateProxyForm("socks5://1.2.3.4", "1080")
        assertFalse(badHost.isValid)
        assertTrue(badHost.hostError)
        assertFalse(badHost.portError)
    }

    @Test
    fun validatesMtuAndNormalizesDomains() {
        assertTrue(ProxyValidator.isValidMtu(1280))
        assertTrue(ProxyValidator.isValidMtu(1400))
        assertTrue(ProxyValidator.isValidMtu(1500))
        assertFalse(ProxyValidator.isValidMtu(1279))
        assertFalse(ProxyValidator.isValidMtu(1501))

        assertEquals("example.com", ProxyValidator.normalizeDomainPattern("https://Example.COM/path"))
        assertEquals(".ru", ProxyValidator.normalizeDomainPattern("  .RU  "))
    }
}
