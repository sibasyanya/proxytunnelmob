package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.LogFormatter
import com.example.model.TunnelStatus
import com.example.ui.MainViewModel
import com.example.ui.components.FastActionButton
import com.example.ui.components.FastCard
import com.example.ui.components.HelpIconButton
import com.example.ui.components.ThroughputChart
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.LocalExtendedColors

private val SelectorShape = RoundedCornerShape(10.dp)
private val LogBoxShape = RoundedCornerShape(8.dp)

@Composable
fun HomeTabContent(
    viewModel: MainViewModel,
    onRequestConnect: () -> Unit,
    onExportLogClick: () -> Unit,
    onShowHelp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val extended = LocalExtendedColors.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val proxies by viewModel.proxies.collectAsStateWithLifecycle()
    val status by viewModel.tunnelStatus.collectAsStateWithLifecycle()
    val engineName by viewModel.activeEngineName.collectAsStateWithLifecycle()
    val tunnelError by viewModel.tunnelError.collectAsStateWithLifecycle()
    val trafficStats by viewModel.trafficStats.collectAsStateWithLifecycle()
    val externalIp by viewModel.externalIp.collectAsStateWithLifecycle()
    val logs by viewModel.coreLogs.collectAsStateWithLifecycle()
    val pingingIds by viewModel.pingingProxyIds.collectAsStateWithLifecycle()
    val hasPendingChanges by viewModel.hasPendingTunnelChanges.collectAsStateWithLifecycle()

    val activeProxy = remember(proxies, settings.activeProxyId) {
        proxies.firstOrNull { it.id == settings.activeProxyId } ?: proxies.firstOrNull()
    }
    val isPingingActive = activeProxy != null && pingingIds.contains(activeProxy.id)

    var proxyMenuExpanded by remember { mutableStateOf(false) }
    var logExpanded by rememberSaveable { mutableStateOf(false) }
    var showConfigDialog by remember { mutableStateOf(false) }

    val statusColor = when (status) {
        TunnelStatus.CONNECTED -> extended.statusConnected
        TunnelStatus.CONNECTING -> extended.statusWarning
        TunnelStatus.ERROR -> MaterialTheme.colorScheme.error
        TunnelStatus.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusText = when (status) {
        TunnelStatus.CONNECTED -> strings.statusConnected
        TunnelStatus.CONNECTING -> strings.statusConnecting
        TunnelStatus.ERROR -> strings.statusError
        TunnelStatus.DISCONNECTED -> strings.statusDisconnected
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
            // Pending changes banner when connected
            if (hasPendingChanges) {
                item(key = "pending_changes", contentType = "banner") {
                    FastCard(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                        contentPadding = 12.dp,
                        verticalSpacing = 8.dp
                    ) {
                        Text(
                            text = strings.applyChangesNote,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        FastActionButton(
                            text = strings.applyChanges,
                            onClick = viewModel::restartTunnel,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_apply_changes_button")
                        )
                    }
                }
            }

            // 1. Primary Tunnel Control & Proxy Selector Card
            item(key = "tunnel_control", contentType = "control") {
                FastCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (status == TunnelStatus.CONNECTED && engineName.isNotBlank()) {
                            Text(
                                text = engineName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (!tunnelError.isNullOrBlank()) {
                        Text(
                            text = tunnelError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    val buttonColor = when (status) {
                        TunnelStatus.CONNECTED -> MaterialTheme.colorScheme.error
                        TunnelStatus.CONNECTING -> MaterialTheme.colorScheme.secondary
                        TunnelStatus.DISCONNECTED, TunnelStatus.ERROR -> MaterialTheme.colorScheme.primary
                    }
                    val buttonContentColor = when (status) {
                        TunnelStatus.CONNECTED -> MaterialTheme.colorScheme.onError
                        TunnelStatus.CONNECTING -> MaterialTheme.colorScheme.onSecondary
                        TunnelStatus.DISCONNECTED, TunnelStatus.ERROR -> MaterialTheme.colorScheme.onPrimary
                    }
                    val buttonText = when (status) {
                        TunnelStatus.CONNECTED -> strings.disconnectTunnel
                        TunnelStatus.CONNECTING -> strings.connecting
                        TunnelStatus.DISCONNECTED, TunnelStatus.ERROR -> strings.connectTunnel
                    }

                    FastActionButton(
                        text = buttonText,
                        icon = Icons.Filled.PowerSettingsNew,
                        enabled = activeProxy != null || status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING,
                        containerColor = buttonColor,
                        contentColor = buttonContentColor,
                        onClick = {
                            if (status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING) {
                                viewModel.stopTunnel()
                            } else {
                                onRequestConnect()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("tunnel_toggle_button")
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // Active proxy selector
                    Text(
                        text = strings.activeProxy,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Box(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(SelectorShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant, SelectorShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, SelectorShape)
                                .clickable(enabled = proxies.isNotEmpty(), role = Role.DropdownList) {
                                    proxyMenuExpanded = true
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("active_proxy_selector"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (activeProxy != null) {
                                    Text(
                                        text = activeProxy.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${activeProxy.protocol.displayLabel} · ${activeProxy.endpointLabel}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Text(
                                        text = strings.noProxySelected,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = strings.addProxyFirst,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (activeProxy?.lastLatencyMs != null) {
                                Text(
                                    text = LogFormatter.formatLatency(activeProxy.lastLatencyMs, strings.isRussian),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = extended.statusConnected,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                            } else if (!activeProxy?.lastError.isNullOrBlank()) {
                                Text(
                                    text = strings.statusError,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                            }
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        DropdownMenu(
                            expanded = proxyMenuExpanded,
                            onDismissRequest = { proxyMenuExpanded = false }
                        ) {
                            proxies.forEach { node ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = node.name,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            Text(
                                                text = "${node.protocol.displayLabel} · ${node.endpointLabel}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.selectActiveProxy(node.id)
                                        proxyMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FastActionButton(
                            text = if (isPingingActive) strings.checkingPing else strings.checkPing,
                            icon = Icons.Outlined.NetworkCheck,
                            enabled = activeProxy != null && !isPingingActive,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            onClick = { activeProxy?.let(viewModel::pingProxy) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("check_ping_button")
                        )
                        HelpIconButton(
                            contentDescription = strings.helpTitle,
                            onClick = { onShowHelp(strings.helpPing) }
                        )
                    }

                    if (!activeProxy?.lastError.isNullOrBlank()) {
                        Text(
                            text = activeProxy!!.lastError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // 2. Speed & Traffic Card + 20s Minimalist Chart
            item(key = "traffic_card", contentType = "traffic") {
                val rxSpeedText = remember(trafficStats.rxSpeedBps, strings.isRussian) {
                    LogFormatter.formatSpeed(trafficStats.rxSpeedBps, strings.isRussian)
                }
                val txSpeedText = remember(trafficStats.txSpeedBps, strings.isRussian) {
                    LogFormatter.formatSpeed(trafficStats.txSpeedBps, strings.isRussian)
                }
                val rxTotalText = remember(trafficStats.totalRxBytes, strings.isRussian) {
                    LogFormatter.formatBytes(trafficStats.totalRxBytes, strings.isRussian)
                }
                val txTotalText = remember(trafficStats.totalTxBytes, strings.isRussian) {
                    LogFormatter.formatBytes(trafficStats.totalTxBytes, strings.isRussian)
                }

                FastCard {
                    Text(
                        text = strings.throughput20s,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        MetricCell(
                            label = strings.downloadSpeed,
                            value = rxSpeedText,
                            subValue = "${strings.sessionReceived}: $rxTotalText",
                            accentColor = extended.chartDownload,
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = strings.uploadSpeed,
                            value = txSpeedText,
                            subValue = "${strings.sessionSent}: $txTotalText",
                            accentColor = extended.chartUpload,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ThroughputChart(
                        history = trafficStats.history,
                        isRussian = strings.isRussian,
                        downloadLabel = strings.downloadSpeed,
                        uploadLabel = strings.uploadSpeed
                    )
                }
            }

            // 3. External IP & Geolocation Card
            item(key = "external_ip", contentType = "ip") {
                FastCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = strings.externalIpTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = viewModel::refreshExternalIp,
                            enabled = !externalIp.isLoading,
                            modifier = Modifier.testTag("refresh_ip_button")
                        ) {
                            if (externalIp.isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = strings.refresh,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    if (externalIp.ip.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = externalIp.ip,
                                style = MaterialTheme.typography.titleMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (externalIp.viaProxy) strings.viaProxyLabel else strings.directConnectionLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (externalIp.viaProxy) extended.statusConnected else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val location = listOf(externalIp.city, externalIp.country)
                            .filter { it.isNotBlank() }
                            .joinToString(", ")
                        if (location.isNotBlank()) {
                            Text(
                                text = location,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (externalIp.isp.isNotBlank()) {
                            Text(
                                text = externalIp.isp,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (!externalIp.errorMessage.isNullOrBlank()) {
                        Text(
                            text = externalIp.errorMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Text(
                            text = strings.ipNotChecked,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 4. Collapsible Core Event Log Card (theme-aware Light/Dark!)
            item(key = "core_log", contentType = "log") {
                FastCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { logExpanded = !logExpanded }
                            .testTag("toggle_log_panel"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${strings.coreEventLog} (${logs.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Icon(
                            imageVector = if (logExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (logExpanded) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FastActionButton(
                                text = strings.singBoxConfig,
                                icon = Icons.Outlined.Code,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                borderColor = MaterialTheme.colorScheme.outlineVariant,
                                onClick = { showConfigDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("view_singbox_config_button")
                            )
                            IconButton(
                                onClick = onExportLogClick,
                                modifier = Modifier.testTag("export_log_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = strings.exportLog,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = viewModel::clearLogs,
                                modifier = Modifier.testTag("clear_log_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = strings.clearLog,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 260.dp)
                                .clip(LogBoxShape)
                                .background(extended.logSurface, LogBoxShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, LogBoxShape)
                                .padding(12.dp)
                        ) {
                            if (logs.isEmpty()) {
                                Text(
                                    text = strings.logEmpty,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extended.logTimestamp
                                )
                            } else {
                                val scrollState = rememberScrollState()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(scrollState),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    logs.takeLast(120).forEach { entry ->
                                        Text(
                                            text = "${entry.timestamp} [${entry.level}] ${entry.message}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = when (entry.level) {
                                                "ERROR" -> MaterialTheme.colorScheme.error
                                                "WARN" -> extended.statusWarning
                                                else -> extended.logText
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConfigDialog) {
        val configJson = remember(settings, proxies) {
            viewModel.generateDisplaySingBoxConfig()
        }
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showConfigDialog = false },
            title = {
                Text(
                    text = strings.singBoxConfig,
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .clip(LogBoxShape)
                        .background(extended.logSurface, LogBoxShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, LogBoxShape)
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = configJson,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = extended.logText
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(configJson))
                        viewModel.showMessage(strings.copied)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(strings.copy)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfigDialog = false }) {
                    Text(strings.close)
                }
            }
        )
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    subValue: String,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(SelectorShape)
            .background(MaterialTheme.colorScheme.surfaceVariant, SelectorShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Text(
            text = subValue,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
