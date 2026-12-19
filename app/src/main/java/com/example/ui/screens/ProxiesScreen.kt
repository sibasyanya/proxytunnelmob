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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.LogFormatter
import com.example.data.ProxyValidator
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.example.ui.MainViewModel
import com.example.ui.components.FastActionButton
import com.example.ui.components.FastCard
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.LocalExtendedColors

private val ProtocolChipShape = RoundedCornerShape(8.dp)

@Composable
fun ProxiesTabContent(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val extended = LocalExtendedColors.current

    val proxies by viewModel.proxies.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pingingIds by viewModel.pingingProxyIds.collectAsStateWithLifecycle()
    val isCheckingAll by viewModel.isCheckingAllProxies.collectAsStateWithLifecycle()

    var editingProxy by remember { mutableStateOf<ProxyServer?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var deletingProxy by remember { mutableStateOf<ProxyServer?>(null) }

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
            item(key = "proxies_actions", contentType = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FastActionButton(
                        text = strings.addProxy,
                        icon = Icons.Filled.Add,
                        onClick = { showAddDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_proxy_button")
                    )
                    FastActionButton(
                        text = if (isCheckingAll) strings.checkingNodes else strings.checkAllNodes,
                        icon = Icons.Outlined.NetworkCheck,
                        enabled = proxies.isNotEmpty() && !isCheckingAll,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        borderColor = MaterialTheme.colorScheme.outlineVariant,
                        onClick = viewModel::checkAllProxies,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("check_all_proxies_button")
                    )
                }
            }

            if (proxies.isEmpty()) {
                item(key = "empty_proxies", contentType = "empty") {
                    FastCard(contentPadding = 24.dp) {
                        Text(
                            text = strings.noProxiesEmpty,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(
                    items = proxies,
                    key = { it.id },
                    contentType = { "proxy_card" }
                ) { proxy ->
                    val isActive = proxy.id == settings.activeProxyId ||
                        (settings.activeProxyId.isBlank() && proxies.firstOrNull()?.id == proxy.id)
                    val isChecking = pingingIds.contains(proxy.id)

                    FastCard(
                        borderColor = if (isActive) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                        contentPadding = 12.dp,
                        verticalSpacing = 8.dp,
                        modifier = Modifier
                            .clickable(role = Role.RadioButton) {
                                viewModel.selectActiveProxy(proxy.id)
                            }
                            .testTag("proxy_item_${proxy.id}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (isActive) {
                                    Icons.Filled.CheckCircle
                                } else {
                                    Icons.Outlined.RadioButtonUnchecked
                                },
                                contentDescription = if (isActive) strings.activeTag else null,
                                tint = if (isActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(22.dp)
                            )

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = proxy.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = remember(proxy) {
                                    buildString {
                                        append(proxy.protocol.displayLabel)
                                        append(" · ")
                                        append(proxy.endpointLabel)
                                        if (proxy.hasAuth) {
                                            append(" · ")
                                            append(strings.authTag)
                                        }
                                    }
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (proxy.lastLatencyMs != null) {
                                    Text(
                                        text = LogFormatter.formatLatency(proxy.lastLatencyMs, strings.isRussian),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = extended.statusConnected
                                    )
                                } else if (!proxy.lastError.isNullOrBlank()) {
                                    Text(
                                        text = proxy.lastError,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            IconButton(
                                onClick = { viewModel.pingProxy(proxy) },
                                enabled = !isChecking
                            ) {
                                if (isChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.NetworkCheck,
                                        contentDescription = strings.checkPing,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            IconButton(onClick = { editingProxy = proxy }) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = strings.editProxy,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            IconButton(onClick = { deletingProxy = proxy }) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = strings.deleteProxy,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog || editingProxy != null) {
        ProxyEditorDialog(
            initial = editingProxy,
            onDismiss = {
                showAddDialog = false
                editingProxy = null
            },
            onSave = { name, protocol, host, port, username, password ->
                viewModel.saveProxy(
                    existingId = editingProxy?.id,
                    name = name,
                    protocol = protocol,
                    host = host,
                    port = port,
                    username = username,
                    password = password
                )
                showAddDialog = false
                editingProxy = null
            }
        )
    }

    deletingProxy?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProxy = null },
            title = { Text(strings.deleteProxy) },
            text = { Text("${strings.deleteProxyConfirm}\n${target.name} (${target.endpointLabel})") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteProxy(target.id)
                        deletingProxy = null
                    }
                ) {
                    Text(strings.deleteProxy, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProxy = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun ProxyEditorDialog(
    initial: ProxyServer?,
    onDismiss: () -> Unit,
    onSave: (String, ProxyProtocol, String, Int, String, String) -> Unit
) {
    val strings = LocalAppStrings.current

    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var protocol by remember(initial) { mutableStateOf(initial?.protocol ?: ProxyProtocol.SOCKS5) }
    var host by remember(initial) { mutableStateOf(initial?.host.orEmpty()) }
    var portText by remember(initial) { mutableStateOf(initial?.port?.toString() ?: "1080") }
    var username by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
    var passwordVisible by remember { mutableStateOf(false) }
    var attemptedSubmit by remember { mutableStateOf(false) }

    val validation = remember(host, portText) {
        ProxyValidator.validateProxyForm(host, portText)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initial == null) strings.addProxy else strings.editProxy,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = strings.fieldProtocol,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProxyProtocol.entries.forEach { option ->
                        val selected = protocol == option
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(ProtocolChipShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    ProtocolChipShape
                                )
                                .border(
                                    1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                    ProtocolChipShape
                                )
                                .clickable(role = Role.RadioButton) {
                                    protocol = option
                                    if (initial == null && (portText == "1080" || portText == "8080")) {
                                        portText = if (option == ProxyProtocol.SOCKS5) "1080" else "8080"
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = option.displayLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(strings.fieldName) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_name_input")
                )

                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(strings.fieldHost) },
                    placeholder = { Text("198.51.100.10") },
                    isError = attemptedSubmit && validation.hostError,
                    supportingText = if (attemptedSubmit && validation.hostError) {
                        { Text(strings.invalidHost) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_host_input")
                )

                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text(strings.fieldPort) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = attemptedSubmit && validation.portError,
                    supportingText = if (attemptedSubmit && validation.portError) {
                        { Text(strings.invalidPort) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_port_input")
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(strings.fieldUsername) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_username_input")
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(strings.fieldPassword) },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proxy_password_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    attemptedSubmit = true
                    if (validation.isValid) {
                        onSave(name, protocol, host, validation.parsedPort, username, password)
                    }
                },
                modifier = Modifier.testTag("proxy_save_button")
            ) {
                Text(strings.save)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}
