package com.example.core

import com.example.data.ProxyValidator
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import java.net.URLDecoder
import java.util.UUID

/**
 * Parses standard VLESS share URIs (3x-ui, X-UI, Marzban, Hiddify, sing-box):
 * vless://UUID@HOST:PORT?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com&fp=chrome&pbk=...&sid=...&type=tcp#ServerName
 */
object VlessUriParser {

    fun parse(rawInput: String, existingId: String? = null): Result<ProxyServer> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.startsWith("vless://", ignoreCase = true)) {
            "URI must start with vless://"
        }

        val withoutScheme = trimmed.substring(8)
        val fragmentIdx = withoutScheme.indexOf('#')
        val rawName = if (fragmentIdx >= 0) {
            urlDecode(withoutScheme.substring(fragmentIdx + 1)).trim()
        } else {
            ""
        }
        val mainPart = if (fragmentIdx >= 0) withoutScheme.substring(0, fragmentIdx) else withoutScheme

        val queryIdx = mainPart.indexOf('?')
        val authority = if (queryIdx >= 0) mainPart.substring(0, queryIdx) else mainPart
        val queryString = if (queryIdx >= 0) mainPart.substring(queryIdx + 1) else ""

        val atIdx = authority.indexOf('@')
        require(atIdx > 0) { "Missing UUID before @ in vless:// link" }

        val uuid = urlDecode(authority.substring(0, atIdx)).trim()
        require(ProxyValidator.isValidUuid(uuid)) { "Invalid VLESS UUID" }

        val hostPort = authority.substring(atIdx + 1).trim()
        val (host, port) = parseHostPort(hostPort)
        require(ProxyValidator.isValidHost(host)) { "Invalid server host" }
        require(ProxyValidator.isValidPort(port)) { "Invalid server port" }

        val params = parseQueryParams(queryString)
        val security = params["security"]?.lowercase()?.ifBlank { null } ?: "reality"
        val flow = params["flow"].orEmpty().trim()
        val sni = (params["sni"] ?: params["serverName"]).orEmpty().trim()
        val pbk = (params["pbk"] ?: params["publicKey"]).orEmpty().trim()
        val sid = (params["sid"] ?: params["shortId"]).orEmpty().trim()
        val fp = (params["fp"] ?: params["fingerprint"]).orEmpty().trim().ifBlank { "chrome" }
        val transport = (params["type"] ?: params["net"]).orEmpty().trim().lowercase().ifBlank { "tcp" }
        val path = (params["path"] ?: params["serviceName"]).orEmpty().trim()
        val wsHost = params["host"].orEmpty().trim()

        if (security == "reality") {
            require(pbk.isNotBlank()) { "Missing Reality public key (pbk)" }
            require(sni.isNotBlank()) { "Missing Reality SNI (sni)" }
        }

        val resolvedName = rawName.ifBlank { "$host:$port" }

        ProxyServer(
            id = existingId ?: UUID.randomUUID().toString(),
            name = resolvedName,
            protocol = ProxyProtocol.VLESS,
            host = host,
            port = port,
            vlessUuid = uuid,
            vlessFlow = flow,
            vlessSecurity = security,
            realityPublicKey = pbk,
            realityShortId = sid,
            realityServerName = sni,
            realityFingerprint = fp,
            vlessTransport = transport,
            vlessPath = path,
            vlessHost = wsHost
        )
    }

    private fun parseHostPort(hostPort: String): Pair<String, Int> {
        // IPv6 bracket notation: [2001:db8::1]:443
        if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            require(closeBracket > 1) { "Malformed IPv6 host" }
            val host = hostPort.substring(1, closeBracket)
            val rest = hostPort.substring(closeBracket + 1)
            val port = if (rest.startsWith(":")) {
                rest.substring(1).toIntOrNull() ?: throw IllegalArgumentException("Invalid port")
            } else {
                443
            }
            return host to port
        }

        val lastColon = hostPort.lastIndexOf(':')
        require(lastColon > 0) { "Missing :port in server address" }
        val host = hostPort.substring(0, lastColon).trim()
        val port = hostPort.substring(lastColon + 1).trim().toIntOrNull()
            ?: throw IllegalArgumentException("Invalid port")
        return host to port
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val k = urlDecode(pair.substring(0, eqIdx)).trim()
                val v = urlDecode(pair.substring(eqIdx + 1)).trim()
                map[k] = v
            }
        }
        return map
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
