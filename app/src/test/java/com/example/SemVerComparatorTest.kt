package com.example

import com.example.update.SemVerComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerComparatorTest {

    @Test
    fun comparesNumericSegmentsProperly() {
        assertTrue(SemVerComparator.isNewer("1.0.10", "1.0.9"))
        assertTrue(SemVerComparator.isNewer("v1.2.0", "1.1.99"))
        assertTrue(SemVerComparator.isNewer("2.0.0", "v1.9.9"))
        assertFalse(SemVerComparator.isNewer("1.0.9", "1.0.10"))
        assertFalse(SemVerComparator.isNewer("v1.0.0", "1.0.0"))
        assertEquals(0, SemVerComparator.compare("v1.0.0", "1.0"))
    }

    @Test
    fun handlesPreReleaseAndMalformedVersions() {
        assertTrue(SemVerComparator.isNewer("1.0.0", "1.0.0-beta.1"))
        assertFalse(SemVerComparator.isNewer("1.0.0-alpha.1", "1.0.0"))
        assertTrue(SemVerComparator.isNewer("1.0.0-beta.2", "1.0.0-beta.1"))
        assertFalse(SemVerComparator.isNewer("not-a-version", "1.0.0"))
    }

    @Test
    fun buildsCanonicalApkUrlAndParsesChangelogForConfiguredRepo() {
        val url = com.example.update.AppUpdateManager.canonicalApkUrl("1.0.5")
        assertEquals(
            "https://github.com/sibasyanya/proxytunnelmob/releases/download/v1.0.5/proxytunnel-v1.0.5.apk",
            url
        )

        val md = """
            # Changelog

            ## [1.0.5] - 2026-12-19
            - Добавлено прямое обновление внутри приложения.

            ## [1.0.4] - 2026-12-18
            - Первый релиз.
        """.trimIndent()
        val parsed = com.example.update.AppUpdateManager.parseTopChangelogSection(md)!!
        assertEquals("1.0.5", parsed.versionName)
        assertEquals("v1.0.5", parsed.tagName)
        assertEquals(url, parsed.apkDownloadUrl)
        assertTrue(parsed.releaseNotes.contains("прямое обновление"))
    }
}
