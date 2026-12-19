package com.example.core

/**
 * Pure IPv4 CIDR arithmetic for building VpnService.Builder routes with
 * excluded subnets (Bypass LAN + excluded Proxy IP /32) across all Android API levels 26+.
 */
object CidrRouteCalculator {

    data class CidrBlock(
        val address: String,
        val prefixLength: Int
    )

    private data class Range(val start: Long, val end: Long)

    val PRIVATE_LAN_CIDRS = listOf(
        "10.0.0.0/8",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "224.0.0.0/4",
        "255.255.255.255/32"
    )

    fun computeIncludedIpv4Routes(
        bypassLan: Boolean,
        excludedIpv4Host: String?
    ): List<CidrBlock> {
        val exclusions = mutableListOf<String>()
        if (bypassLan) {
            exclusions.addAll(PRIVATE_LAN_CIDRS)
        }
        if (!excludedIpv4Host.isNullOrBlank()) {
            val parsed = ipv4ToLong(excludedIpv4Host.trim())
            if (parsed != null) {
                exclusions.add("${excludedIpv4Host.trim()}/32")
            }
        }
        if (exclusions.isEmpty()) {
            return listOf(CidrBlock("0.0.0.0", 0))
        }

        val excludedRanges = exclusions.mapNotNull { parseCidr(it) }
            .sortedBy { it.start }
            .fold(mutableListOf<Range>()) { acc, range ->
                val last = acc.lastOrNull()
                if (last == null || range.start > last.end + 1L) {
                    acc.add(range)
                } else if (range.end > last.end) {
                    acc[acc.lastIndex] = Range(last.start, range.end)
                }
                acc
            }

        val allowedRanges = mutableListOf<Range>()
        var cursor = 0L
        val maxIp = 0xFFFFFFFFL
        for (ex in excludedRanges) {
            if (ex.start > cursor) {
                allowedRanges.add(Range(cursor, ex.start - 1L))
            }
            cursor = (ex.end + 1L).coerceAtMost(maxIp + 1L)
        }
        if (cursor <= maxIp) {
            allowedRanges.add(Range(cursor, maxIp))
        }

        val result = mutableListOf<CidrBlock>()
        for (range in allowedRanges) {
            result.addAll(rangeToCidrs(range.start, range.end))
        }
        return result
    }

    private fun rangeToCidrs(startIp: Long, endIp: Long): List<CidrBlock> {
        val list = mutableListOf<CidrBlock>()
        var current = startIp
        while (current <= endIp) {
            var maxSize = 32
            while (maxSize > 0) {
                val mask = (1L shl (32 - (maxSize - 1))) - 1L
                if ((current and mask) != 0L) break
                val blockEnd = current + mask
                if (blockEnd > endIp) break
                maxSize--
            }
            list.add(CidrBlock(longToIpv4(current), maxSize))
            val blockCount = 1L shl (32 - maxSize)
            current += blockCount
        }
        return list
    }

    private fun parseCidr(cidr: String): Range? {
        val parts = cidr.split('/')
        if (parts.size != 2) return null
        val ip = ipv4ToLong(parts[0]) ?: return null
        val prefix = parts[1].toIntOrNull()?.coerceIn(0, 32) ?: return null
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val start = ip and mask
        val size = 1L shl (32 - prefix)
        val end = (start + size - 1L) and 0xFFFFFFFFL
        return Range(start, end)
    }

    fun ipv4ToLong(ip: String): Long? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var acc = 0L
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            acc = (acc shl 8) or octet.toLong()
        }
        return acc
    }

    fun longToIpv4(value: Long): String {
        val a = (value ushr 24) and 0xFF
        val b = (value ushr 16) and 0xFF
        val c = (value ushr 8) and 0xFF
        val d = value and 0xFF
        return "$a.$b.$c.$d"
    }
}
