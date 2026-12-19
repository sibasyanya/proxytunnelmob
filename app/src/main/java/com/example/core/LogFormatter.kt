package com.example.core

import java.util.Locale

object LogFormatter {

    private val ANSI_ESCAPE_REGEX = Regex("\\u001B\\[[;?\\d]*[ -/]*[@-~]")
    private val JSON_PASSWORD_REGEX = Regex("(\"password\"\\s*:\\s*\")([^\"]*)(\")", RegexOption.IGNORE_CASE)
    private val BASIC_AUTH_REGEX = Regex("(Proxy-Authorization\\s*:\\s*Basic\\s+)([A-Za-z0-9+/=]+)", RegexOption.IGNORE_CASE)
    private val URL_CREDS_REGEX = Regex("(://[^:/\\s]+:)([^@/\\s]+)(@)")

    fun stripAnsi(input: String): String {
        if (input.isEmpty()) return input
        return ANSI_ESCAPE_REGEX.replace(input, "")
    }

    fun sanitizeSecrets(message: String, knownPasswords: Collection<String> = emptyList()): String {
        var cleaned = stripAnsi(message)
        cleaned = JSON_PASSWORD_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}***${match.groupValues[3]}"
        }
        cleaned = BASIC_AUTH_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}***"
        }
        cleaned = URL_CREDS_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}***${match.groupValues[3]}"
        }
        for (secret in knownPasswords) {
            if (secret.length >= 2) {
                cleaned = cleaned.replace(secret, "***")
            }
        }
        return cleaned
    }

    fun formatBytes(bytes: Long, isRussian: Boolean): String {
        val safe = bytes.coerceAtLeast(0L)
        val units = if (isRussian) {
            arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        } else {
            arrayOf("B", "KB", "MB", "GB", "TB")
        }
        if (safe < 1024L) return "$safe ${units[0]}"
        var value = safe.toDouble()
        var unitIdx = 0
        while (value >= 1024.0 && unitIdx < units.lastIndex) {
            value /= 1024.0
            unitIdx++
        }
        val formatted = if (value >= 100.0) {
            String.format(Locale.US, "%.0f", value)
        } else {
            String.format(Locale.US, "%.1f", value)
        }
        return "$formatted ${units[unitIdx]}"
    }

    fun formatSpeed(bytesPerSec: Long, isRussian: Boolean): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        val suffix = if (isRussian) "/с" else "/s"
        return "${formatBytes(safe, isRussian)}$suffix"
    }

    fun formatLatency(ms: Int, isRussian: Boolean): String {
        val unit = if (isRussian) "мс" else "ms"
        return "$ms $unit"
    }
}
