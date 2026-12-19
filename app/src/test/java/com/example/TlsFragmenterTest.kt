package com.example

import com.example.core.TlsFragmenter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class TlsFragmenterTest {

    private fun buildSyntheticClientHello(sniHost: String): ByteArray {
        val sniBytes = sniHost.toByteArray(Charsets.US_ASCII)
        // SNI extension payload: list_len (2) + name_type(0) (1) + name_len (2) + hostname
        val sniEntryLen = 1 + 2 + sniBytes.size
        val sniExtData = ByteArrayOutputStream().apply {
            write((sniEntryLen ushr 8) and 0xFF)
            write(sniEntryLen and 0xFF)
            write(0) // host_name
            write((sniBytes.size ushr 8) and 0xFF)
            write(sniBytes.size and 0xFF)
            write(sniBytes)
        }.toByteArray()

        val extensions = ByteArrayOutputStream().apply {
            // Extension 0x0000 (server_name)
            write(0x00); write(0x00)
            write((sniExtData.size ushr 8) and 0xFF)
            write(sniExtData.size and 0xFF)
            write(sniExtData)
            // Padding dummy extension 0x0015 (20 bytes)
            write(0x00); write(0x15)
            write(0x00); write(0x14)
            write(ByteArray(20) { 0x41 })
        }.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write(0x03); write(0x03) // TLS 1.2 legacy version
            write(ByteArray(32) { it.toByte() }) // Random
            write(0x00) // Session ID len = 0
            write(0x00); write(0x04) // Cipher suites len = 4
            write(0x13); write(0x01); write(0x13); write(0x02)
            write(0x01); write(0x00) // Compression methods
            write((extensions.size ushr 8) and 0xFF)
            write(extensions.size and 0xFF)
            write(extensions)
        }.toByteArray()

        val handshake = ByteArrayOutputStream().apply {
            write(0x01) // ClientHello
            write((body.size ushr 16) and 0xFF)
            write((body.size ushr 8) and 0xFF)
            write(body.size and 0xFF)
            write(body)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x16) // Handshake record
            write(0x03); write(0x01) // Record version TLS 1.0
            write((handshake.size ushr 8) and 0xFF)
            write(handshake.size and 0xFF)
            write(handshake)
        }.toByteArray()
    }

    @Test
    fun splitsInstagramSniAcrossMultipleValidTlsRecordsAndPreservesExactPayload() {
        val original = buildSyntheticClientHello("i.instagram.com")
        assertTrue(TlsFragmenter.isTlsHandshakePrefix(original))
        assertEquals(original.size, TlsFragmenter.expectedFirstRecordTotalLength(original))

        val fragments = TlsFragmenter.fragmentClientHello(original)
        assertTrue("Expected at least 3 fragmented TLS records", fragments.size >= 3)

        val reassembledPayload = ByteArrayOutputStream()
        for (frag in fragments) {
            assertTrue(frag.size > 5)
            assertEquals(0x16, frag[0].toInt() and 0xFF)
            assertEquals(0x03, frag[1].toInt() and 0xFF)
            assertEquals(0x01, frag[2].toInt() and 0xFF)
            val declaredLen = ((frag[3].toInt() and 0xFF) shl 8) or (frag[4].toInt() and 0xFF)
            assertEquals(frag.size - 5, declaredLen)

            // No single fragment should contain the full SNI hostname
            val ascii = String(frag, Charsets.ISO_8859_1)
            assertFalse("Fragment must not contain intact SNI domain", ascii.contains("instagram.com"))

            reassembledPayload.write(frag, 5, declaredLen)
        }

        val originalHandshakePayload = original.copyOfRange(5, original.size)
        assertArrayEquals(originalHandshakePayload, reassembledPayload.toByteArray())
    }

    @Test
    fun leavesNonTlsPayloadUntouched() {
        val plainHttp = "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray()
        assertFalse(TlsFragmenter.isTlsHandshakePrefix(plainHttp))
        val fragments = TlsFragmenter.fragmentClientHello(plainHttp)
        assertEquals(1, fragments.size)
        assertArrayEquals(plainHttp, fragments.first())
    }
}
