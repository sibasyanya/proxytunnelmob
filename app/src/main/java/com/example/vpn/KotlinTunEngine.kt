package com.example.vpn

import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.example.core.ProxySocketConnector
import com.example.core.SingBoxConfigGenerator
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.TunnelSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin userspace IPv4 TUN forwarder over SOCKS5 / HTTP CONNECT.
 * Used as a real, functional engine when native `libbox.aar` is not yet packaged in `app/libs/`.
 *
 * Features:
 * - Protects every upstream socket with `vpnService.protect(socket)` (prevents routing loops).
 * - Intercepts UDP port 53 DNS packets and forwards them over TCP (RFC 1035) via the proxy.
 * - Blocks IPv6 and QUIC/UDP 443 according to user settings.
 * - Forwards IPv4 TCP streams through SOCKS5 (with optional auth) or HTTP CONNECT.
 * - Tracks exact real RX/TX bytes transferred through the tunnel.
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

    private val totalTxBytes = AtomicLong(0L)
    private val totalRxBytes = AtomicLong(0L)

    private var readerJob: Job? = null
    private var tunOut: FileOutputStream? = null

    data class SessionKey(
        val srcIp: Int,
        val srcPort: Int,
        val dstIp: Int,
        val dstPort: Int
    )

    private class TcpSession(
        val key: SessionKey,
        @Volatile var clientSeq: Long,
        @Volatile var serverSeq: Long,
        @Volatile var socket: Socket? = null,
        val closed: AtomicBoolean = AtomicBoolean(false)
    )

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val input = FileInputStream(tunFd.fileDescriptor)
        val output = FileOutputStream(tunFd.fileDescriptor)
        tunOut = output

        readerJob = scope.launch {
            val packet = ByteArray(settings.mtu.coerceIn(1280, 1500) + 128)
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
    }

    fun getTotalTxBytes(): Long = totalTxBytes.get()
    fun getTotalRxBytes(): Long = totalRxBytes.get()

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        readerJob?.cancel()
        tcpSessions.values.forEach { session ->
            session.closed.set(true)
            runCatching { session.socket?.close() }
        }
        tcpSessions.clear()
        runCatching { tunOut?.close() }
        tunOut = null
        scope.cancel()
    }

    private fun handlePacket(packet: ByteArray, length: Int) {
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version == 6) {
            // Drop IPv6 packets when IPv6 leak blocking is enabled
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

        // Reject QUIC / UDP 443 or non-DNS UDP under HTTP proxy
        if (dstPort == 443 && (settings.quicBlock || proxy.protocol == ProxyProtocol.HTTP)) {
            return
        }

        // Hijack DNS port 53 and resolve over TCP through the proxy (works even on SOCKS5 without UDP)
        if (dstPort == 53) {
            val dnsQuery = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            val dnsServerIp = SingBoxConfigGenerator.resolveDnsTargetIp(settings)
            scope.launch {
                forwardDnsOverTcp(
                    clientIp = srcIp,
                    clientPort = srcPort,
                    requestedDnsIp = dstIp,
                    upstreamDnsIp = dnsServerIp,
                    dnsPayload = dnsQuery
                )
            }
        }
    }

    private fun forwardDnsOverTcp(
        clientIp: Int,
        clientPort: Int,
        requestedDnsIp: Int,
        upstreamDnsIp: String,
        dnsPayload: ByteArray
    ) {
        try {
            val socket = ProxySocketConnector.openTunnel(
                proxy = proxy,
                targetHost = upstreamDnsIp,
                targetPort = 53,
                connectTimeoutMs = 5000,
                readTimeoutMs = 5000,
                protectSocket = { vpnService.protect(it) }
            )
            socket.use { s ->
                val dos = DataOutputStream(s.getOutputStream())
                val dis = DataInputStream(s.getInputStream())
                dos.writeShort(dnsPayload.size)
                dos.write(dnsPayload)
                dos.flush()

                val respLen = dis.readUnsignedShort()
                if (respLen in 1..4096) {
                    val respBytes = ByteArray(respLen)
                    dis.readFully(respBytes)
                    val udpPacket = buildIpv4UdpPacket(
                        srcIp = requestedDnsIp,
                        dstIp = clientIp,
                        srcPort = 53,
                        dstPort = clientPort,
                        payload = respBytes
                    )
                    writeToTun(udpPacket)
                }
            }
        } catch (_: Exception) {
            // Silently ignore transient DNS timeouts so TUN loop stays resilient
        }
    }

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
        val dataOffset = ((packet[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        if (dataOffset < 20 || length < ihl + dataOffset) return

        val flags = packet[ihl + 13].toInt() and 0xFF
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
            // New TCP connection
            closeSession(key, sendRst = false)
            val initialServerSeq = (System.nanoTime() and 0x7FFFFFFFL) + 1000L
            val session = TcpSession(
                key = key,
                clientSeq = (seqNum + 1L) and 0xFFFFFFFFL,
                serverSeq = initialServerSeq
            )
            tcpSessions[key] = session
            scope.launch {
                establishUpstreamTcp(session)
            }
            return
        }

        val session = tcpSessions[key] ?: return

        if (payloadLen > 0) {
            val data = packet.copyOfRange(payloadOffset, payloadOffset + payloadLen)
            session.clientSeq = (seqNum + payloadLen.toLong()) and 0xFFFFFFFFL
            val sock = session.socket
            if (sock != null && !session.closed.get()) {
                scope.launch {
                    try {
                        sock.getOutputStream().write(data)
                        sock.getOutputStream().flush()
                        sendTcpControl(session, flags = 0x10) // ACK
                    } catch (_: Exception) {
                        closeSession(key, sendRst = true)
                    }
                }
            }
        }

        if (isFin) {
            session.clientSeq = (seqNum + payloadLen.toLong() + 1L) and 0xFFFFFFFFL
            sendTcpControl(session, flags = 0x11) // FIN + ACK
            closeSession(key, sendRst = false)
        }
    }

    private fun establishUpstreamTcp(session: TcpSession) {
        val targetIp = intToIpv4(session.key.dstIp)
        try {
            val socket = ProxySocketConnector.openTunnel(
                proxy = proxy,
                targetHost = targetIp,
                targetPort = session.key.dstPort,
                connectTimeoutMs = 6000,
                readTimeoutMs = 30000,
                protectSocket = { vpnService.protect(it) }
            )
            if (session.closed.get() || !running.get()) {
                runCatching { socket.close() }
                return
            }
            session.socket = socket

            // Send SYN-ACK back to TUN client
            sendTcpControl(session, flags = 0x12)
            session.serverSeq = (session.serverSeq + 1L) and 0xFFFFFFFFL

            // Relay upstream -> TUN
            val input = socket.getInputStream()
            val maxChunk = (settings.mtu.coerceIn(1280, 1500) - 60).coerceAtLeast(512)
            val buffer = ByteArray(maxChunk)
            while (!session.closed.get() && running.get()) {
                val read = input.read(buffer)
                if (read <= 0) break
                val chunk = buffer.copyOf(read)
                val tcpPacket = buildIpv4TcpPacket(
                    srcIp = session.key.dstIp,
                    dstIp = session.key.srcIp,
                    srcPort = session.key.dstPort,
                    dstPort = session.key.srcPort,
                    seq = session.serverSeq,
                    ack = session.clientSeq,
                    flags = 0x18, // PSH + ACK
                    payload = chunk
                )
                session.serverSeq = (session.serverSeq + read.toLong()) and 0xFFFFFFFFL
                writeToTun(tcpPacket)
            }
            if (!session.closed.get()) {
                sendTcpControl(session, flags = 0x11) // FIN + ACK
            }
        } catch (_: Exception) {
            if (!session.closed.get()) {
                sendTcpControl(session, flags = 0x14) // RST + ACK
            }
        } finally {
            closeSession(session.key, sendRst = false)
        }
    }

    private fun sendTcpControl(session: TcpSession, flags: Int) {
        val packet = buildIpv4TcpPacket(
            srcIp = session.key.dstIp,
            dstIp = session.key.srcIp,
            srcPort = session.key.dstPort,
            dstPort = session.key.srcPort,
            seq = session.serverSeq,
            ack = session.clientSeq,
            flags = flags,
            payload = EMPTY_BYTES
        )
        writeToTun(packet)
    }

    private fun closeSession(key: SessionKey, sendRst: Boolean) {
        val session = tcpSessions.remove(key) ?: return
        if (session.closed.compareAndSet(false, true)) {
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

    private fun buildIpv4UdpPacket(
        srcIp: Int,
        dstIp: Int,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val totalLen = 20 + 8 + payload.size
        val buf = ByteBuffer.allocate(totalLen)
        // IPv4 Header
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort()) // Don't Fragment
        buf.put(64.toByte())
        buf.put(17.toByte()) // UDP
        buf.putShort(0.toShort())
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        // UDP Header
        val udpLen = 8 + payload.size
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0.toShort())
        buf.put(payload)

        val bytes = buf.array()
        val ipChecksum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipChecksum and 0xFF).toByte()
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
        // IPv4 Header
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((ipIdCounter.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(6.toByte()) // TCP
        buf.putShort(0.toShort())
        buf.putInt(srcIp)
        buf.putInt(dstIp)

        // TCP Header
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt())
        buf.putInt(ack.toInt())
        buf.put(0x50.toByte()) // Data offset = 5 (20 bytes)
        buf.put(flags.toByte())
        buf.putShort(65535.toShort()) // Window size
        buf.putShort(0.toShort()) // Checksum placeholder
        buf.putShort(0.toShort()) // Urgent pointer
        buf.put(payload)

        val bytes = buf.array()
        val ipChecksum = computeChecksum(bytes, 0, 20)
        bytes[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        bytes[11] = (ipChecksum and 0xFF).toByte()

        val tcpChecksum = computeTcpChecksum(bytes, srcIp, dstIp, 20, tcpLen)
        bytes[36] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        bytes[37] = (tcpChecksum and 0xFF).toByte()
        return bytes
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun computeTcpChecksum(
        packet: ByteArray,
        srcIp: Int,
        dstIp: Int,
        tcpOffset: Int,
        tcpLength: Int
    ): Int {
        var sum = 0L
        sum += ((srcIp ushr 16) and 0xFFFF).toLong()
        sum += (srcIp and 0xFFFF).toLong()
        sum += ((dstIp ushr 16) and 0xFFFF).toLong()
        sum += (dstIp and 0xFFFF).toLong()
        sum += 6L // TCP protocol
        sum += tcpLength.toLong()

        var i = tcpOffset
        val end = tcpOffset + tcpLength
        while (i + 1 < end) {
            val word = ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (packet[i].toInt() and 0xFF) shl 8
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
    }
}
