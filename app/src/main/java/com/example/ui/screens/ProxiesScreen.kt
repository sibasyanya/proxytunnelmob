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
import androidx.compose.material.icons.outlined.ContentPaste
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.LogFormatter
import com.example.core.VlessUriParser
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
                                val meta = remember(proxy, strings.authTag) {
                                    buildString {
                                        append(proxy.protocol.displayLabel)
                                        append(" · ")
                                        append(proxy.endpointLabel)
                                        if (proxy.isVless && proxy.realityServerName.isNotBlank()) {
                                            append(" · ")
                                            append(proxy.realityServerName)
                                        } else if (!proxy.isVless && proxy.hasAuth) {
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
            onSave = { draft ->
                viewModel.saveProxy(
                    existingId = editingProxy?.id,
                    name = draft.name,
                    protocol = draft.protocol,
                    host = draft.host,
                    port = draft.port,
                    username = draft.username,
                    password = draft.password,
                    vlessUuid = draft.vlessUuid,
                    vlessFlow = draft.vlessFlow,
                    vlessSecurity = draft.vlessSecurity,
                    realityPublicKey = draft.realityPublicKey,
                    realityShortId = draft.realityShortId,
                    realityServerName = draft.realityServerName,
                    realityFingerprint = draft.realityFingerprint,
                    vlessTransport = draft.vlessTransport,
                    vlessPath = draft.vlessPath,
                    vlessHost = draft.vlessHost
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

private data class ProxyDraft(
    val name: String,
    val protocol: ProxyProtocol,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val vlessUuid: String,
    val vlessFlow: String,
    val vlessSecurity: String,
    val realityPublicKey: String,
    val realityShortId: String,
    val realityServerName: String,
    val realityFingerprint: String,
    val vlessTransport: String,
    val vlessPath: String,
    val vlessHost: String
)

private val UtlsFingerprints = listOf("chrome", "firefox", "safari", "ios", "android", "randomized")

@Composable
private fun ProxyEditorDialog(
    initial: ProxyServer?,
    onDismiss: () -> Unit,
    onSave: (ProxyDraft) -> Unit
) {
    val strings = LocalAppStrings.current
    val clipboard = LocalClipboardManager.current

    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var protocol by remember(initial) { mutableStateOf(initial?.protocol ?: ProxyProtocol.SOCKS5) }
    var host by remember(initial) { mutableStateOf(initial?.host.orEmpty()) }
    var portText by remember(initial) { mutableStateOf(initial?.port?.toString() ?: "1080") }
    var username by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
    var passwordVisible by remember { mutableStateOf(false) }

    // VLESS Reality fields
    var vlessUriInput by remember(initial) { mutableStateOf("") }
    var vlessUriFeedback by remember(initial) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var vlessUuid by remember(initial) { mutableStateOf(initial?.vlessUuid.orEmpty()) }
    var vlessFlow by remember(initial) { mutableStateOf(initial?.vlessFlow ?: "xtls-rprx-vision") }
    var vlessSecurity by remember(initial) { mutableStateOf(initial?.vlessSecurity ?: "reality") }
    var realityPublicKey by remember(initial) { mutableStateOf(initial?.realityPublicKey.orEmpty()) }
    var realityShortId by remember(initial) { mutableStateOf(initial?.realityShortId.orEmpty()) }
    var realityServerName by remember(initial) { mutableStateOf(initial?.realityServerName.orEmpty()) }
    var realityFingerprint by remember(initial) { mutableStateOf(initial?.realityFingerprint ?: "chrome") }
    var vlessTransport by remember(initial) { mutableStateOf(initial?.vlessTransport ?: "tcp") }
    var vlessPath by remember(initial) { mutableStateOf(initial?.vlessPath.orEmpty()) }
    var vlessHost by remember(initial) { mutableStateOf(initial?.vlessHost.orEmpty()) }

    var attemptedSubmit by remember { mutableStateOf(false) }

    val validation = remember(host, portText) {
        ProxyValidator.validateProxyForm(host, portText)
    }
    val uuidError = protocol == ProxyProtocol.VLESS && !ProxyValidator.isValidUuid(vlessUuid)
    val sniError = protocol == ProxyProtocol.VLESS &&
        vlessSecurity.equals("reality", ignoreCase = true) &&
        realityServerName.trim().isEmpty()
    val pbkError = protocol == ProxyProtocol.VLESS &&
        vlessSecurity.equals("reality", ignoreCase = true) &&
        realityPublicKey.trim().isEmpty()
    val isFormValid = validation.isValid && !uuidError && !sniError && !pbkError

    fun applyParsedVless(rawUri: String) {
        VlessUriParser.parse(rawUri).onSuccess { parsed ->
            protocol = ProxyProtocol.VLESS
            name = parsed.name
            host = parsed.host
            portText = parsed.port.toString()
            vlessUuid = parsed.vlessUuid
            vlessFlow = parsed.vlessFlow
            vlessSecurity = parsed.vlessSecurity
            realityPublicKey = parsed.realityPublicKey
            realityShortId = parsed.realityShortId
            realityServerName = parsed.realityServerName
            realityFingerprint = parsed.realityFingerprint
            vlessTransport = parsed.vlessTransport
            vlessPath = parsed.vlessPath
            vlessHost = parsed.vlessHost
            vlessUriFeedback = strings.vlessUriImported to false
        }.onFailure {
            vlessUriFeedback = strings.vlessUriInvalid to true
        }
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProxyProtocol.entries.forEach { option ->
                        val selected = protocol == option
                        val shortLabel = when (option) {
                            ProxyProtocol.SOCKS5 -> "SOCKS5"
                            ProxyProtocol.HTTP -> "HTTP"
                            ProxyProtocol.VLESS -> "VLESS"
                        }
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
                                    if (initial == null && (portText == "1080" || portText == "8080" || portText == "443")) {
                                        portText = when (option) {
                                            ProxyProtocol.SOCKS5 -> "1080"
                                            ProxyProtocol.HTTP -> "8080"
                                            ProxyProtocol.VLESS -> "443"
                                        }
                                    }
                                }
                                .testTag("protocol_chip_${option.wireValue}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = shortLabel,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }

                if (protocol == ProxyProtocol.VLESS) {
                    OutlinedTextField(
                        value = vlessUriInput,
                        onValueChange = {
                            vlessUriInput = it
                            vlessUriFeedback = null
                            if (it.trim().startsWith("vless://", ignoreCase = true) && it.contains("@")) {
                                applyParsedVless(it)
                            }
                        },
                        label = { Text(strings.importVlessUri) },
                        placeholder = { Text(strings.vlessUriPlaceholder) },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val clip = clipboard.getText()?.text.orEmpty()
                                    if (clip.isNotBlank()) {
                                        vlessUriInput = clip
                                        applyParsedVless(clip)
                                    } else if (vlessUriInput.isNotBlank()) {
                                        applyParsedVless(vlessUriInput)
                                    }
                                },
                                modifier = Modifier.testTag("paste_vless_uri_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentPaste,
                                    contentDescription = strings.importVlessUri
                                )
                            }
                        },
                        supportingText = vlessUriFeedback?.let { (msg, isErr) ->
                            {
                                Text(
                                    text = msg,
                                    color = if (isErr) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary
                                )
                            }
                        },
                        isError = vlessUriFeedback?.second == true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vless_uri_input")
                    )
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

                if (protocol == ProxyProtocol.VLESS) {
                    OutlinedTextField(
                        value = vlessUuid,
                        onValueChange = { vlessUuid = it },
                        label = { Text(strings.fieldVlessUuid) },
                        placeholder = { Text("xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx") },
                        isError = attemptedSubmit && uuidError,
                        supportingText = if (attemptedSubmit && uuidError) {
                            { Text(strings.invalidUuid) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vless_uuid_input")
                    )

                    OutlinedTextField(
                        value = realityServerName,
                        onValueChange = { realityServerName = it },
                        label = { Text(strings.fieldRealitySni) },
                        placeholder = { Text("www.microsoft.com") },
                        isError = attemptedSubmit && sniError,
                        supportingText = if (attemptedSubmit && sniError) {
                            { Text(strings.invalidRealitySni) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reality_sni_input")
                    )

                    OutlinedTextField(
                        value = realityPublicKey,
                        onValueChange = { realityPublicKey = it },
                        label = { Text(strings.fieldRealityPublicKey) },
                        isError = attemptedSubmit && pbkError,
                        supportingText = if (attemptedSubmit && pbkError) {
                            { Text(strings.invalidRealityKey) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reality_pbk_input")
                    )

                    OutlinedTextField(
                        value = realityShortId,
                        onValueChange = { realityShortId = it.trim().take(16) },
                        label = { Text(strings.fieldRealityShortId) },
                        placeholder = { Text("a1b2c3d4") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reality_sid_input")
                    )

                    OutlinedTextField(
                        value = vlessFlow,
                        onValueChange = { vlessFlow = it },
                        label = { Text(strings.fieldVlessFlow) },
                        placeholder = { Text("xtls-rprx-vision") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vless_flow_input")
                    )

                    Text(
                        text = strings.fieldFingerprint,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        UtlsFingerprints.chunked(3).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowItems.forEach { fp ->
                                    val selected = realityFingerprint.equals(fp, ignoreCase = true)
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
                                                realityFingerprint = fp
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = fp,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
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
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    attemptedSubmit = true
                    if (isFormValid) {
                        onSave(
                            ProxyDraft(
                                name = name,
                                protocol = protocol,
                                host = host,
                                port = validation.parsedPort,
                                username = username,
                                password = password,
                                vlessUuid = vlessUuid,
                                vlessFlow = vlessFlow,
                                vlessSecurity = vlessSecurity,
                                realityPublicKey = realityPublicKey,
                                realityShortId = realityShortId,
                                realityServerName = realityServerName,
                                realityFingerprint = realityFingerprint,
                                vlessTransport = vlessTransport,
                                vlessPath = vlessPath,
                                vlessHost = vlessHost
                            )
                        )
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
