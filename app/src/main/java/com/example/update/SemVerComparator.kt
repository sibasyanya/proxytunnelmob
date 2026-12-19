package com.example.update

/**
 * Pure SemVer comparator supporting optional leading `v`/`V`, major.minor.patch,
 * numeric segment ordering (1.0.10 > 1.0.9), and prerelease precedence (1.0.0 > 1.0.0-beta.1).
 */
object SemVerComparator {

    data class ParsedVersion(
        val core: List<Int>,
        val preRelease: String?
    )

    fun parse(raw: String): ParsedVersion? {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null

        val corePart = cleaned.substringBefore('-')
        val preRelease = if (cleaned.contains('-')) {
            cleaned.substringAfter('-').ifBlank { null }
        } else {
            null
        }

        val segments = corePart.split('.').map { it.toIntOrNull() ?: return null }
        if (segments.isEmpty()) return null
        return ParsedVersion(core = segments, preRelease = preRelease)
    }

    /**
     * Returns > 0 if [remote] is newer than [current], 0 if equal, < 0 if older.
     */
    fun compare(remote: String, current: String): Int {
        val r = parse(remote) ?: return 0
        val c = parse(current) ?: return 0

        val maxLen = maxOf(r.core.size, c.core.size)
        for (i in 0 until maxLen) {
            val rv = r.core.getOrElse(i) { 0 }
            val cv = c.core.getOrElse(i) { 0 }
            if (rv != cv) return rv.compareTo(cv)
        }

        // Release version takes precedence over pre-release of the same core version
        return when {
            r.preRelease == null && c.preRelease == null -> 0
            r.preRelease == null && c.preRelease != null -> 1
            r.preRelease != null && c.preRelease == null -> -1
            else -> r.preRelease!!.compareTo(c.preRelease!!)
        }
    }

    fun isNewer(remote: String, current: String): Boolean = compare(remote, current) > 0
}
