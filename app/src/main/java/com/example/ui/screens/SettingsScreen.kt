package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.model.AppLanguage
import com.example.model.DnsProvider
import com.example.model.ThemeMode
import com.example.ui.MainViewModel
import com.example.ui.UpdateUiState
import com.example.ui.components.FastActionButton
import com.example.ui.components.FastCard
import com.example.ui.components.HelpIconButton
import com.example.ui.i18n.LocalAppStrings

private val SegmentedShape = RoundedCornerShape(8.dp)

@Composable
fun SettingsTabContent(
    viewModel: MainViewModel,
    updateUiState: UpdateUiState,
    onOpenBatterySettings: () -> Unit,
    onExportJsonClick: () -> Unit,
    onImportJsonClick: () -> Unit,
    onShowHelp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var customDnsText by remember { mutableStateOf(settings.customDns) }
    var mtuText by remember { mutableStateOf(settings.mtu.toString()) }

    LaunchedEffect(settings.customDns) {
        if (settings.customDns != customDnsText) customDnsText = settings.customDns
    }
    LaunchedEffect(settings.mtu) {
        if (settings.mtu.toString() != mtuText) mtuText = settings.mtu.toString()
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Updates card (single "Check for updates" button, no repo URL field)
            item(key = "updates_card", contentType = "updates") {
                FastCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.updatesSectionTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${strings.currentVersionLabel}: v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    updateUiState.statusMessage?.let { statusMsg ->
                        Text(
                            text = statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateUiState.isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    if (updateUiState.isDownloading) {
                        val percent = (updateUiState.downloadProgress * 100f).toInt().coerceIn(0, 100)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { updateUiState.downloadProgress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                            )
                            Text(
                                text = "$percent %",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (updateUiState.availableUpdate != null) {
                        val actionLabel = when {
                            updateUiState.isDownloading -> "${strings.downloadingUpdate}..."
                            updateUiState.needsInstallPermission -> strings.openInstallSettings
                            updateUiState.downloadedApkPath != null ->
                                "${strings.installDownloadedUpdate} v${updateUiState.availableUpdate.versionName}"
                            else ->
                                "${strings.downloadAndInstall} v${updateUiState.availableUpdate.versionName}"
                        }
                        FastActionButton(
                            text = actionLabel,
                            icon = Icons.Outlined.Download,
                            enabled = !updateUiState.isDownloading,
                            onClick = {
                                if (updateUiState.needsInstallPermission) {
                                    viewModel.openInstallPermissionSettings()
                                } else {
                                    viewModel.downloadAndInstallUpdate()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("download_install_update_button")
                        )
                    }

                    FastActionButton(
                        text = if (updateUiState.isChecking) strings.checkingUpdates else strings.checkUpdates,
                        icon = Icons.Outlined.SystemUpdate,
                        enabled = !updateUiState.isChecking && !updateUiState.isDownloading,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        borderColor = MaterialTheme.colorScheme.outlineVariant,
                        onClick = { viewModel.checkForUpdates(manual = true) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("check_updates_button")
                    )
                }
            }

            // 2. Protected DNS Resolver
            item(key = "dns_card", contentType = "dns") {
                FastCard(verticalSpacing = 4.dp) {
                    SectionHeaderWithHelp(
                        title = strings.dnsSectionTitle,
                        helpDescription = strings.helpTitle,
                        onHelpClick = { onShowHelp(strings.helpDns) }
                    )

                    val dnsOptions = listOf(
                        DnsProvider.CLOUDFLARE to strings.dnsCloudflare,
                        DnsProvider.GOOGLE to strings.dnsGoogle,
                        DnsProvider.QUAD9 to strings.dnsQuad9,
                        DnsProvider.TCP to strings.dnsTcp,
                        DnsProvider.CUSTOM to strings.dnsCustom
                    )

                    dnsOptions.forEach { (provider, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(SegmentedShape)
                                .clickable(role = Role.RadioButton) {
                                    viewModel.setDnsProvider(provider)
                                }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.dnsProvider == provider,
                                onClick = null
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }

                    if (settings.dnsProvider == DnsProvider.CUSTOM) {
                        OutlinedTextField(
                            value = customDnsText,
                            onValueChange = {
                                customDnsText = it
                                viewModel.setCustomDns(it)
                            },
                            placeholder = { Text(strings.customDnsPlaceholder) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .testTag("custom_dns_input")
                        )
                    }
                }
            }

            // 3. Network & Tunnel Options (MTU, Bypass LAN, IPv6, QUIC, Auto-start, Battery)
            item(key = "network_card", contentType = "network") {
                FastCard(verticalSpacing = 8.dp) {
                    SectionHeaderWithHelp(
                        title = strings.mtuLabel,
                        helpDescription = strings.helpTitle,
                        onHelpClick = { onShowHelp(strings.helpMtu) }
                    )

                    OutlinedTextField(
                        value = mtuText,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(4)
                            mtuText = digits
                            digits.toIntOrNull()?.let { parsed ->
                                if (parsed in 1280..1500) {
                                    viewModel.setMtu(parsed)
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mtu_input")
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingToggleRow(
                        title = strings.bypassLanTitle,
                        checked = settings.bypassLan,
                        onCheckedChange = viewModel::setBypassLan,
                        onHelpClick = { onShowHelp(strings.helpBypassLan) },
                        testTag = "switch_bypass_lan"
                    )

                    SettingToggleRow(
                        title = strings.ipv6BlockTitle,
                        checked = settings.ipv6Block,
                        onCheckedChange = viewModel::setIpv6Block,
                        onHelpClick = { onShowHelp(strings.helpIpv6Block) },
                        testTag = "switch_ipv6_block"
                    )

                    SettingToggleRow(
                        title = strings.quicBlockTitle,
                        checked = settings.quicBlock,
                        onCheckedChange = viewModel::setQuicBlock,
                        onHelpClick = { onShowHelp(strings.helpQuicBlock) },
                        testTag = "switch_quic_block"
                    )

                    SettingToggleRow(
                        title = strings.tlsFragmentTitle,
                        checked = settings.tlsFragment,
                        onCheckedChange = viewModel::setTlsFragment,
                        onHelpClick = { onShowHelp(strings.helpTlsFragment) },
                        testTag = "switch_tls_fragment"
                    )

                    SettingToggleRow(
                        title = strings.autoStartTitle,
                        checked = settings.autoStartOnBoot,
                        onCheckedChange = viewModel::setAutoStartOnBoot,
                        onHelpClick = { onShowHelp(strings.helpAutoStart) },
                        testTag = "switch_auto_start"
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FastActionButton(
                            text = strings.batteryOptimizationButton,
                            icon = Icons.Outlined.BatterySaver,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = onOpenBatterySettings,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("battery_optimization_button")
                        )
                        HelpIconButton(
                            contentDescription = strings.helpTitle,
                            onClick = { onShowHelp(strings.helpBattery) }
                        )
                    }
                }
            }

            // 4. Appearance & Language (RU / EN)
            item(key = "appearance_card", contentType = "appearance") {
                FastCard {
                    Text(
                        text = strings.appearanceTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val themes = listOf(
                            ThemeMode.SYSTEM to strings.themeSystem,
                            ThemeMode.LIGHT to strings.themeLight,
                            ThemeMode.DARK to strings.themeDark
                        )
                        themes.forEach { (mode, label) ->
                            SegmentedChoice(
                                label = label,
                                selected = settings.themeMode == mode,
                                onClick = { viewModel.setThemeMode(mode) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_${mode.wireValue}_button")
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Text(
                        text = strings.languageTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SegmentedChoice(
                            label = "Русский",
                            selected = settings.language == AppLanguage.RU,
                            onClick = { viewModel.setLanguage(AppLanguage.RU) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("lang_ru_button")
                        )
                        SegmentedChoice(
                            label = "English",
                            selected = settings.language == AppLanguage.EN,
                            onClick = { viewModel.setLanguage(AppLanguage.EN) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("lang_en_button")
                        )
                    }
                }
            }

            // 5. Desktop-compatible JSON Backup (Export / Import via SAF)
            item(key = "backup_card", contentType = "backup") {
                FastCard {
                    SectionHeaderWithHelp(
                        title = strings.backupSectionTitle,
                        helpDescription = strings.helpTitle,
                        onHelpClick = { onShowHelp(strings.helpBackup) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FastActionButton(
                            text = strings.exportJson,
                            icon = Icons.Outlined.Upload,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = onExportJsonClick,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_json_button")
                        )
                        FastActionButton(
                            text = strings.importJson,
                            icon = Icons.Outlined.Download,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = onImportJsonClick,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("import_json_button")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeaderWithHelp(
    title: String,
    helpDescription: String,
    onHelpClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        HelpIconButton(
            contentDescription = helpDescription,
            onClick = onHelpClick
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onHelpClick: () -> Unit,
    testTag: String
) {
    val strings = LocalAppStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        HelpIconButton(
            contentDescription = strings.helpTitle,
            onClick = onHelpClick
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SegmentedChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(SegmentedShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                SegmentedShape
            )
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                SegmentedShape
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
    }
}
