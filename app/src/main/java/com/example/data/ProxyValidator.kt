package com.example.data

object ProxyValidator {

    private val IPV4_REGEX = Regex(
        "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$"
    )

    private val DOMAIN_REGEX = Regex(
        "^(?=.{1,253}$)(?!-)[A-Za-z0-9-]{1,63}(?<!-)(\\.[A-Za-z0-9-]{1,63}(?<!-))*\\.?$"
    )

    data class ProxyFormValidation(
        val isValid: Boolean,
        val hostError: Boolean = false,
        val portError: Boolean = false,
        val parsedPort: Int = 0
    )

    fun isIpv4(host: String): Boolean = IPV4_REGEX.matches(host.trim())

    fun isValidHost(host: String): Boolean {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || trimmed.contains(' ') || trimmed.contains("://")) return false
        if (isIpv4(trimmed)) return true
        // Support bracketed or raw IPv6 addresses
        val bare = trimmed.removePrefix("[").removeSuffix("]")
        if (bare.contains(':') && bare.all { it in "0123456789abcdefABCDEF:." }) {
            return bare.count { it == ':' } >= 2
        }
        return DOMAIN_REGEX.matches(trimmed)
    }

    fun isValidPort(port: Int): Boolean = port in 1..65535

    fun validateProxyForm(hostInput: String, portInput: String): ProxyFormValidation {
        val hostOk = isValidHost(hostInput)
        val parsedPort = portInput.trim().toIntOrNull()
        val portOk = parsedPort != null && isValidPort(parsedPort)
        return ProxyFormValidation(
            isValid = hostOk && portOk,
            hostError = !hostOk,
            portError = !portOk,
            parsedPort = parsedPort ?: 0
        )
    }

    private val UUID_REGEX = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )

    private val SHORT_ID_REGEX = Regex("^[0-9a-fA-F]{0,16}$")

    fun isValidUuid(uuid: String): Boolean = UUID_REGEX.matches(uuid.trim())

    fun isValidShortId(shortId: String): Boolean = SHORT_ID_REGEX.matches(shortId.trim())

    fun isValidCustomDns(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        return isIpv4(trimmed) || trimmed.startsWith("https://") || DOMAIN_REGEX.matches(trimmed)
    }

    fun isValidMtu(mtu: Int): Boolean = mtu in 1280..1500

    fun normalizeDomainPattern(input: String): String {
        return input.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore(':')
            .lowercase()
    }
}
