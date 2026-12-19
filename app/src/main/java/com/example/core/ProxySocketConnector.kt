package com.example.core

import com.example.data.ProxyValidator
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64

class ProxyAuthException(message: String) : IOException(message)
class ProxyProtocolException(message: String) : IOException(message)

/**
 * Establishes real TCP tunnels through SOCKS5 (RFC 1928 + RFC 1929 auth) or
 * HTTP CONNECT (RFC 9110 with optional Basic Proxy-Authorization).
 */
object ProxySocketConnector {

    fun openTunnel(
        proxy: ProxyServer,
        targetHost: String,
        targetPort: Int,
        connectTimeoutMs: Int = 6000,
        readTimeoutMs: Int = 10000,
        protectSocket: ((Socket) -> Boolean)? = null
    ): Socket {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = readTimeoutMs
            protectSocket?.invoke(socket)
            socket.connect(InetSocketAddress(proxy.host.trim(), proxy.port), connectTimeoutMs)
            // Re-protect after connect on devices where socket fd initializes lazily
            protectSocket?.invoke(socket)

            when (proxy.protocol) {
                ProxyProtocol.SOCKS5 -> performSocks5Handshake(
                    socket = socket,
                    proxy = proxy,
                    targetHost = targetHost,
                    targetPort = targetPort
                )
                ProxyProtocol.HTTP -> performHttpConnectHandshake(
                    socket = socket,
                    proxy = proxy,
                    targetHost = targetHost,
                    targetPort = targetPort
                )
                ProxyProtocol.VLESS -> throw UnsupportedOperationException(
                    "VLESS Reality connections are handled by sing-box libbox core"
                )
            }
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun performSocks5Handshake(
        socket: Socket,
        proxy: ProxyServer,
        targetHost: String,
        targetPort: Int
    ) {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()

        val hasAuth = proxy.username.isNotBlank() || proxy.password.isNotBlank()
        if (hasAuth) {
            out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
        } else {
            out.write(byteArrayOf(0x05, 0x01, 0x00))
        }
        out.flush()

        val methodResp = readExact(input, 2)
        if (methodResp[0].toInt() != 0x05) {
            throw ProxyProtocolException("Invalid SOCKS5 server version: ${methodResp[0].toInt() and 0xFF}")
        }
        val selectedMethod = methodResp[1].toInt() and 0xFF
        when (selectedMethod) {
            0x00 -> Unit
            0x02 -> {
                if (!hasAuth) {
                    throw ProxyAuthException("Proxy requires username and password")
                }
                performSocks5UserPassAuth(input, out, proxy.username, proxy.password)
            }
            0xFF -> throw ProxyAuthException("Proxy rejected authentication methods")
            else -> throw ProxyProtocolException("Unsupported SOCKS5 auth method: $selectedMethod")
        }

        // Send CONNECT request
        val req = ByteArrayOutputStream()
        req.write(0x05) // VER
        req.write(0x01) // CMD = CONNECT
        req.write(0x00) // RSV

        val cleanTarget = targetHost.trim().removePrefix("[").removeSuffix("]")
        if (ProxyValidator.isIpv4(cleanTarget)) {
            val addrBytes = InetAddress.getByName(cleanTarget).address
            req.write(0x01) // IPv4
            req.write(addrBytes)
        } else if (cleanTarget.contains(':')) {
            val addr = InetAddress.getByName(cleanTarget)
            if (addr is Inet6Address) {
                req.write(0x04) // IPv6
                req.write(addr.address)
            } else if (addr is Inet4Address) {
                req.write(0x01)
                req.write(addr.address)
            }
        } else {
            val domainBytes = cleanTarget.toByteArray(Charsets.UTF_8)
            if (domainBytes.size > 255) {
                throw ProxyProtocolException("Target domain name too long")
            }
            req.write(0x03) // DOMAINNAME
            req.write(domainBytes.size)
            req.write(domainBytes)
        }
        req.write((targetPort ushr 8) and 0xFF)
        req.write(targetPort and 0xFF)
        out.write(req.toByteArray())
        out.flush()

        val replyHeader = readExact(input, 4)
        if (replyHeader[0].toInt() != 0x05) {
            throw ProxyProtocolException("Invalid SOCKS5 connect response")
        }
        val replyCode = replyHeader[1].toInt() and 0xFF
        if (replyCode != 0x00) {
            throw ProxyProtocolException(socksReplyMessage(replyCode))
        }
        // Drain bound address + port
        when (val atyp = replyHeader[3].toInt() and 0xFF) {
            0x01 -> readExact(input, 4 + 2)
            0x04 -> readExact(input, 16 + 2)
            0x03 -> {
                val len = readExact(input, 1)[0].toInt() and 0xFF
                readExact(input, len + 2)
            }
            else -> throw ProxyProtocolException("Unknown SOCKS5 address type: $atyp")
        }
    }

    private fun performSocks5UserPassAuth(
        input: InputStream,
        out: OutputStream,
        username: String,
        password: String
    ) {
        val userBytes = username.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        if (userBytes.size > 255 || passBytes.size > 255) {
            throw ProxyAuthException("Credentials exceed SOCKS5 limit (255 bytes)")
        }
        val payload = ByteArrayOutputStream()
        payload.write(0x01) // subnegotiation version
        payload.write(userBytes.size)
        payload.write(userBytes)
        payload.write(passBytes.size)
        payload.write(passBytes)
        out.write(payload.toByteArray())
        out.flush()

        val resp = readExact(input, 2)
        if (resp[1].toInt() != 0x00) {
            throw ProxyAuthException("SOCKS5 authentication failed (invalid username or password)")
        }
    }

    private fun performHttpConnectHandshake(
        socket: Socket,
        proxy: ProxyServer,
        targetHost: String,
        targetPort: Int
    ) {
        val out = socket.getOutputStream()
        val input = BufferedInputStream(socket.getInputStream())
        val hostHeader = if (targetHost.contains(':') && !targetHost.startsWith("[")) {
            "[$targetHost]:$targetPort"
        } else {
            "$targetHost:$targetPort"
        }

        val sb = StringBuilder()
        sb.append("CONNECT ").append(hostHeader).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        sb.append("Proxy-Connection: Keep-Alive\r\n")
        if (proxy.username.isNotBlank() || proxy.password.isNotBlank()) {
            val raw = "${proxy.username}:${proxy.password}".toByteArray(Charsets.UTF_8)
            val encoded = Base64.getEncoder().encodeToString(raw)
            sb.append("Proxy-Authorization: Basic ").append(encoded).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()

        val headerLines = readHttpResponseHeaders(input)
        val statusLine = headerLines.firstOrNull()
            ?: throw ProxyProtocolException("Empty response from HTTP proxy")
        val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw ProxyProtocolException("Malformed HTTP proxy status: $statusLine")

        when (statusCode) {
            in 200..299 -> Unit
            407 -> throw ProxyAuthException("HTTP 407 Proxy Authentication Required")
            403 -> throw ProxyProtocolException("HTTP 403 Forbidden by proxy")
            else -> throw ProxyProtocolException("HTTP proxy rejected tunnel ($statusCode)")
        }
    }

    private fun readHttpResponseHeaders(input: InputStream): List<String> {
        val lines = mutableListOf<String>()
        val lineBuf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) throw EOFException("Unexpected EOF while reading HTTP proxy headers")
            if (b == '\n'.code) {
                val line = lineBuf.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
                lineBuf.reset()
                if (line.isEmpty()) {
                    if (lines.isNotEmpty()) break
                } else {
                    lines.add(line)
                    if (lines.size > 64) throw ProxyProtocolException("Too many HTTP response headers")
                }
            } else {
                lineBuf.write(b)
                if (lineBuf.size() > 8192) throw ProxyProtocolException("HTTP header line too long")
            }
            prev = b
        }
        return lines
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read == -1) throw EOFException("Unexpected EOF from proxy server")
            offset += read
        }
        return buffer
    }

    private fun socksReplyMessage(code: Int): String = when (code) {
        0x01 -> "SOCKS5 general server failure"
        0x02 -> "SOCKS5 connection not allowed by ruleset"
        0x03 -> "SOCKS5 network unreachable"
        0x04 -> "SOCKS5 host unreachable"
        0x05 -> "SOCKS5 connection refused"
        0x06 -> "SOCKS5 TTL expired"
        0x07 -> "SOCKS5 command not supported"
        0x08 -> "SOCKS5 address type not supported"
        else -> "SOCKS5 error code 0x${code.toString(16)}"
    }
}
