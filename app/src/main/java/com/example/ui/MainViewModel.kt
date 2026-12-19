package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.ExternalIpChecker
import com.example.core.ProxyHealthChecker
import com.example.core.SingBoxConfigGenerator
import com.example.data.DesktopBackupCodec
import com.example.data.InstalledAppsRepository
import com.example.data.ProxyRepository
import com.example.data.ProxyTunnelDatabase
import com.example.data.ProxyValidator
import com.example.data.SettingsRepository
import com.example.model.AppFilterTab
import com.example.model.AppLanguage
import com.example.model.DnsProvider
import com.example.model.DomainMatchType
import com.example.model.DomainRule
import com.example.model.DomainRuleAction
import com.example.model.ExternalIpInfo
import com.example.model.InstalledAppInfo
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.model.SplitTunnelMode
import com.example.model.StableList
import com.example.model.ThemeMode
import com.example.model.TunnelSettings
import com.example.model.TunnelStatus
import com.example.ui.i18n.stringsFor
import com.example.update.ApkDownloadOutcome
import com.example.update.AppUpdateManager
import com.example.update.ReleaseUpdateInfo
import com.example.update.UpdateCheckOutcome
import com.example.update.UpdateErrorKind
import com.example.vpn.ProxyVpnService
import com.example.vpn.TunnelRuntimeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Immutable
data class InstalledAppsUiState(
    val isLoading: Boolean = false,
    val loadedOnce: Boolean = false,
    val allApps: StableList<InstalledAppInfo> = StableList(),
    val searchQuery: String = "",
    val filterTab: AppFilterTab = AppFilterTab.USER
)

@Immutable
data class UpdateUiState(
    val isChecking: Boolean = false,
    val availableUpdate: ReleaseUpdateInfo? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedApkPath: String? = null,
    val needsInstallPermission: Boolean = false,
    val showDialog: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val database = ProxyTunnelDatabase.getInstance(application)
    private val proxyRepo = ProxyRepository(database.proxyServerDao(), database.domainRuleDao())
    private val settingsRepo = SettingsRepository(application)
    val installedAppsRepo = InstalledAppsRepository(application)

    val settings: StateFlow<TunnelSettings> = settingsRepo.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = TunnelSettings()
        )

    val proxies: StateFlow<List<ProxyServer>> = proxyRepo.proxiesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val domainRules: StateFlow<List<DomainRule>> = proxyRepo.domainRulesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val tunnelStatus = TunnelRuntimeState.status
    val activeEngineName = TunnelRuntimeState.activeEngineName
    val tunnelError = TunnelRuntimeState.errorMessage
    val trafficStats = TunnelRuntimeState.trafficStats
    val coreLogs = TunnelRuntimeState.logs

    val hasPendingTunnelChanges: StateFlow<Boolean> = combine(
        TunnelRuntimeState.status,
        TunnelRuntimeState.connectedConfigHash,
        TunnelRuntimeState.connectedProxyId,
        settings
    ) { status, connectedHash, connectedProxyId, currentSettings ->
        if (status != TunnelStatus.CONNECTED) {
            false
        } else {
            val currentHash = TunnelRuntimeState.computeTunnelConfigHash(currentSettings)
            (connectedHash != null && connectedHash != currentHash) ||
                (connectedProxyId != null && currentSettings.activeProxyId.isNotBlank() && connectedProxyId != currentSettings.activeProxyId)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    private val _externalIp = MutableStateFlow(ExternalIpInfo())
    val externalIp: StateFlow<ExternalIpInfo> = _externalIp.asStateFlow()

    private val _pingingProxyIds = MutableStateFlow<Set<String>>(emptySet())
    val pingingProxyIds: StateFlow<Set<String>> = _pingingProxyIds.asStateFlow()

    private val _isCheckingAllProxies = MutableStateFlow(false)
    val isCheckingAllProxies: StateFlow<Boolean> = _isCheckingAllProxies.asStateFlow()

    private val _installedAppsState = MutableStateFlow(InstalledAppsUiState())
    val installedAppsState: StateFlow<InstalledAppsUiState> = _installedAppsState.asStateFlow()

    private val _updateUiState = MutableStateFlow(UpdateUiState())
    val updateUiState: StateFlow<UpdateUiState> = _updateUiState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        // Sync sensitive secrets to log redactor
        viewModelScope.launch {
            proxies.collect { list ->
                TunnelRuntimeState.registerSensitivePasswords(
                    list.flatMap { listOf(it.password, it.vlessUuid, it.realityPublicKey) }
                )
            }
        }
        // Cleanup stale cached APKs and run periodic background update check (max once every 6 hours)
        viewModelScope.launch(Dispatchers.IO) {
            AppUpdateManager.cleanupOldApks(getApplication())
            if (AppUpdateManager.shouldAutoCheck(getApplication())) {
                checkForUpdates(manual = false)
            }
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun activeProxyOrFirst(): ProxyServer? {
        val list = proxies.value
        val activeId = settings.value.activeProxyId
        return list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
    }

    fun startTunnel() {
        ProxyVpnService.startService(getApplication())
    }

    fun stopTunnel() {
        ProxyVpnService.stopService(getApplication())
    }

    fun restartTunnel() {
        ProxyVpnService.restartService(getApplication())
    }

    fun selectActiveProxy(proxyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.setActiveProxyId(proxyId)
        }
    }

    fun saveProxy(
        existingId: String?,
        name: String,
        protocol: ProxyProtocol,
        host: String,
        port: Int,
        username: String,
        password: String,
        vlessUuid: String = "",
        vlessFlow: String = "xtls-rprx-vision",
        vlessSecurity: String = "reality",
        realityPublicKey: String = "",
        realityShortId: String = "",
        realityServerName: String = "",
        realityFingerprint: String = "chrome",
        vlessTransport: String = "tcp",
        vlessPath: String = "",
        vlessHost: String = ""
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val id = existingId ?: UUID.randomUUID().toString()
            val cleanHost = host.trim()
            val cleanName = name.trim().ifBlank { "$cleanHost:$port" }
            val existing = existingId?.let { proxyRepo.getProxyById(it) }
            val model = ProxyServer(
                id = id,
                name = cleanName,
                protocol = protocol,
                host = cleanHost,
                port = port,
                username = username.trim(),
                password = password,
                vlessUuid = vlessUuid.trim(),
                vlessFlow = vlessFlow.trim(),
                vlessSecurity = vlessSecurity.trim().ifBlank { "reality" },
                realityPublicKey = realityPublicKey.trim(),
                realityShortId = realityShortId.trim(),
                realityServerName = realityServerName.trim(),
                realityFingerprint = realityFingerprint.trim().ifBlank { "chrome" },
                vlessTransport = vlessTransport.trim().ifBlank { "tcp" },
                vlessPath = vlessPath.trim(),
                vlessHost = vlessHost.trim(),
                lastLatencyMs = existing?.lastLatencyMs,
                lastError = existing?.lastError,
                sortOrder = existing?.sortOrder ?: 0
            )
            proxyRepo.saveProxy(model)
            val currentSettings = settingsRepo.getSettingsOnce()
            if (currentSettings.activeProxyId.isBlank()) {
                settingsRepo.setActiveProxyId(id)
            }
        }
    }

    fun deleteProxy(proxyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            proxyRepo.deleteProxy(proxyId)
            val currentSettings = settingsRepo.getSettingsOnce()
            if (currentSettings.activeProxyId == proxyId) {
                val remaining = proxyRepo.getAllProxiesOnce()
                settingsRepo.setActiveProxyId(remaining.firstOrNull()?.id.orEmpty())
            }
        }
    }

    fun pingProxy(proxy: ProxyServer) {
        if (_pingingProxyIds.value.contains(proxy.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            _pingingProxyIds.update { it + proxy.id }
            try {
                val isRu = settings.value.language == AppLanguage.RU
                val result = ProxyHealthChecker.testProxy(proxy, isRu)
                proxyRepo.updateProxyHealth(
                    id = proxy.id,
                    latencyMs = if (result.success) result.latencyMs else null,
                    error = if (result.success) null else result.errorMessage
                )
                if (result.success && result.latencyMs != null) {
                    TunnelRuntimeState.appendLog(
                        "INFO",
                        "Ping ${proxy.name} (${proxy.endpointLabel}): ${result.latencyMs} ms"
                    )
                } else {
                    TunnelRuntimeState.appendLog(
                        "WARN",
                        "Ping failed ${proxy.name}: ${result.errorMessage ?: "error"}"
                    )
                }
            } finally {
                _pingingProxyIds.update { it - proxy.id }
            }
        }
    }

    fun checkAllProxies() {
        if (_isCheckingAllProxies.value) return
        val targets = proxies.value
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isCheckingAllProxies.value = true
            val semaphore = Semaphore(4)
            val isRu = settings.value.language == AppLanguage.RU
            try {
                targets.map { proxy ->
                    async {
                        semaphore.withPermit {
                            _pingingProxyIds.update { it + proxy.id }
                            try {
                                val res = ProxyHealthChecker.testProxy(proxy, isRu)
                                proxyRepo.updateProxyHealth(
                                    id = proxy.id,
                                    latencyMs = if (res.success) res.latencyMs else null,
                                    error = if (res.success) null else res.errorMessage
                                )
                            } finally {
                                _pingingProxyIds.update { it - proxy.id }
                            }
                        }
                    }
                }.awaitAll()
            } finally {
                _isCheckingAllProxies.value = false
            }
        }
    }

    fun refreshExternalIp() {
        if (_externalIp.value.isLoading) return
        viewModelScope.launch(Dispatchers.IO) {
            val isConnected = TunnelRuntimeState.status.value == TunnelStatus.CONNECTED
            val proxy = if (isConnected) activeProxyOrFirst() else null
            val isRu = settings.value.language == AppLanguage.RU
            _externalIp.update { it.copy(isLoading = true, errorMessage = null) }
            val result = ExternalIpChecker.fetchExternalIp(viaProxy = proxy, isRussian = isRu)
            _externalIp.value = result
        }
    }

    fun generateDisplaySingBoxConfig(): String {
        val currentSettings = settings.value
        val proxy = activeProxyOrFirst() ?: ProxyServer(
            id = "preview",
            name = "Proxy",
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = 1080
        )
        return SingBoxConfigGenerator.generate(
            proxy = proxy,
            settings = currentSettings,
            domainRules = domainRules.value,
            redactPasswords = true
        )
    }

    fun clearLogs() {
        TunnelRuntimeState.clearLogs()
    }

    fun exportLogsToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val strings = stringsFor(settings.value.language)
            val ok = runCatching {
                val content = TunnelRuntimeState.exportLogsText()
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                } ?: error("Cannot open output stream")
            }.isSuccess
            _snackbarMessage.value = if (ok) strings.logExported else strings.exportFailed
        }
    }

    // --- Split tunneling (apps & domains) ---

    fun ensureAppsLoaded(forceRefresh: Boolean = false) {
        val state = _installedAppsState.value
        if (state.isLoading || (state.loadedOnce && !forceRefresh)) return
        viewModelScope.launch(Dispatchers.IO) {
            _installedAppsState.update { it.copy(isLoading = true) }
            val apps = installedAppsRepo.getInstalledApps(forceRefresh = forceRefresh)
            _installedAppsState.update {
                it.copy(
                    isLoading = false,
                    loadedOnce = true,
                    allApps = StableList(apps)
                )
            }
        }
    }

    fun updateAppSearchQuery(query: String) {
        _installedAppsState.update { it.copy(searchQuery = query) }
    }

    fun updateAppFilterTab(tab: AppFilterTab) {
        _installedAppsState.update { it.copy(filterTab = tab) }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.setSplitTunnelMode(mode)
        }
    }

    fun toggleAppSelection(packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.toggleAndroidSplitApp(packageName)
        }
    }

    fun selectVisibleApps(visiblePackages: List<String>) {
        if (visiblePackages.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val current = settingsRepo.getSettingsOnce().androidSplitTunnelApps
            settingsRepo.setAndroidSplitTunnelApps(current + visiblePackages)
        }
    }

    fun clearAllSelectedApps() {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.setAndroidSplitTunnelApps(emptySet())
        }
    }

    suspend fun loadAppIcon(packageName: String): ImageBitmap? =
        installedAppsRepo.loadAppIcon(packageName)

    fun addDomainRule(pattern: String, matchType: DomainMatchType, action: DomainRuleAction) {
        val normalized = ProxyValidator.normalizeDomainPattern(pattern)
        if (normalized.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            proxyRepo.saveDomainRule(
                DomainRule(
                    id = UUID.randomUUID().toString(),
                    pattern = normalized,
                    matchType = matchType,
                    action = action
                )
            )
        }
    }

    fun deleteDomainRule(ruleId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            proxyRepo.deleteDomainRule(ruleId)
        }
    }

    // --- Settings ---

    fun setDnsProvider(provider: DnsProvider) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setDnsProvider(provider) }
    }

    fun setCustomDns(dns: String) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setCustomDns(dns) }
    }

    fun setMtu(mtu: Int) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setMtu(mtu) }
    }

    fun setBypassLan(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setBypassLan(enabled) }
    }

    fun setIpv6Block(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setIpv6Block(enabled) }
    }

    fun setQuicBlock(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setQuicBlock(enabled) }
    }

    fun setTlsFragment(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setTlsFragment(enabled) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setAutoStartOnBoot(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setThemeMode(mode) }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch(Dispatchers.IO) { settingsRepo.setLanguage(language) }
    }

    // --- Desktop-compatible JSON Backup ---

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = settingsRepo.getSettingsOnce()
            val allProxies = proxyRepo.getAllProxiesOnce()
            val strings = stringsFor(currentSettings.language)
            val ok = runCatching {
                val json = DesktopBackupCodec.exportToJson(
                    settings = currentSettings,
                    proxies = allProxies
                )
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(json.toByteArray(Charsets.UTF_8))
                } ?: error("Unable to open output stream")
            }.isSuccess
            _snackbarMessage.value = if (ok) strings.exportSuccess else strings.exportFailed
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = settingsRepo.getSettingsOnce()
            val strings = stringsFor(currentSettings.language)
            val rawJson = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
                    stream.bufferedReader(Charsets.UTF_8).readText()
                }
            }.getOrNull()

            if (rawJson.isNullOrBlank()) {
                _snackbarMessage.value = strings.importFailed
                return@launch
            }

            val result = DesktopBackupCodec.importFromJson(rawJson, currentSettings)
            result.onSuccess { imported ->
                if (imported.importedProxies.isNotEmpty()) {
                    proxyRepo.saveProxiesBatch(imported.importedProxies)
                }
                settingsRepo.applyImportedSettings(imported.mergedSettings)
                TunnelRuntimeState.appendLog(
                    "INFO",
                    "Imported ${imported.importedProxies.size} proxy node(s) from JSON backup"
                )
                _snackbarMessage.value = strings.importSuccess
            }.onFailure {
                _snackbarMessage.value = strings.importFailed
            }
        }
    }

    // --- Updates ---

    fun checkForUpdates(manual: Boolean) {
        if (_updateUiState.value.isChecking) return
        viewModelScope.launch(Dispatchers.IO) {
            val strings = stringsFor(settings.value.language)
            _updateUiState.update {
                it.copy(
                    isChecking = true,
                    statusMessage = if (manual) strings.checkingUpdates else it.statusMessage,
                    isError = false
                )
            }
            val outcome = AppUpdateManager.checkForUpdate()
            AppUpdateManager.markChecked(getApplication())
            withContext(Dispatchers.Main) {
                when (outcome) {
                    is UpdateCheckOutcome.UpdateAvailable -> {
                        _updateUiState.value = UpdateUiState(
                            isChecking = false,
                            availableUpdate = outcome.info,
                            showDialog = true,
                            statusMessage = "${strings.updateAvailableTitle}: v${outcome.info.versionName}",
                            isError = false
                        )
                    }
                    is UpdateCheckOutcome.UpToDate -> {
                        _updateUiState.value = UpdateUiState(
                            isChecking = false,
                            availableUpdate = null,
                            showDialog = false,
                            statusMessage = if (manual) strings.upToDateMessage else null,
                            isError = false
                        )
                    }
                    is UpdateCheckOutcome.Error -> {
                        val errText = when (outcome.reason) {
                            UpdateErrorKind.NOT_FOUND_404 -> strings.updateErr404
                            UpdateErrorKind.RATE_LIMITED -> strings.updateErrRateLimit
                            UpdateErrorKind.NO_NETWORK -> strings.updateErrNoNetwork
                            UpdateErrorKind.UNKNOWN -> strings.updateErrUnknown
                        }
                        _updateUiState.value = UpdateUiState(
                            isChecking = false,
                            availableUpdate = null,
                            showDialog = false,
                            statusMessage = if (manual) errText else null,
                            isError = manual
                        )
                    }
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _updateUiState.update { it.copy(showDialog = false) }
    }

    fun openInstallPermissionSettings() {
        AppUpdateManager.openInstallPermissionSettings(getApplication())
    }

    fun downloadAndInstallUpdate() {
        val current = _updateUiState.value
        val info = current.availableUpdate ?: return
        if (current.isDownloading) return

        val appContext = getApplication<Application>()
        val strings = stringsFor(settings.value.language)

        // Reuse already downloaded and verified APK if present
        val existingPath = current.downloadedApkPath
        if (!existingPath.isNullOrBlank()) {
            val file = File(existingPath)
            if (file.exists() && AppUpdateManager.isValidApkForApp(appContext, file)) {
                launchApkInstallerOrRequestPermission(appContext, file, strings.installPermissionHint)
                return
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            _updateUiState.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    needsInstallPermission = false,
                    isError = false,
                    statusMessage = "${strings.downloadingUpdate} v${info.versionName}..."
                )
            }

            val outcome = AppUpdateManager.downloadApk(
                context = appContext,
                info = info,
                onProgress = { progress ->
                    _updateUiState.update { it.copy(downloadProgress = progress) }
                }
            )

            withContext(Dispatchers.Main) {
                when (outcome) {
                    is ApkDownloadOutcome.Success -> {
                        _updateUiState.update {
                            it.copy(
                                isDownloading = false,
                                downloadProgress = 1f,
                                downloadedApkPath = outcome.apkFile.absolutePath,
                                isError = false
                            )
                        }
                        launchApkInstallerOrRequestPermission(
                            appContext,
                            outcome.apkFile,
                            strings.installPermissionHint
                        )
                    }
                    is ApkDownloadOutcome.Failure -> {
                        _updateUiState.update {
                            it.copy(
                                isDownloading = false,
                                isError = true,
                                statusMessage = "${strings.downloadFailed}: ${outcome.reason}"
                            )
                        }
                    }
                }
            }
        }
    }

    private fun launchApkInstallerOrRequestPermission(
        appContext: Application,
        apkFile: File,
        permissionHint: String
    ) {
        if (!AppUpdateManager.canRequestPackageInstalls(appContext)) {
            _updateUiState.update {
                it.copy(
                    needsInstallPermission = true,
                    statusMessage = permissionHint,
                    isError = false
                )
            }
            AppUpdateManager.openInstallPermissionSettings(appContext)
            return
        }
        _updateUiState.update { it.copy(needsInstallPermission = false) }
        AppUpdateManager.triggerPackageInstall(appContext, apkFile)
    }
}
