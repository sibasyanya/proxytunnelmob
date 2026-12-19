package com.example.core

/**
 * RFC 5246 / RFC 8446 TLS ClientHello Record & TCP Segment Fragmenter.
 *
 * Splits the initial TLS ClientHello record into multiple valid TLS Handshake records
 * cutting directly across the SNI hostname (e.g. "i.inst" | "agram.com"), so DPI/TSPU
 * inspecting plaintext SNI inside unencrypted SOCKS5/HTTP tunnels cannot match the domain
 * in a single packet or TLS record.
 */
object TlsFragmenter {

    private const val TLS_CONTENT_HANDSHAKE = 0x16
    private const val TLS_HANDSHAKE_CLIENT_HELLO = 0x01
    private const val TLS_EXT_SERVER_NAME = 0x0000
    private const val MAX_CLIENT_HELLO_RECORD_LEN = 16_384

    /**
     * Returns true if [data] starts with a TLS Handshake record header (0x16 0x03 0x00..0x04).
     */
    fun isTlsHandshakePrefix(data: ByteArray): Boolean {
        if (data.size < 5) return false
        val contentType = data[0].toInt() and 0xFF
        val verMajor = data[1].toInt() and 0xFF
        val verMinor = data[2].toInt() and 0xFF
        return contentType == TLS_CONTENT_HANDSHAKE && verMajor == 0x03 && verMinor in 0x00..0x04
    }

    /**
     * Returns the expected total byte length of the first TLS record (`5 + recordLength`),
     * or -1 if [data] is not a valid TLS Handshake ClientHello prefix.
     */
    fun expectedFirstRecordTotalLength(data: ByteArray): Int {
        if (!isTlsHandshakePrefix(data)) return -1
        if (data.size >= 6 && (data[5].toInt() and 0xFF) != TLS_HANDSHAKE_CLIENT_HELLO) {
            return -1
        }
        val recordLen = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        if (recordLen <= 0 || recordLen > MAX_CLIENT_HELLO_RECORD_LEN) return -1
        return 5 + recordLen
    }

    /**
     * Splits a complete TLS ClientHello record into 2–3 RFC-valid TLS Handshake records
     * cutting right inside the SNI hostname if present. Any trailing bytes after the first
     * TLS record are preserved intact in a final chunk.
     *
     * If [data] is not a complete TLS ClientHello record, falls back to safe TCP-only
     * chunk slicing without modifying TLS headers.
     */
    fun fragmentClientHello(data: ByteArray): List<ByteArray> {
        val totalFirstRecord = expectedFirstRecordTotalLength(data)
        if (totalFirstRecord <= 0) {
            return listOf(data)
        }

        // Partial TLS record (didn't finish buffering): TCP-only split without altering TLS headers
        if (data.size < totalFirstRecord) {
            return splitRawTcpSlices(data)
        }

        val verMajor = data[1]
        val verMinor = data[2]
        val payload = data.copyOfRange(5, totalFirstRecord)
        if (payload.size < 16 || (payload[0].toInt() and 0xFF) != TLS_HANDSHAKE_CLIENT_HELLO) {
            return listOf(data)
        }

        val sniBounds = findSniHostnameBounds(payload)
        val splitPoints = buildList {
            if (sniBounds != null) {
                val (sniStart, sniEnd) = sniBounds
                val sniLen = sniEnd - sniStart
                // First split right before or early inside the SNI hostname, second split at its midpoint
                val cut1 = (sniStart + (sniLen / 3).coerceAtLeast(1)).coerceIn(1, payload.size - 1)
                val cut2 = (sniStart + ((sniLen * 2) / 3).coerceAtLeast(2)).coerceIn(1, payload.size - 1)
                add(cut1)
                if (cut2 > cut1) add(cut2)
            } else {
                // No SNI found: split after handshake header and at ~64 bytes
                add(5.coerceAtMost(payload.size - 1))
                if (payload.size > 64) add(64)
            }
        }.distinct().sorted().filter { it in 1 until payload.size }

        if (splitPoints.isEmpty()) {
            return listOf(data)
        }

        val fragments = mutableListOf<ByteArray>()
        var cursor = 0
        for (cut in splitPoints) {
            fragments.add(wrapTlsHandshakeRecord(verMajor, verMinor, payload, cursor, cut))
            cursor = cut
        }
        if (cursor < payload.size) {
            fragments.add(wrapTlsHandshakeRecord(verMajor, verMinor, payload, cursor, payload.size))
        }

        // Append any trailing records (e.g. ChangeCipherSpec / early data) verbatim
        if (data.size > totalFirstRecord) {
            fragments.add(data.copyOfRange(totalFirstRecord, data.size))
        }
        return fragments
    }

    /**
     * Locates the `[startInclusive, endExclusive)` range of the SNI hostname bytes
     * inside a TLS ClientHello handshake payload (offset 0 = handshake type 0x01).
     */
    internal fun findSniHostnameBounds(handshakePayload: ByteArray): Pair<Int, Int>? {
        val len = handshakePayload.size
        // Handshake header (4) + ClientVersion (2) + Random (32) = 38 bytes
        var pos = 38
        if (pos + 1 > len) return null

        // Session ID
        val sessionIdLen = handshakePayload[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > len) return null

        // Cipher Suites
        val cipherSuitesLen = readU16(handshakePayload, pos)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > len) return null

        // Compression Methods
        val compressionLen = handshakePayload[pos].toInt() and 0xFF
        pos += 1 + compressionLen
        if (pos + 2 > len) return null

        // Extensions
        val extensionsLen = readU16(handshakePayload, pos)
        pos += 2
        val extensionsEnd = (pos + extensionsLen).coerceAtMost(len)

        while (pos + 4 <= extensionsEnd) {
            val extType = readU16(handshakePayload, pos)
            val extLen = readU16(handshakePayload, pos + 2)
            val extDataStart = pos + 4
            val extDataEnd = (extDataStart + extLen).coerceAtMost(extensionsEnd)

            if (extType == TLS_EXT_SERVER_NAME && extDataStart + 5 <= extDataEnd) {
                val listLen = readU16(handshakePayload, extDataStart)
                var entryPos = extDataStart + 2
                val listEnd = (entryPos + listLen).coerceAtMost(extDataEnd)
                while (entryPos + 3 <= listEnd) {
                    val nameType = handshakePayload[entryPos].toInt() and 0xFF
                    val nameLen = readU16(handshakePayload, entryPos + 1)
                    val nameStart = entryPos + 3
                    val nameEnd = (nameStart + nameLen).coerceAtMost(listEnd)
                    if (nameType == 0 && nameEnd > nameStart) {
                        return nameStart to nameEnd
                    }
                    entryPos = nameEnd
                }
            }
            pos = extDataEnd
        }
        return null
    }

    private fun wrapTlsHandshakeRecord(
        verMajor: Byte,
        verMinor: Byte,
        payload: ByteArray,
        start: Int,
        end: Int
    ): ByteArray {
        val sliceLen = end - start
        val out = ByteArray(5 + sliceLen)
        out[0] = TLS_CONTENT_HANDSHAKE.toByte()
        out[1] = verMajor
        out[2] = verMinor
        out[3] = ((sliceLen ushr 8) and 0xFF).toByte()
        out[4] = (sliceLen and 0xFF).toByte()
        System.arraycopy(payload, start, out, 5, sliceLen)
        return out
    }

    private fun splitRawTcpSlices(data: ByteArray): List<ByteArray> {
        if (data.size <= 16) return listOf(data)
        val result = mutableListOf<ByteArray>()
        // Slice header + early SNI region into small segments, then send remainder
        val cut1 = 5
        val cut2 = (data.size / 3).coerceIn(cut1 + 1, 96.coerceAtMost(data.size - 1))
        result.add(data.copyOfRange(0, cut1))
        if (cut2 > cut1) {
            result.add(data.copyOfRange(cut1, cut2))
            result.add(data.copyOfRange(cut2, data.size))
        } else {
            result.add(data.copyOfRange(cut1, data.size))
        }
        return result
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}
