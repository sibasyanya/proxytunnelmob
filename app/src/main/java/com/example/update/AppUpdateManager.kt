package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

@Immutable
data class ReleaseUpdateInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String
)

sealed class UpdateCheckOutcome {
    data class UpdateAvailable(val info: ReleaseUpdateInfo) : UpdateCheckOutcome()
    data class UpToDate(val currentVersion: String) : UpdateCheckOutcome()
    data class Error(val reason: UpdateErrorKind) : UpdateCheckOutcome()
}

enum class UpdateErrorKind {
    NOT_FOUND_404,
    RATE_LIMITED,
    NO_NETWORK,
    UNKNOWN
}

sealed class ApkDownloadOutcome {
    data class Success(val apkFile: File) : ApkDownloadOutcome()
    data class Failure(val reason: String) : ApkDownloadOutcome()
}

@JsonClass(generateAdapter = true)
data class GitHubReleaseDto(
    val tag_name: String? = null,
    val html_url: String? = null,
    val body: String? = null,
    val assets: List<GitHubAssetDto>? = null
)

@JsonClass(generateAdapter = true)
data class GitHubAssetDto(
    val name: String? = null,
    val browser_download_url: String? = null
)

/**
 * In-app GitHub Releases updater with 5-channel resilient version checking,
 * HTTP Range (206) resumable APK downloading across CDN mirrors, APK package validation,
 * and direct system installer launch via FileProvider.
 */
object AppUpdateManager {

    const val GITHUB_REPOSITORY = "sibasyanya/proxytunnelmob"
    private const val APP_SLUG = "proxytunnel"

    private const val PREFS_NAME = "proxytunnel_update_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val UPDATES_DIR = "updates"

    private val DOWNLOAD_MIRROR_PREFIXES = listOf(
        "",
        "https://ghfast.top/",
        "https://gh-proxy.com/"
    )

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val releaseAdapter = moshi.adapter(GitHubReleaseDto::class.java)

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val noRedirectClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    fun canonicalApkUrl(versionName: String): String {
        val clean = versionName.trim().removePrefix("v").removePrefix("V")
        return "https://github.com/$GITHUB_REPOSITORY/releases/download/v$clean/$APP_SLUG-v$clean.apk"
    }

    fun cleanupOldApks(context: Context) {
        val dir = File(context.cacheDir, UPDATES_DIR)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    fun shouldAutoCheck(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun markChecked(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
            .apply()
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val winner = CompletableDeferred<ReleaseUpdateInfo?>()
        var detectedError: UpdateErrorKind? = null

        supervisorScope {
            // Channel 1: Direct GitHub 302 redirect (0-byte body)
            val job1 = async {
                fetchViaRedirect("https://github.com/$GITHUB_REPOSITORY/releases/latest")
                    ?.let { winner.complete(it) }
            }

            // Channel 2: Mirror 302 redirect
            val job2 = async {
                fetchViaRedirect("https://ghfast.top/https://github.com/$GITHUB_REPOSITORY/releases/latest")
                    ?.let { winner.complete(it) }
            }

            // Channel 3: Official GitHub Releases REST API
            val job3 = async {
                when (val apiRes = fetchViaGitHubApi()) {
                    is ApiResult.Success -> winner.complete(apiRes.info)
                    is ApiResult.Failure -> detectedError = apiRes.kind
                }
            }

            // Channel 4: Global CDN CHANGELOG.md (350 ms head start for direct channels)
            val job4 = async {
                delay(350L)
                if (!winner.isCompleted) {
                    fetchViaChangelog("https://cdn.jsdelivr.net/gh/$GITHUB_REPOSITORY@main/CHANGELOG.md")
                        ?.let { winner.complete(it) }
                }
            }

            // Channel 5: Mirror / Raw CHANGELOG.md (500 ms head start)
            val job5 = async {
                delay(500L)
                if (!winner.isCompleted) {
                    val mirrored = fetchViaChangelog(
                        "https://ghfast.top/https://raw.githubusercontent.com/$GITHUB_REPOSITORY/main/CHANGELOG.md"
                    ) ?: fetchViaChangelog(
                        "https://raw.githubusercontent.com/$GITHUB_REPOSITORY/main/CHANGELOG.md"
                    )
                    mirrored?.let { winner.complete(it) }
                }
            }

            listOf(job1, job2, job3, job4, job5).forEach { runCatching { it.await() } }
            if (!winner.isCompleted) {
                winner.complete(null)
            }
        }

        val latest = winner.await()
        if (latest == null) {
            return@withContext UpdateCheckOutcome.Error(detectedError ?: UpdateErrorKind.NO_NETWORK)
        }

        // Enrich release notes from CDN CHANGELOG if redirect channel won without notes
        val enriched = if (latest.releaseNotes.isBlank()) {
            val cdnNotes = fetchViaChangelog(
                "https://cdn.jsdelivr.net/gh/$GITHUB_REPOSITORY@main/CHANGELOG.md"
            )?.releaseNotes.orEmpty()
            latest.copy(releaseNotes = cdnNotes)
        } else {
            latest
        }

        if (SemVerComparator.isNewer(enriched.versionName, currentVersion)) {
            UpdateCheckOutcome.UpdateAvailable(enriched)
        } else {
            UpdateCheckOutcome.UpToDate(currentVersion)
        }
    }

    /**
     * Resumable APK downloader using HTTP Range (206 Partial Content), mirror cycling,
     * manual redirect handling, ZIP magic bytes verification, and PackageManager signature check.
     */
    suspend fun downloadApk(
        context: Context,
        info: ReleaseUpdateInfo,
        onProgress: (Float) -> Unit
    ): ApkDownloadOutcome = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val finalFile = File(updatesDir, "$APP_SLUG-${info.tagName}.apk")
        val partFile = File(updatesDir, "$APP_SLUG-${info.tagName}.apk.part")

        if (finalFile.exists() && isValidApkForApp(context, finalFile)) {
            onProgress(1f)
            return@withContext ApkDownloadOutcome.Success(finalFile)
        }
        if (finalFile.exists()) finalFile.delete()

        val baseUrl = info.apkDownloadUrl.ifBlank { canonicalApkUrl(info.versionName) }
        var lastError = "Download failed"

        for (attempt in 0 until 6) {
            val prefix = DOWNLOAD_MIRROR_PREFIXES[attempt % DOWNLOAD_MIRROR_PREFIXES.size]
            val candidateUrl = if (prefix.isEmpty()) baseUrl else "$prefix$baseUrl"
            try {
                val downloaded = downloadWithResume(
                    startUrl = candidateUrl,
                    partFile = partFile,
                    onProgress = onProgress
                )
                if (downloaded && isValidApkForApp(context, partFile)) {
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                    onProgress(1f)
                    return@withContext ApkDownloadOutcome.Success(finalFile)
                } else {
                    lastError = "APK validation failed"
                    partFile.delete()
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                // Keep .part file on network interruption so next attempt resumes via HTTP Range
                if (e is IllegalStateException && lastError.contains("404")) {
                    partFile.delete()
                }
            }
        }

        ApkDownloadOutcome.Failure(lastError)
    }

    private fun downloadWithResume(
        startUrl: String,
        partFile: File,
        onProgress: (Float) -> Unit
    ): Boolean {
        var currentUrl = startUrl
        var redirects = 0
        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        while (redirects < 10) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "ProxyTunnel-Android/${BuildConfig.VERSION_NAME}")
                .header("Connection", "close")
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }

            noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = resp.header("Location")
                        ?: throw IOException("Redirect without Location header")
                    currentUrl = resolveRedirectUrl(currentUrl, loc)
                    redirects++
                    return@use
                }

                if (code == 416) {
                    // Range not satisfiable -> restart file cleanly
                    partFile.delete()
                    existingBytes = 0L
                    redirects++
                    return@use
                }

                if (code == 404) {
                    throw IllegalStateException("HTTP 404 APK not found")
                }

                if (code != 200 && code != 206) {
                    throw IOException("HTTP $code")
                }

                val isAppend = (code == 206 && existingBytes > 0L)
                val body = resp.body ?: throw IOException("Empty response body")
                val contentLength = body.contentLength()
                val totalExpected = when {
                    contentLength <= 0L -> -1L
                    isAppend -> existingBytes + contentLength
                    else -> contentLength
                }

                var written = if (isAppend) existingBytes else 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile, isAppend).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var lastReported = -1f
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            written += read
                            if (totalExpected > 0L) {
                                val progress = (written.toFloat() / totalExpected.toFloat()).coerceIn(0f, 0.99f)
                                if (progress - lastReported >= 0.01f) {
                                    lastReported = progress
                                    onProgress(progress)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                return partFile.exists() && partFile.length() > 1024L
            }
        }
        throw IOException("Too many redirects")
    }

    private fun resolveRedirectUrl(currentUrl: String, location: String): String {
        val trimmed = location.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }
        val base = URL(currentUrl)
        return URL(base, trimmed).toString()
    }

    fun isValidApkForApp(context: Context, file: File): Boolean {
        if (!file.exists() || file.length() < 4096L) return false
        // Verify ZIP/APK magic bytes: PK\x03\x04
        val magic = ByteArray(4)
        val readMagic = runCatching {
            FileInputStream(file).use { it.read(magic) }
        }.getOrDefault(0)
        if (readMagic != 4 ||
            magic[0] != 0x50.toByte() ||
            magic[1] != 0x4B.toByte() ||
            magic[2] != 0x03.toByte() ||
            magic[3] != 0x04.toByte()
        ) {
            return false
        }

        val archiveInfo = runCatching {
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        }.getOrNull() ?: return false

        return archiveInfo.packageName == context.packageName
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    fun triggerPackageInstall(context: Context, apkFile: File): Boolean {
        return runCatching {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private sealed class ApiResult {
        data class Success(val info: ReleaseUpdateInfo) : ApiResult()
        data class Failure(val kind: UpdateErrorKind) : ApiResult()
    }

    private fun fetchViaGitHubApi(): ApiResult {
        return try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$GITHUB_REPOSITORY/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("Accept-Encoding", "gzip")
                .header("Connection", "close")
                .header("User-Agent", "ProxyTunnel-Android/${BuildConfig.VERSION_NAME}")
                .build()
            apiClient.newCall(req).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val body = resp.body?.string() ?: return ApiResult.Failure(UpdateErrorKind.UNKNOWN)
                        val dto = releaseAdapter.fromJson(body) ?: return ApiResult.Failure(UpdateErrorKind.UNKNOWN)
                        val tag = dto.tag_name?.trim().orEmpty()
                        if (tag.isEmpty()) return ApiResult.Failure(UpdateErrorKind.NOT_FOUND_404)
                        val version = tag.removePrefix("v").removePrefix("V")
                        val apkAssetUrl = dto.assets
                            ?.firstOrNull { it.name?.endsWith(".apk", ignoreCase = true) == true }
                            ?.browser_download_url
                            ?.takeIf { it.isNotBlank() }
                            ?: canonicalApkUrl(version)
                        ApiResult.Success(
                            ReleaseUpdateInfo(
                                versionName = version,
                                tagName = tag,
                                releaseNotes = dto.body?.trim().orEmpty(),
                                apkDownloadUrl = apkAssetUrl
                            )
                        )
                    }
                    404 -> ApiResult.Failure(UpdateErrorKind.NOT_FOUND_404)
                    403, 429 -> ApiResult.Failure(UpdateErrorKind.RATE_LIMITED)
                    else -> ApiResult.Failure(UpdateErrorKind.UNKNOWN)
                }
            }
        } catch (_: UnknownHostException) {
            ApiResult.Failure(UpdateErrorKind.NO_NETWORK)
        } catch (_: IOException) {
            ApiResult.Failure(UpdateErrorKind.NO_NETWORK)
        } catch (_: Exception) {
            ApiResult.Failure(UpdateErrorKind.UNKNOWN)
        }
    }

    private fun fetchViaRedirect(url: String): ReleaseUpdateInfo? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ProxyTunnel-Android/${BuildConfig.VERSION_NAME}")
                .build()
            noRedirectClient.newCall(req).execute().use { resp ->
                if (resp.code !in 300..399) return null
                val location = resp.header("Location") ?: return null
                val marker = "/releases/tag/"
                val idx = location.indexOf(marker)
                if (idx < 0) return null
                val tag = location.substring(idx + marker.length).substringBefore('?').trim()
                if (tag.isEmpty()) return null
                val version = tag.removePrefix("v").removePrefix("V")
                if (SemVerComparator.parse(version) == null) return null
                ReleaseUpdateInfo(
                    versionName = version,
                    tagName = tag,
                    releaseNotes = "",
                    apkDownloadUrl = canonicalApkUrl(version)
                )
            }
        }.getOrNull()
    }

    private fun fetchViaChangelog(url: String): ReleaseUpdateInfo? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-3072")
                .header("User-Agent", "ProxyTunnel-Android/${BuildConfig.VERSION_NAME}")
                .build()
            apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val text = resp.body?.string() ?: return null
                parseTopChangelogSection(text)
            }
        }.getOrNull()
    }

    internal fun parseTopChangelogSection(markdown: String): ReleaseUpdateInfo? {
        val headerRegex = Regex("^##\\s+\\[([^\\]]+)]", RegexOption.MULTILINE)
        val matches = headerRegex.findAll(markdown).toList()
        val first = matches.firstOrNull() ?: return null
        val version = first.groupValues[1].trim().removePrefix("v").removePrefix("V")
        if (SemVerComparator.parse(version) == null) return null

        val contentStart = markdown.indexOf('\n', first.range.last).let { if (it == -1) markdown.length else it + 1 }
        val contentEnd = matches.getOrNull(1)?.range?.first ?: markdown.length
        val notes = markdown.substring(contentStart, contentEnd).trim()
        val tag = "v$version"
        return ReleaseUpdateInfo(
            versionName = version,
            tagName = tag,
            releaseNotes = notes,
            apkDownloadUrl = canonicalApkUrl(version)
        )
    }
}
