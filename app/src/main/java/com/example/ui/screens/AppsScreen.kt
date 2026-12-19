package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.AppFilterTab
import com.example.model.DomainMatchType
import com.example.model.DomainRuleAction
import com.example.model.InstalledAppInfo
import com.example.model.SplitTunnelMode
import com.example.ui.MainViewModel
import com.example.ui.components.FastActionButton
import com.example.ui.components.FastCard
import com.example.ui.i18n.LocalAppStrings

private val ModeBoxShape = RoundedCornerShape(10.dp)
private val IconPlaceholderShape = RoundedCornerShape(8.dp)

@Composable
fun AppsTabContent(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    var subTabIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        viewModel.ensureAppsLoaded(forceRefresh = false)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            TabRow(
                selectedTabIndex = subTabIndex,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            ) {
                Tab(
                    selected = subTabIndex == 0,
                    onClick = { subTabIndex = 0 },
                    text = { Text(strings.subTabApps) },
                    modifier = Modifier.testTag("subtab_apps")
                )
                Tab(
                    selected = subTabIndex == 1,
                    onClick = { subTabIndex = 1 },
                    text = { Text(strings.subTabDomains) },
                    modifier = Modifier.testTag("subtab_domains")
                )
            }

            if (subTabIndex == 0) {
                InstalledAppsPane(viewModel = viewModel, modifier = Modifier.weight(1f))
            } else {
                DomainRulesPane(viewModel = viewModel, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun InstalledAppsPane(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val appsState by viewModel.installedAppsState.collectAsStateWithLifecycle()
    val hasPendingChanges by viewModel.hasPendingTunnelChanges.collectAsStateWithLifecycle()

    var showClearConfirm by remember { mutableStateOf(false) }

    val selectedPackages = settings.androidSplitTunnelApps
    val filteredApps = remember(
        appsState.allApps,
        appsState.filterTab,
        appsState.searchQuery,
        selectedPackages
    ) {
        val query = appsState.searchQuery.trim().lowercase()
        val list = ArrayList<InstalledAppInfo>()
        for (app in appsState.allApps.items) {
            val matchesFilter = when (appsState.filterTab) {
                AppFilterTab.USER -> !app.isSystemApp
                AppFilterTab.SYSTEM -> app.isSystemApp
                AppFilterTab.ALL -> true
                AppFilterTab.SELECTED -> selectedPackages.contains(app.packageName)
            }
            if (!matchesFilter) continue
            if (query.isNotEmpty()) {
                val labelMatch = app.label.lowercase().contains(query)
                val pkgMatch = app.packageName.lowercase().contains(query)
                if (!labelMatch && !pkgMatch) continue
            }
            list.add(app)
        }
        list
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Pending restart banner when active tunnel has unsynced app list changes
        if (hasPendingChanges) {
            item(key = "apps_pending_changes", contentType = "banner") {
                FastCard(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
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
                            .testTag("apps_apply_changes_button")
                    )
                }
            }
        }

        // Split Tunneling Mode Selector (Blacklist vs Whitelist)
        item(key = "split_mode_selector", contentType = "mode") {
            FastCard(contentPadding = 12.dp, verticalSpacing = 8.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModeOptionTile(
                        title = strings.modeBlacklist,
                        selected = settings.splitTunnelMode == SplitTunnelMode.BLACKLIST,
                        onClick = { viewModel.setSplitTunnelMode(SplitTunnelMode.BLACKLIST) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("mode_blacklist_button")
                    )
                    ModeOptionTile(
                        title = strings.modeWhitelist,
                        selected = settings.splitTunnelMode == SplitTunnelMode.WHITELIST,
                        onClick = { viewModel.setSplitTunnelMode(SplitTunnelMode.WHITELIST) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("mode_whitelist_button")
                    )
                }
                Text(
                    text = if (settings.splitTunnelMode == SplitTunnelMode.BLACKLIST) {
                        strings.modeBlacklistDesc
                    } else {
                        strings.modeWhitelistDesc
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Search bar + manual refresh
        item(key = "search_bar", contentType = "search") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedTextField(
                    value = appsState.searchQuery,
                    onValueChange = viewModel::updateAppSearchQuery,
                    placeholder = {
                        Text(
                            text = strings.searchAppsPlaceholder,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = if (appsState.searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { viewModel.updateAppSearchQuery("") }) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = strings.cancel,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("apps_search_input")
                )
                IconButton(
                    onClick = { viewModel.ensureAppsLoaded(forceRefresh = true) },
                    enabled = !appsState.isLoading,
                    modifier = Modifier.testTag("refresh_apps_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = strings.refreshApps,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Filter Chips: User / System / All / Selected (N)
        item(key = "filter_chips", contentType = "filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = appsState.filterTab == AppFilterTab.USER,
                    onClick = { viewModel.updateAppFilterTab(AppFilterTab.USER) },
                    label = { Text(strings.filterUser) },
                    modifier = Modifier.testTag("filter_user_chip")
                )
                FilterChip(
                    selected = appsState.filterTab == AppFilterTab.SYSTEM,
                    onClick = { viewModel.updateAppFilterTab(AppFilterTab.SYSTEM) },
                    label = { Text(strings.filterSystem) },
                    modifier = Modifier.testTag("filter_system_chip")
                )
                FilterChip(
                    selected = appsState.filterTab == AppFilterTab.ALL,
                    onClick = { viewModel.updateAppFilterTab(AppFilterTab.ALL) },
                    label = { Text(strings.filterAll) },
                    modifier = Modifier.testTag("filter_all_chip")
                )
                FilterChip(
                    selected = appsState.filterTab == AppFilterTab.SELECTED,
                    onClick = { viewModel.updateAppFilterTab(AppFilterTab.SELECTED) },
                    label = { Text("${strings.filterSelected} (${selectedPackages.size})") },
                    modifier = Modifier.testTag("filter_selected_chip")
                )
            }
        }

        // Batch actions: Select visible / Clear selection
        item(key = "batch_actions", contentType = "batch") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FastActionButton(
                    text = strings.selectVisible,
                    enabled = filteredApps.isNotEmpty(),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    onClick = {
                        viewModel.selectVisibleApps(filteredApps.map { it.packageName })
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("select_visible_apps_button")
                )
                FastActionButton(
                    text = strings.clearSelection,
                    enabled = selectedPackages.isNotEmpty(),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    onClick = {
                        if (selectedPackages.size >= 5) {
                            showClearConfirm = true
                        } else {
                            viewModel.clearAllSelectedApps()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("clear_apps_selection_button")
                )
            }
        }

        // App list
        if (appsState.isLoading && !appsState.loadedOnce) {
            item(key = "apps_loading", contentType = "loading") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = strings.loadingApps,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (filteredApps.isEmpty()) {
            item(key = "apps_empty", contentType = "empty") {
                FastCard(contentPadding = 20.dp) {
                    Text(
                        text = strings.noMatchingApps,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(
                items = filteredApps,
                key = { it.packageName },
                contentType = { "installed_app_row" }
            ) { app ->
                val isChecked = selectedPackages.contains(app.packageName)
                InstalledAppRow(
                    app = app,
                    checked = isChecked,
                    viewModel = viewModel,
                    onToggle = { viewModel.toggleAppSelection(app.packageName) }
                )
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(strings.clearSelectionConfirmTitle) },
            text = { Text("${strings.clearSelectionConfirmBody} (${selectedPackages.size})") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllSelectedApps()
                        showClearConfirm = false
                    }
                ) {
                    Text(strings.clearSelection, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun ModeOptionTile(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(ModeBoxShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                ModeBoxShape
            )
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                ModeBoxShape
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun InstalledAppRow(
    app: InstalledAppInfo,
    checked: Boolean,
    viewModel: MainViewModel,
    onToggle: () -> Unit
) {
    val cachedInitial = remember(app.packageName) {
        viewModel.installedAppsRepo.getCachedIcon(app.packageName)
    }
    val iconBitmap: ImageBitmap? by produceState(initialValue = cachedInitial, key1 = app.packageName) {
        if (value == null) {
            value = viewModel.loadAppIcon(app.packageName)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ModeBoxShape)
            .background(MaterialTheme.colorScheme.surface, ModeBoxShape)
            .border(
                1.dp,
                if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.outlineVariant,
                ModeBoxShape
            )
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap!!,
                contentDescription = app.label,
                modifier = Modifier
                    .size(38.dp)
                    .clip(IconPlaceholderShape)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(IconPlaceholderShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Android,
                    contentDescription = app.label,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Checkbox(
            checked = checked,
            onCheckedChange = null
        )
    }
}

@Composable
private fun DomainRulesPane(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val domainRules by viewModel.domainRules.collectAsStateWithLifecycle()

    var patternInput by remember { mutableStateOf("") }
    var matchType by remember { mutableStateOf(DomainMatchType.SUFFIX) }
    var action by remember { mutableStateOf(DomainRuleAction.DIRECT) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "add_domain_rule_card", contentType = "form") {
            FastCard {
                Text(
                    text = strings.addDomainRule,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                OutlinedTextField(
                    value = patternInput,
                    onValueChange = { patternInput = it },
                    placeholder = { Text(strings.domainPlaceholder) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("domain_rule_input")
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = matchType == DomainMatchType.SUFFIX,
                        onClick = { matchType = DomainMatchType.SUFFIX },
                        label = { Text(strings.matchSuffix) }
                    )
                    FilterChip(
                        selected = matchType == DomainMatchType.DOMAIN,
                        onClick = { matchType = DomainMatchType.DOMAIN },
                        label = { Text(strings.matchExact) }
                    )
                    FilterChip(
                        selected = matchType == DomainMatchType.KEYWORD,
                        onClick = { matchType = DomainMatchType.KEYWORD },
                        label = { Text(strings.matchKeyword) }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = action == DomainRuleAction.DIRECT,
                        onClick = { action = DomainRuleAction.DIRECT },
                        label = { Text(strings.actionDirect) }
                    )
                    FilterChip(
                        selected = action == DomainRuleAction.PROXY,
                        onClick = { action = DomainRuleAction.PROXY },
                        label = { Text(strings.actionProxy) }
                    )
                    FilterChip(
                        selected = action == DomainRuleAction.REJECT,
                        onClick = { action = DomainRuleAction.REJECT },
                        label = { Text(strings.actionReject) }
                    )
                }
                FastActionButton(
                    text = strings.add,
                    icon = Icons.Filled.Add,
                    enabled = patternInput.isNotBlank(),
                    onClick = {
                        viewModel.addDomainRule(patternInput, matchType, action)
                        patternInput = ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_domain_rule_button")
                )
            }
        }

        if (domainRules.isEmpty()) {
            item(key = "no_domain_rules", contentType = "empty") {
                FastCard(contentPadding = 20.dp) {
                    Text(
                        text = strings.noDomainRules,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(
                items = domainRules,
                key = { it.id },
                contentType = { "domain_rule" }
            ) { rule ->
                FastCard(contentPadding = 12.dp, verticalSpacing = 4.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.pattern,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val typeLabel = when (rule.matchType) {
                                DomainMatchType.SUFFIX -> strings.matchSuffix
                                DomainMatchType.DOMAIN -> strings.matchExact
                                DomainMatchType.KEYWORD -> strings.matchKeyword
                            }
                            val actionLabel = when (rule.action) {
                                DomainRuleAction.DIRECT -> strings.actionDirect
                                DomainRuleAction.PROXY -> strings.actionProxy
                                DomainRuleAction.REJECT -> strings.actionReject
                            }
                            Text(
                                text = "$typeLabel · $actionLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.deleteDomainRule(rule.id) }) {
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
