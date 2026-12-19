package com.example.vpn

import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.example.core.ProxySocketConnector
import com.example.core.SingBoxConfigGenerator
import com.example.core.TlsFragmenter
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.TunnelSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Production-grade pure-Kotlin userspace TUN engine over SOCKS5 / HTTP CONNECT.
 *
 * Key reliability features:
 * - Strictly ordered per-session TCP stream reassembly + FIFO writer channel (fixes TLS 1.3
 *   post-quantum ML-KEM multi-packet ClientHello used by Chrome, Google Gemini, and ChatGPT).
 * - Advertises explicit TCP MSS option in SYN-ACK and honors client Window Scaling & flow control
 *   with an unacknowledged segment retransmission queue (prevents TUN buffer overflows on large transfers).
 * - Suppresses DNS AAAA queries when IPv6 blocking is active and rejects IPv6 TCP/UDP with immediate
 *   TCPv6 RST / ICMPv6 Unreachable for <1 ms Happy Eyeballs IPv4 fallback.
 * - Rejects blocked QUIC (UDP 443) with ICMPv4 Port Unreachable so Cronet/Chrome switches to TCP immediately.
 * - Computes full RFC-compliant IPv4, TCP, UDP, ICMPv4, TCPv6, and ICMPv6 checksums.
 */
class KotlinTunEngine(
    private val vpnService: VpnService,
    private val tunFd: ParcelFileDescriptor,
    private val proxy: ProxyServer,
    private val settings: TunnelSettings,
    private val onLog: (String, String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tunWriteLock = Any()
    private val ipIdCounter = AtomicInteger(1)
    private val tcpSessions = ConcurrentHashMap<SessionKey, TcpSession>()
    private val reaperWakeSignal = Channel<Unit>(Channel.CONFLATED)

    private data class CachedDnsEntry(
        val responseBytes: ByteArray,
        val expiresAtMs: Long
    )
    private val dnsCacheLock = Any()
    private val dnsCache = object : LinkedHashMap<String, CachedDnsEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDnsEntry>?): Boolean =
            size > MAX_DNS_CACHE_ENTRIES
    }

    private val totalTxBytes = AtomicLong(0L)
    private val totalRxBytes = AtomicLong(0L)

    private var readerJob: Job? = null
    private var reaperJob: Job? = null
    private var tunOut: FileOutputStream? = null

    private val effectiveMtu: Int = settings.mtu.coerceIn(1280, 1500)
    private val advertisedMss: Int = (effectiveMtu - 40).coerceIn(536, 1460)

    data class SessionKey(
        val srcIp: Int,
        val srcPort: Int,
        val dstIp: Int,
        val dstPort: Int
    )

    private data class UnackedSegment(
        val seq: Long,
        val payload: ByteArray,
        var lastSentMs: Long,
        var retries: Int = 0
    ) {
        val endSeq: Long get() = (seq + payload.size.toLong()) and 0xFFFFFFFFL
    }

    private class TcpSession(
        val key: SessionKey,
        val initialServerSeq: Long,
        @Volatile var expectedClientSeq: Long,
        @Volatile var serverSeq: Long,
        @Volatile var clientAckedSeq: Long,
        @Volatile var clientWindowScale: Int,
        @Volatile var clientWindow: Int,
        @Volatile var established: Boolean = false,
        @Volatile var socket: Socket? = null,
        @Volatile var lastActivityMs: Long = System.currentTimeMillis(),
        @Volatile var dupAckCount: Int = 0,
        @Volatile var lastDupAckSeq: Long = -1L,
        val closed: AtomicBoolean = AtomicBoolean(false),
        val txChannel: Channel<ByteArray> = Channel(Channel.UNLIMITED),
        val outOfOrderLock: Any = Any(),
        val outOfOrderBuf: TreeMap<Long, ByteArray> = TreeMap { a, b -> seqDiff(a, b) },
        val txWindowLock: Any = Any(),
        val unacked: ArrayDeque<UnackedSegment> = ArrayDeque(),
        @Volatile var windowSignal: CompletableDeferred<Unit> = CompletableDeferred()
    ) {
        fun inFlightBytes(): Int {
            synchronized(txWindowLock) {
                var sum = 0
                for (seg in unacked) sum += seg.payload.size
                return sum
            }
        }

        fun hasUnackedSegments(): Boolean {
            synchronized(txWindowLock) {
                return unacked.isNotEmpty()
            }
        }

        fun notifyWindowAvailable() {
            synchronized(txWindowLock) {
                if (!windowSignal.isCompleted) {
                    windowSignal.complete(Unit)
                }
            }
        }

        fun resetWindowSignal(): CompletableDeferred<Unit> {
            synchronized(txWindowLock) {
                if (windowSignal.isCompleted) {
                    windowSignal = CompletableDeferred()
                }
                return windowSignal
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val input = FileInputStream(tunFd.fileDescriptor)
        val output = FileOutputStream(tunFd.fileDescriptor)
        tunOut = output

        readerJob = scope.launch {
            val packet = ByteArray(effectiveMtu + 256)
            try {
                while (running.get() && isActive) {
                    val length = input.read(packet)
                    if (length <= 0) {
                        if (length < 0) break
                        continue
                    }
                    totalTxBytes.addAndGet(length.toLong())
                    handlePacket(packet, length)
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onLog("WARN", "TUN reader stopped: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                stop()
            }
        }

        // Event-driven adaptive retransmission + idle session cleanup loop:
        // - 0 CPU wakeups when no TCP sessions are open
        // - 500 ms interval only while unacknowledged server segments are in flight
        // - 15 s interval when all open sessions are quiescent
        reaperJob = scope.launch {
            while (running.get() && isActive) {
                if (tcpSessions.isEmpty()) {
                    reaperWakeSignal.receiveCatching().getOrNull() ?: break
                    continue
                }

                val now = System.currentTimeMillis()
                var anyUnacked = false
                for (session in tcpSessions.values) {
                    if (session.closed.get()) continue
                    if (now - session.lastActivityMs > SESSION_IDLE_TIMEOUT_MS) {
                        closeSession(session.key, sendRst = false)
                        continue
                    }
                    if (session.hasUnackedSegments()) {
                        anyUnacked = true
                        checkRetransmit(session, now)
                    }
                }

                if (tcpSessions.isEmpty()) continue
                val sleepMs = if (anyUnacked) 500L else 15_000L
                withTimeoutOrNull(sleepMs) {
                    reaperWakeSignal.receive()
                }
            }
        }
    }

    fun getTotalTxBytes(): Long = totalTxBytes.get()
    fun getTotalRxBytes(): Long = totalRxBytes.get()

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        readerJob?.cancel()
        reaperJob?.cancel()
        reaperWakeSignal.close()
        tcpSessions.values.forEach { session ->
            session.closed.set(true)
            session.txChannel.close()
            session.notifyWindowAvailable()
            runCatching { session.socket?.close() }
        }
        tcpSessions.clear()
        synchronized(dnsCacheLock) { dnsCache.clear() }
        runCatching { tunOut?.close() }
        tunOut = null
        scope.cancel()
    }

    private fun handlePacket(packet: ByteArray, length: Int) {
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version == 6) {
            // IPv4-only fallback engine: reject IPv6 immediately so Happy Eyeballs falls back to IPv4 in <1 ms
            rejectIpv6Packet(packet, length)
            return
        }
        if (version != 4 || length < 20) return

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl) return

        val protocol = packet[9].toInt() and 0xFF
        val srcIp = readInt(packet, 12)
        val dstIp = readInt(packet, 16)

        when (protocol) {
            17 -> handleUdpPacket(packet, ihl, length, srcIp, dstIp)
            6 -> handleTcpPacket(packet, ihl, length, srcIp, dstIp)
        }
    }

    // -------------------------------------------------------------------------
    // IPv6 Instant Reject (forces <1 ms Happy Eyeballs IPv4 fallback)
    // -------------------------------------------------------------------------

    private fun rejectIpv6Packet(packet: ByteArray, length: Int) {
        if (length < 40) return
        val nextHeader = packet[6].toInt() and 0xFF
        val srcIp6 = packet.copyOfRange(8, 24)
        val dstIp6 = packet.copyOfRange(24, 40)

        if (nextHeader == 6 && length >= 60) {
            // Send immediate TCPv6 RST so connect() fails in <1 ms instead of stalling
            val srcPort = readUnsignedShort(packet, 40)
            val dstPort = readUnsignedShort(packet, 42)
            val seq = readUnsignedInt(packet, 44)
            val flags = packet[53].toInt() and 0xFF
            if ((flags and 0x04) != 0) return // Don't reply to RST
            val ack = (seq + 1L) and 0xFFFFFFFFL
            val rst = buildIpv6TcpRst(dstIp6, srcIp6, dstPort, srcPort, ack)
            writeToTun(rst)
        } else if (nextHeader != 58) {
            // Send ICMPv6 Destination Unreachable (Type 1, Code 1 - Admin Prohibited)
            val icmp = buildIpv6Unreachable(dstIp6, srcIp6, packet, length)
            writeToTun(icmp)
        }
    }

    private fun buildIpv6TcpRst(
        srcIp6: ByteArray,
        dstIp6: ByteArray,
        srcPort: Int,
        dstPort: Int,
        ackNum: Long
    ): ByteArray {
        val buf = ByteBuffer.allocate(60)
        // IPv6 Header (40 bytes)
        buf.putInt(0x60000000)
        buf.putShort(20.toShort()) // payload length
        buf.put(6.toByte()) // TCP
        buf.put(64.toByte()) // hop limit
        buf.put(srcIp6)
        buf.put(dstIp6)
        // TCP Header (20 bytes)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(0)
        buf.putInt(ackNum.toInt())
        buf.put(0x50.toByte())
        buf.put(0x14.toByte()) // RST + ACK
        buf.putShort(0)
        buf.putShort(0)
        buf.putShort(0)

        val bytes = buf.array()
        val csum = computeIpv6UpperChecksum(srcIp6, dstIp6, 6, bytes, 40, 20)
        bytes[56] = ((csum ushr 8) and 0xFF).toByte()
        bytes[57] = (csum and 0xFF).toByte()
        return bytes
    }

    private fun buildIpv6Unreachable(
        srcIp6: ByteArray,
        dstIp6: ByteArray,
        original: ByteArray,
        origLen: Int
    ): ByteArray {
        val quoteLen = origLen.coerceAtMost(128)
        val icmpLen = 8 + quoteLen
        val buf = ByteBuffer.allocate(40 + icmpLen)
        buf.putInt(0x60000000)
        buf.putShort(icmpLen.toShort())
        buf.put(58.toByte()) // ICMPv6
        buf.put(64.toByte())
        buf.put(srcIp6)
        buf.put(dstIp6)
        buf.put(1.toByte()) // Type 1: Destination Unreachable
        buf.put(1.toByte()) // Code 1: Administratively Prohibited
        buf.putShort(0) // Checksum placeholder
        buf.putInt(0) // Unused
        buf.put(original, 0, quoteLen)

        val bytes = buf.array()
        val csum = computeIpv6UpperChecksum(srcIp6, dstIp6, 58, bytes, 40, icmpLen)
        bytes[42] = ((csum ushr 8) and 0xFF).toByte()
        bytes[43] = (csum and 0xFF).toByte()
        return bytes
    }

    // -------------------------------------------------------------------------
    // UDP: DNS-over-TCP + AAAA Filtering + Instant QUIC Rejection
    // -------------------------------------------------------------------------

    private fun handleUdpPacket(
        packet: ByteArray,
        ihl: Int,
        length: Int,
        srcIp: Int,
        dstIp: Int
    ) {
        if (length < ihl + 8) return
        val srcPort = readUnsignedShort(packet, ihl)
        val dstPort = readUnsignedShort(packet, ihl + 2)
        val payloadOffset = ihl + 8
        val payloadLen = length - payloadOffset
        if (payloadLen <= 0) return

        // Reject QUIC / UDP 443 immediately with ICMP Port Unreachable for instant TCP fallback
        if (dstPort == 443 && (settings.quicBlock || proxy.protocol == ProxyProtocol.HTTP)) {
            val icmp = buildIpv4PortUnreachable(dstIp, srcIp, packet, length)
            writeToTun(icmp)
            return
        }

        // Intercept DNS port 53
        if (dstPort == 53) {
            val dnsQuery = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            // When IPv6 blocking is enabled, immediately return empty NOERROR for AAAA (type 28) queries
            if (settings.ipv6Block && isDnsAaaaQuery(dnsQuery)) {
                val emptyResp = buildEmptyDnsNoErrorResponse(dnsQuery)
                if (emptyResp != null) {
                    val udpPacket = buildIpv4UdpPacket(dstIp, srcIp, 53, srcPort, emptyResp)
                    writeToTun(udpPacket)
                    return
                }
            }

            // Serve from bounded in-memory DNS cache to avoid redundant SOCKS5 TCP connections & radio wakeups
            val cacheKey = extractDnsCacheKey(dnsQuery)
            if (cacheKey != null) {
                val cached = getCachedDnsResponse(cacheKey, dnsQuery)
                if (cached != null) {
                    val udpPacket = buildIpv4UdpPacket(dstIp, srcIp, 53, srcPort, cached)
                    writeToTun(udpPacket)
                    return
                }
            }

            val dnsServerIp = SingBoxConfigGenerator.resolveDnsTargetIp(settings)
            scope.launch {
                forwardDnsOverTcp(
                    clientIp = srcIp,
                    clientPort = srcPort,
                    requestedDnsIp = dstIp,
                    primaryDnsIp = dnsServerIp,
                    dnsPayload = dnsQuery,
                    cacheKey = cacheKey
                )
            }
        }
    }

    private fun extractDnsCacheKey(dns: ByteArray): String? {
        if (dns.size < 17) return null
        val qdCount = readUnsignedShort(dns, 4)
        if (qdCount != 1) return null
        val sb = StringBuilder(48)
        var pos = 12
        while (pos < dns.size) {
            val labelLen = dns[pos].toInt() and 0xFF
            if (labelLen == 0) {
                pos++
                break
            }
            if ((labelLen and 0xC0) != 0 || pos + 1 + labelLen > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until labelLen) {
                sb.append((dns[pos + 1 + i].toInt() and 0xFF).toChar().lowercaseChar())
            }
            pos += 1 + labelLen
        }
        if (pos + 4 > dns.size) return null
        val qType = readUnsignedShort(dns, pos)
        val qClass = readUnsignedShort(dns, pos + 2)
        sb.append('|').append(qType).append('|').append(qClass)
        return sb.toString()
    }

    private fun getCachedDnsResponse(cacheKey: String, query: ByteArray): ByteArray? {
        val now = System.currentTimeMillis()
        val template = synchronized(dnsCacheLock) {
            val entry = dnsCache[cacheKey] ?: return null
            if (now >= entry.expiresAtMs) {
                dnsCache.remove(cacheKey)
                return null
            }
            entry.responseBytes
        }
        if (template.size < 12 || query.size < 2) return null
        val reply = template.copyOf()
        // Patch the 2-byte DNS Transaction ID to match the current query
        reply[0] = query[0]
        reply[1] = query[1]
        return reply
    }

    private fun putCachedDnsResponse(cacheKey: String, response: ByteArray) {
        if (response.size < 12) return
        val rcode = response[3].toInt() and 0x0F
        val anCount = readUnsignedShort(response, 6)
        if (rcode != 0 || anCount <= 0) return
        val ttlMs = 60_000L
        synchronized(dnsCacheLock) {
            dnsCache[cacheKey] = CachedDnsEntry(
                responseBytes = response.copyOf(),
                expiresAtMs = System.currentTimeMillis() + ttlMs
            )
        }
    }

    private fun isDnsAaaaQuery(dns: ByteArray): Boolean {
        if (dns.size < 17) return false
        val qdCount = readUnsignedShort(dns, 4)
        if (qdCount != 1) return false
        var pos = 12
        while (pos < dns.size) {
            val labelLen = dns[pos].toInt() and 0xFF
            if (labelLen == 0) {
                pos++
                break
            }
            if ((labelLen and 0xC0) != 0) return false
            pos += 1 + labelLen
        }
        if (pos + 4 > dns.size) return false
        val qType = readUnsignedShort(dns, pos)
        return qType == 28 // AAAA
    }

    private fun buildEmptyDnsNoErrorResponse(query: ByteArray): ByteArray? {
        if (query.size < 12) return null
        val resp = query.copyOf()
        // QR=1, keep OPCODE/RD, RA=1, RCODE=0 (NOERROR)
        resp[2] = ((resp[2].toInt() and 0x79) or 0x80).toByte()
        resp[3] = 0x80.toByte()
        // ANCOUNT=0, NSCOUNT=0, ARCOUNT=0 (strip EDNS OPT section if present)
        var pos = 12
        while (pos < query.size) {
            val len = query[pos].toInt() and 0xFF
            if (len == 0) {
                pos++
                break
            }
            pos += 1 + len
        }
        val endOfQuestion = pos + 4
        if (endOfQuestion > query.size) return null
        val trimmed = resp.copyOf(endOfQuestion)
        trimmed[6] = 0; trimmed[7] = 0
        trimmed[8] = 0; trimmed[9] = 0
        trimmed[10] = 0; trimmed[11] = 0
        return trimmed
    }

    private fun forwardDnsOverTcp(
        clientIp: Int,
        clientPort: Int,
        requestedDnsIp: Int,
        primaryDnsIp: String,
        dnsPayload: ByteArray,
        cacheKey: String?
    ) {
        val candidates = if (primaryDnsIp == "8.8.8.8") {
            listOf("8.8.8.8", "1.1.1.1")
        } else {
            listOf(primaryDnsIp, "8.8.8.8")
        }
        for (targetDns in candidates) {
            try {
                val socket = ProxySocketConnector.openTunnel(
                    proxy = proxy,
                    targetHost = targetDns,
                    targetPort = 53,
                    connectTimeoutMs = 4500,
                    readTimeoutMs = 4500,
                    protectSocket = { vpnService.protect(it) }
                )
                socket.use { s ->
                    val dos = DataOutputStream(s.getOutputStream())
                    val dis = DataInputStream(s.getInputStream())
                    dos.writeShort(dnsPayload.size)
                    dos.write(dnsPayload)
                    dos.flush()

                    val respLen = dis.readUnsignedShort()
                    if (respLen in 12..4096) {
                        val respBytes = ByteArray(respLen)
                        dis.readFully(respBytes)
                        if (cacheKey != null) {
                            putCachedDnsResponse(cacheKey, respBytes)
                        }
                        val udpPacket = buildIpv4UdpPacket(
                            srcIp = requestedDnsIp,
                            dstIp = clientIp,
                            srcPort = 53,
                            dstPort = clientPort,
                            payload = respBytes
                        )
                        writeToTun(udpPacket)
                        return
                    }
                }
            } catch (_: Exception) {
                // Try fallback resolver
            }
        }
    }

    // -------------------------------------------------------------------------
    // Ordered TCP State Machine with Reassembly, MSS, Windowing & Retransmit
    // -------------------------------------------------------------------------

    private fun handleTcpPacket(
        packet: ByteArray,
        ihl: Int,
        length: Int,
        srcIp: Int,
        dstIp: Int
    ) {
        if (length < ihl + 20) return
        val srcPort = readUnsignedShort(packet, ihl)
        val dstPort = readUnsignedShort(packet, ihl + 2)
        val seqNum = readUnsignedInt(packet, ihl + 4)
        val ackNum = readUnsignedInt(packet, ihl + 8)
        val dataOffset = ((packet[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        if (dataOffset < 20 || length < ihl + dataOffset) return

        val flags = packet[ihl + 13].toInt() and 0xFF
        val rawWindow = readUnsignedShort(packet, ihl + 14)
        val isSyn = (flags and 0x02) != 0
        val isAck = (flags and 0x10) != 0
        val isFin = (flags and 0x01) != 0
        val isRst = (flags and 0x04) != 0

        val payloadOffset = ihl + dataOffset
        val payloadLen = length - payloadOffset
        val key = SessionKey(srcIp, srcPort, dstIp, dstPort)

        if (isRst) {
            closeSession(key, sendRst = false)
            return
        }

        if (isSyn && !isAck) {
            val existing = tcpSessions[key]
            if (existing != null && !existing.closed.get()) {
                // Retransmitted SYN: do NOT kill an active/connecting upstream tunnel
                if (existing.established && existing.expectedClientSeq == ((seqNum + 1L) and 0xFFFFFFFFL)) {
                    sendTcpSynAck(existing)
                }
                return
            }

            val winScale = parseWindowScaleOption(packet, ihl + 20, dataOffset - 20)
            val initialServerSeq = ((System.nanoTime() and 0x7FFFFFFFL) + 1000L) and 0xFFFFFFFFL
            val nextServerSeq = (initialServerSeq + 1L) and 0xFFFFFFFFL
            val session = TcpSession(
                key = key,
                initialServerSeq = initialServerSeq,
                expectedClientSeq = (seqNum + 1L) and 0xFFFFFFFFL,
                serverSeq = nextServerSeq,
                clientAckedSeq = nextServerSeq,
                clientWindowScale = winScale,
                clientWindow = (rawWindow shl winScale).coerceAtLeast(16384)
            )
            tcpSessions[key] = session
            reaperWakeSignal.trySend(Unit)
            scope.launch {
                establishAndRelayTcp(session)
            }
            return
        }

        val session = tcpSessions[key] ?: return
        if (session.closed.get()) return
        session.lastActivityMs = System.currentTimeMillis()

        // Process ACK & flow-control window updates
        if (isAck) {
            processClientAck(session, ackNum, rawWindow)
        }

        // Process incoming client payload with strict sequence ordering & reassembly
        if (payloadLen > 0) {
            val data = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            deliverOrderedClientPayload(session, seqNum, data)
        }

        if (isFin) {
            val finSeq = (seqNum + payloadLen.toLong()) and 0xFFFFFFFFL
            if (seqDiff(finSeq, session.expectedClientSeq) == 0) {
                session.expectedClientSeq = (finSeq + 1L) and 0xFFFFFFFFL
                session.txChannel.close()
                sendTcpControl(session, flags = 0x10) // ACK client FIN
                runCatching { session.socket?.shutdownOutput() }
            }
        }
    }

    private fun processClientAck(session: TcpSession, ackNum: Long, rawWindow: Int) {
        val scaledWindow = (rawWindow shl session.clientWindowScale).coerceAtMost(256 * 1024)
        session.clientWindow = scaledWindow

        var fastRetransmitSeg: UnackedSegment? = null
        synchronized(session.txWindowLock) {
            val advance = seqDiff(ackNum, session.clientAckedSeq)
            if (advance > 0) {
                session.clientAckedSeq = ackNum
                session.dupAckCount = 0
                session.lastDupAckSeq = -1L
                while (session.unacked.isNotEmpty() &&
                    seqDiff(session.unacked.first().endSeq, ackNum) <= 0
                ) {
                    session.unacked.removeFirst()
                }
                session.notifyWindowAvailable()
            } else if (advance == 0 && session.unacked.isNotEmpty()) {
                if (ackNum == session.lastDupAckSeq) {
                    session.dupAckCount++
                } else {
                    session.lastDupAckSeq = ackNum
                    session.dupAckCount = 1
                }
                if (session.dupAckCount == 3) {
                    fastRetransmitSeg = session.unacked.firstOrNull()
                    session.dupAckCount = 0
                }
            }
        }

        fastRetransmitSeg?.let { seg ->
            seg.lastSentMs = System.currentTimeMillis()
            val pkt = buildIpv4TcpPacket(
                srcIp = session.key.dstIp,
                dstIp = session.key.srcIp,
                srcPort = session.key.dstPort,
                dstPort = session.key.srcPort,
                seq = seg.seq,
                ack = session.expectedClientSeq,
                flags = 0x18,
                payload = seg.payload
            )
            writeToTun(pkt)
        }
    }

    private fun deliverOrderedClientPayload(session: TcpSession, seqNum: Long, data: ByteArray) {
        synchronized(session.outOfOrderLock) {
            val expected = session.expectedClientSeq
            val diff = seqDiff(seqNum, expected)
            if (diff == 0) {
                // Exact next expected segment
                session.txChannel.trySend(data)
                session.expectedClientSeq = (expected + data.size.toLong()) and 0xFFFFFFFFL
                drainOutOfOrder(session)
            } else if (diff < 0) {
                // Duplicate or partially overlapping retransmit
                val overlap = -diff
                if (overlap < data.size) {
                    val fresh = data.copyOfRange(overlap, data.size)
                    session.txChannel.trySend(fresh)
                    session.expectedClientSeq = (expected + fresh.size.toLong()) and 0xFFFFFFFFL
                    drainOutOfOrder(session)
                }
            } else {
                // Future out-of-order segment: buffer up to 32 segments
                if (session.outOfOrderBuf.size < 32 && !session.outOfOrderBuf.containsKey(seqNum)) {
                    session.outOfOrderBuf[seqNum] = data
                }
            }
        }
        // Immediately ACK current cumulative expectedClientSeq
        sendTcpControl(session, flags = 0x10)
    }

    private fun drainOutOfOrder(session: TcpSession) {
        while (session.outOfOrderBuf.isNotEmpty()) {
            val firstKey = session.outOfOrderBuf.firstKey()
            val diff = seqDiff(firstKey, session.expectedClientSeq)
            if (diff > 0) break
            val segData = session.outOfOrderBuf.remove(firstKey) ?: break
            if (diff == 0) {
                session.txChannel.trySend(segData)
                session.expectedClientSeq = (session.expectedClientSeq + segData.size.toLong()) and 0xFFFFFFFFL
            } else {
                val overlap = -diff
                if (overlap < segData.size) {
                    val fresh = segData.copyOfRange(overlap, segData.size)
                    session.txChannel.trySend(fresh)
                    session.expectedClientSeq = (session.expectedClientSeq + fresh.size.toLong()) and 0xFFFFFFFFL
                }
            }
        }
    }

    private suspend fun establishAndRelayTcp(session: TcpSession) {
        val targetIp = intToIpv4(session.key.dstIp)
        var writerJob: Job? = null
        try {
            val socket = ProxySocketConnector.openTunnel(
                proxy = proxy,
                targetHost = targetIp,
                targetPort = session.key.dstPort,
                connectTimeoutMs = 8000,
                readTimeoutMs = 8000,
                protectSocket = { vpnService.protect(it) }
            )
            if (session.closed.get() || !running.get()) {
                runCatching { socket.close() }
                return
            }
            // Clear handshake read timeout so long-lived push/messaging TCP streams (FCM, Telegram, WhatsApp)
            // are NOT RST-killed every 60 seconds (which otherwise causes battery-draining reconnect storms).
            runCatching {
                socket.soTimeout = 0
                socket.keepAlive = true
                socket.tcpNoDelay = true
            }
            session.socket = socket
            session.established = true

            // Send SYN-ACK with MSS option (serverSeq is already initialServerSeq + 1)
            sendTcpSynAck(session)

            // Single strictly ordered FIFO writer coroutine for client -> upstream proxy
            val outStream = socket.getOutputStream()
            writerJob = scope.launch {
                try {
                    var firstClientChunk = true
                    for (chunk in session.txChannel) {
                        if (session.closed.get()) break
                        if (firstClientChunk && settings.tlsFragment && TlsFragmenter.isTlsHandshakePrefix(chunk)) {
                            firstClientChunk = false
                            val expectedTotal = TlsFragmenter.expectedFirstRecordTotalLength(chunk)
                            val payloadToFragment = if (expectedTotal > chunk.size && expectedTotal <= 8192) {
                                val acc = ByteArrayOutputStream(expectedTotal)
                                acc.write(chunk)
                                while (acc.size() < expectedTotal && !session.closed.get()) {
                                    val next = withTimeoutOrNull(60L) {
                                        session.txChannel.receiveCatching().getOrNull()
                                    } ?: break
                                    acc.write(next)
                                }
                                acc.toByteArray()
                            } else {
                                chunk
                            }
                            val fragments = TlsFragmenter.fragmentClientHello(payloadToFragment)
                            for (i in fragments.indices) {
                                if (session.closed.get()) break
                                outStream.write(fragments[i])
                                outStream.flush()
                                if (i < fragments.lastIndex) {
                                    delay(3L)
                                }
                            }
                        } else {
                            firstClientChunk = false
                            outStream.write(chunk)
                            outStream.flush()
                        }
                        session.lastActivityMs = System.currentTimeMillis()
                    }
                } catch (_: Exception) {
                    closeSession(session.key, sendRst = true)
                }
            }

            // Upstream proxy -> TUN reader with flow-control windowing
            val inStream = socket.getInputStream()
            val maxSegment = advertisedMss.coerceAtMost(1360)
            val buffer = ByteArray(maxSegment)
            while (!session.closed.get() && running.get()) {
                val read = inStream.read(buffer)
                if (read <= 0) break
                session.lastActivityMs = System.currentTimeMillis()
                val chunk = buffer.copyOf(read)
                sendPacedServerSegment(session, chunk)
            }

            // Graceful FIN + ACK when upstream closes cleanly
            if (!session.closed.get()) {
                sendTcpControl(session, flags = 0x11)
                session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL
            }
        } catch (_: Exception) {
            if (!session.closed.get()) {
                sendTcpControl(session, flags = 0x14) // RST + ACK
            }
        } finally {
            writerJob?.cancel()
            closeSession(session.key, sendRst = false)
        }
    }

    private suspend fun sendPacedServerSegment(session: TcpSession, payload: ByteArray) {
        // Respect client advertised window and cap in-flight bytes to prevent TUN buffer drops
        while (!session.closed.get() && running.get()) {
            val windowCap = session.clientWindow.coerceIn(4096, 65536)
            if (session.inFlightBytes() + payload.size <= windowCap) break
            val waiter = session.resetWindowSignal()
            withTimeoutOrNull(40L) {
                waiter.await()
            }
        }
        if (session.closed.get()) return

        val segSeq: Long
        var becameNonEmpty = false
        synchronized(session.txWindowLock) {
            becameNonEmpty = session.unacked.isEmpty()
            segSeq = session.serverSeq
            session.serverSeq = (session.serverSeq + payload.size.toLong()) and 0xFFFFFFFFL
            session.unacked.addLast(
                UnackedSegment(
                    seq = segSeq,
                    payload = payload,
                    lastSentMs = System.currentTimeMillis()
                )
            )
        }
        if (becameNonEmpty) {
            reaperWakeSignal.trySend(Unit)
        }

        val packet = buildIpv4TcpPacket(
            srcIp = session.key.dstIp,
            dstIp = session.key.srcIp,
            srcPort = session.key.dstPort,
            dstPort = session.key.srcPort,
            seq = segSeq,
            ack = session.expectedClientSeq,
            flags = 0x18, // PSH + ACK
            payload = payload
        )
        writeToTun(packet)
    }

    private fun checkRetransmit(session: TcpSession, now: Long) {
        var toResend: UnackedSegment? = null
        var tooManyRetries = false
        synchronized(session.txWindowLock) {
            val head = session.unacked.firstOrNull() ?: return
            val rto = (500L shl head.retries.coerceAtMost(4)).coerceAtMost(8000L)
            if (now - head.lastSentMs >= rto) {
                if (head.retries >= 6) {
                    tooManyRetries = true
                } else {
                    head.retries++
                    head.lastSentMs = now
                    toResend = head
                }
            }
        }
        if (tooManyRetries) {
            closeSession(session.key, sendRst = true)
            return
        }
        toResend?.let { seg ->
            val pkt = buildIpv4TcpPacket(
                srcIp = session.key.dstIp,
                dstIp = session.key.srcIp,
                srcPort = session.key.dstPort,
                dstPort = session.key.srcPort,
                seq = seg.seq,
                ack = session.expectedClientSeq,
                flags = 0x18,
                payload = seg.payload
            )
            writeToTun(pkt)
        }
    }

    private fun parseWindowScaleOption(packet: ByteArray, optStart: Int, optLen: Int): Int {
        var i = optStart
        val end = (optStart + optLen).coerceAtMost(packet.size)
        while (i < end) {
            val kind = packet[i].toInt() and 0xFF
            if (kind == 0) break // End of options
            if (kind == 1) {
                i++ // NOP
                continue
            }
            if (i + 1 >= end) break
            val len = packet[i + 1].toInt() and 0xFF
            if (len < 2 || i + len > end) break
            if (kind == 3 && len == 3) {
                return (packet[i + 2].toInt() and 0xFF).coerceIn(0, 14)
            }
            i += len
        }
        return 0
    }

    private fun sendTcpSynAck(session: TcpSession) {
        val packet = buildIpv4TcpSynAckWithMss(
            srcIp = session.key.dstIp,
            dstIp = session.key.srcIp,
            srcPort = session.key.dstPort,
            dstPort = session.key.srcPort,
            seq = session.initialServerSeq,
            ack = session.expectedClientSeq,
            mss = advertisedMss
        )
        writeToTun(packet)
    }

    private fun sendTcpControl(session: TcpSession, flags: Int) {
        val packet = buildIpv4TcpPacket(
            srcIp = session.key.dstIp,
            dstIp = session.key.srcIp,
            srcPort = session.key.dstPort,
            dstPort = session.key.srcPort,
            seq = session.serverSeq,
            ack = session.expectedClientSeq,
            flags = flags,
            payload = EMPTY_BYTES
        )
        writeToTun(packet)
    }

    private fun closeSession(key: SessionKey, sendRst: Boolean) {
        val session = tcpSessions.remove(key) ?: return
        if (session.closed.compareAndSet(false, true)) {
            session.txChannel.close()
            session.notifyWindowAvailable()
            if (sendRst) {
                sendTcpControl(session, flags = 0x14)
            }
            runCatching { session.socket?.close() }
        }
    }

    private fun writeToTun(packet: ByteArray) {
        val out = tunOut ?: return
        synchronized(tunWriteLock) {
            runCatching {
                out.write(packet)
                totalRxBytes.addAndGet(packet.size.toLong())
            }
        }
    }

    // -------------------------------------------------------------------------
    // Packet Builders & Full Checksums
    // -------------------------------------------------------------------------

    private fun buildIpv4PortUnreachable(
        srcIp: Int,
        dstIp: Int,
        original: ByteArray,
        origLen: Int
    ): ByteArray {
        val origIhl = (original[0].toInt() and 0x0F) * 4
        val quoteLen = (origIhl + 8).coerceAtMost(origLen)
        val icmpLen = 8 + quoteLen
        val totalLen = 20 + icmpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(1.toByte()) // ICMP
        buf.putShort(0)
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        buf.put(3.toByte()) // Type 3: Destination Unreachable
        buf.put(3.toByte()) // Code 3: Port Unreachable
        buf.putShort(0) // Checksum placeholder
        buf.putInt(0) // Unused
        buf.put(original, 0, quoteLen)

        val bytes = buf.array()
        val ipCsum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipCsum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipCsum and 0xFF).toByte()

        val icmpCsum = computeChecksum(bytes, 20, icmpLen)
        bytes[22] = ((icmpCsum ushr 8) and 0xFF).toByte()
        bytes[23] = (icmpCsum and 0xFF).toByte()
        return bytes
    }

    private fun buildIpv4UdpPacket(
        srcIp: Int,
        dstIp: Int,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val udpLen = 8 + payload.size
        val totalLen = 20 + udpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(17.toByte()) // UDP
        buf.putShort(0)
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0) // Checksum placeholder
        buf.put(payload)

        val bytes = buf.array()
        val ipChecksum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipChecksum and 0xFF).toByte()

        val udpChecksum = computeIpv4PseudoChecksum(bytes, srcIp, dstIp, 17, 20, udpLen)
        val finalUdpCsum = if (udpChecksum == 0) 0xFFFF else udpChecksum
        bytes[26] = ((finalUdpCsum ushr 8) and 0xFF).toByte()
        bytes[27] = (finalUdpCsum and 0xFF).toByte()
        return bytes
    }

    private fun buildIpv4TcpSynAckWithMss(
        srcIp: Int,
        dstIp: Int,
        srcPort: Int,
        dstPort: Int,
        seq: Long,
        ack: Long,
        mss: Int
    ): ByteArray {
        val tcpLen = 24 // 20 header + 4 MSS option
        val totalLen = 20 + tcpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(6.toByte())
        buf.putShort(0)
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt())
        buf.putInt(ack.toInt())
        buf.put(0x60.toByte()) // Data offset = 6 (24 bytes)
        buf.put(0x12.toByte()) // SYN + ACK
        buf.putShort(65535.toShort())
        buf.putShort(0)
        buf.putShort(0)
        // TCP Option: MSS (kind=2, len=4, value=mss)
        buf.put(2.toByte())
        buf.put(4.toByte())
        buf.putShort(mss.toShort())

        val bytes = buf.array()
        val ipChecksum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipChecksum and 0xFF).toByte()

        val tcpChecksum = computeIpv4PseudoChecksum(bytes, srcIp, dstIp, 6, 20, tcpLen)
        bytes[36] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        bytes[37] = (tcpChecksum and 0xFF).toByte()
        return bytes
    }

    private fun buildIpv4TcpPacket(
        srcIp: Int,
        dstIp: Int,
        srcPort: Int,
        dstPort: Int,
        seq: Long,
        ack: Long,
        flags: Int,
        payload: ByteArray
    ): ByteArray {
        val tcpLen = 20 + payload.size
        val totalLen = 20 + tcpLen
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(6.toByte())
        buf.putShort(0)
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt())
        buf.putInt(ack.toInt())
        buf.put(0x50.toByte())
        buf.put(flags.toByte())
        buf.putShort(65535.toShort())
        buf.putShort(0)
        buf.putShort(0)
        buf.put(payload)

        val bytes = buf.array()
        val ipChecksum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipChecksum and 0xFF).toByte()

        val tcpChecksum = computeIpv4PseudoChecksum(bytes, srcIp, dstIp, 6, 20, tcpLen)
        bytes[36] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        bytes[37] = (tcpChecksum and 0xFF).toByte()
        return bytes
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += (((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((data[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun computeIpv4PseudoChecksum(
        packet: ByteArray,
        srcIp: Int,
        dstIp: Int,
        protocol: Int,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0L
        sum += ((srcIp ushr 16) and 0xFFFF).toLong()
        sum += (srcIp and 0xFFFF).toLong()
        sum += ((dstIp ushr 16) and 0xFFFF).toLong()
        sum += (dstIp and 0xFFFF).toLong()
        sum += protocol.toLong()
        sum += length.toLong()

        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += (((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((packet[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun computeIpv6UpperChecksum(
        srcIp6: ByteArray,
        dstIp6: ByteArray,
        nextHeader: Int,
        packet: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0L
        for (idx in 0 until 16 step 2) {
            sum += (((srcIp6[idx].toInt() and 0xFF) shl 8) or (srcIp6[idx + 1].toInt() and 0xFF)).toLong()
            sum += (((dstIp6[idx].toInt() and 0xFF) shl 8) or (dstIp6[idx + 1].toInt() and 0xFF)).toLong()
        }
        sum += ((length ushr 16) and 0xFFFF).toLong()
        sum += (length and 0xFFFF).toLong()
        sum += nextHeader.toLong()

        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += (((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((packet[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun readInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readUnsignedInt(b: ByteArray, off: Int): Long =
        readInt(b, off).toLong() and 0xFFFFFFFFL

    private fun readUnsignedShort(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun intToIpv4(ip: Int): String =
        "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
        private const val SESSION_IDLE_TIMEOUT_MS = 300_000L
        private const val MAX_DNS_CACHE_ENTRIES = 256

        private fun seqDiff(a: Long, b: Long): Int = ((a - b) and 0xFFFFFFFFL).toInt()
    }
}
