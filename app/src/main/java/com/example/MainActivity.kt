package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.MainViewModel
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.stringsFor
import com.example.ui.screens.AppsTabContent
import com.example.ui.screens.HomeTabContent
import com.example.ui.screens.ProxiesTabContent
import com.example.ui.screens.SettingsTabContent
import com.example.ui.theme.ProxyTunnelTheme
import com.example.vpn.ProxyTileService
import com.example.vpn.TunnelRuntimeState
import java.time.LocalDate

private const val ROUTE_HOME = "home"
private const val ROUTE_PROXIES = "proxies"
private const val ROUTE_APPS = "apps"
private const val ROUTE_SETTINGS = "settings"

private data class NavDestinationItem(
    val route: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
)

private val TopDestinations = listOf(
    NavDestinationItem(ROUTE_HOME, Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    NavDestinationItem(ROUTE_PROXIES, Icons.Filled.Dns, Icons.Outlined.Dns, "nav_proxies"),
    NavDestinationItem(ROUTE_APPS, Icons.Filled.Apps, Icons.Outlined.Apps, "nav_apps"),
    NavDestinationItem(ROUTE_SETTINGS, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val autoConnectFromTile = intent?.getBooleanExtra(ProxyTileService.EXTRA_AUTO_CONNECT, false) == true

        setContent {
            ProxyTunnelRoot(
                viewModel = viewModel,
                autoConnectOnLaunch = autoConnectFromTile
            )
        }
    }

    override fun onStart() {
        super.onStart()
        TunnelRuntimeState.setUiVisible(true)
    }

    override fun onStop() {
        TunnelRuntimeState.setUiVisible(false)
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyTunnelRoot(
    viewModel: MainViewModel,
    autoConnectOnLaunch: Boolean
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val updateUiState by viewModel.updateUiState.collectAsStateWithLifecycle()

    val strings = remember(settings.language) { stringsFor(settings.language) }
    val snackbarHostState = remember { SnackbarHostState() }
    var activeHelpText by remember { mutableStateOf<String?>(null) }
    var pendingConnectAfterNotif by remember { mutableStateOf(false) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.startTunnel()
        }
    }

    val launchVpnConnect: () -> Unit = {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            viewModel.startTunnel()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        if (pendingConnectAfterNotif) {
            pendingConnectAfterNotif = false
            launchVpnConnect()
        }
    }

    val requestConnectWithNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingConnectAfterNotif = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                launchVpnConnect()
            }
        } else {
            launchVpnConnect()
        }
    }

    // SAF launchers for Desktop-compatible JSON Backup & Log export
    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportBackupToUri(uri)
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importBackupFromUri(uri)
    }

    val exportLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) viewModel.exportLogsToUri(uri)
    }

    val openBatterySettings: () -> Unit = {
        val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val started = runCatching { context.startActivity(batteryIntent) }.isSuccess
        if (!started) {
            val appDetails = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(appDetails) }
        }
    }

    LaunchedEffect(autoConnectOnLaunch) {
        if (autoConnectOnLaunch) {
            requestConnectWithNotifications()
        }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    ProxyTunnelTheme(themeMode = settings.themeMode) {
        CompositionLocalProvider(LocalAppStrings provides strings) {
            val navController = rememberNavController()
            val backStackEntry by navController.currentBackStackEntryAsState()
            val currentRoute = backStackEntry?.destination?.route ?: ROUTE_HOME
            val isExpandedWidth = LocalConfiguration.current.screenWidthDp >= 600

            val labelForRoute: (String) -> String = { route ->
                when (route) {
                    ROUTE_HOME -> strings.tabHome
                    ROUTE_PROXIES -> strings.tabProxies
                    ROUTE_APPS -> strings.tabApps
                    ROUTE_SETTINGS -> strings.tabSettings
                    else -> strings.tabHome
                }
            }

            val topBarTitle = when (currentRoute) {
                ROUTE_HOME -> "ProxyTunnel"
                ROUTE_PROXIES -> strings.proxiesTitle
                ROUTE_APPS -> strings.appsTitle
                ROUTE_SETTINGS -> strings.settingsTitle
                else -> "ProxyTunnel"
            }

            val navigateTo: (String) -> Unit = { route ->
                if (currentRoute != route) {
                    navController.navigate(route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }

            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                text = topBarTitle,
                                style = MaterialTheme.typography.titleLarge
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                },
                bottomBar = {
                    if (!isExpandedWidth) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            TopDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = labelForRoute(dest.route)
                                        )
                                    },
                                    label = { Text(labelForRoute(dest.route)) },
                                    modifier = Modifier.testTag(dest.tag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (isExpandedWidth) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            TopDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = labelForRoute(dest.route)
                                        )
                                    },
                                    label = { Text(labelForRoute(dest.route)) },
                                    modifier = Modifier.testTag(dest.tag)
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        NavHost(
                            navController = navController,
                            startDestination = ROUTE_HOME
                        ) {
                            composable(ROUTE_HOME) {
                                HomeTabContent(
                                    viewModel = viewModel,
                                    onRequestConnect = requestConnectWithNotifications,
                                    onExportLogClick = {
                                        val date = LocalDate.now().toString()
                                        exportLogLauncher.launch("proxytunnel-$date.log")
                                    },
                                    onShowHelp = { activeHelpText = it }
                                )
                            }
                            composable(ROUTE_PROXIES) {
                                ProxiesTabContent(viewModel = viewModel)
                            }
                            composable(ROUTE_APPS) {
                                AppsTabContent(viewModel = viewModel)
                            }
                            composable(ROUTE_SETTINGS) {
                                SettingsTabContent(
                                    viewModel = viewModel,
                                    updateUiState = updateUiState,
                                    onOpenBatterySettings = openBatterySettings,
                                    onExportJsonClick = {
                                        val date = LocalDate.now().toString()
                                        exportBackupLauncher.launch("proxytunnel-backup-$date.json")
                                    },
                                    onImportJsonClick = {
                                        importBackupLauncher.launch(
                                            arrayOf("application/json", "text/plain", "*/*")
                                        )
                                    },
                                    onShowHelp = { activeHelpText = it }
                                )
                            }
                        }
                    }
                }
            }

            // Global Help Tooltip Dialog
            activeHelpText?.let { message ->
                AlertDialog(
                    onDismissRequest = { activeHelpText = null },
                    title = { Text(strings.helpTitle, style = MaterialTheme.typography.titleMedium) },
                    text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
                    confirmButton = {
                        TextButton(onClick = { activeHelpText = null }) {
                            Text(strings.close)
                        }
                    }
                )
            }

            // Global Update Available Dialog (in-app download + system installer)
            if (updateUiState.showDialog && updateUiState.availableUpdate != null) {
                val info = updateUiState.availableUpdate!!
                AlertDialog(
                    onDismissRequest = {
                        if (!updateUiState.isDownloading) {
                            viewModel.dismissUpdateDialog()
                        }
                    },
                    title = {
                        Text(
                            text = "${strings.updateAvailableTitle} v${info.versionName}",
                            style = MaterialTheme.typography.titleMedium
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = info.releaseNotes.ifBlank { info.tagName },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }

                            if (updateUiState.isDownloading) {
                                val percent = (updateUiState.downloadProgress * 100f).toInt().coerceIn(0, 100)
                                LinearProgressIndicator(
                                    progress = { updateUiState.downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "${strings.downloadingUpdate}: $percent %",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else if (updateUiState.needsInstallPermission) {
                                Text(
                                    text = strings.installPermissionHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else if (updateUiState.isError && !updateUiState.statusMessage.isNullOrBlank()) {
                                Text(
                                    text = updateUiState.statusMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    },
                    confirmButton = {
                        val confirmLabel = when {
                            updateUiState.isDownloading -> "${strings.downloadingUpdate}..."
                            updateUiState.needsInstallPermission -> strings.installDownloadedUpdate
                            updateUiState.downloadedApkPath != null -> strings.installDownloadedUpdate
                            else -> strings.downloadAndInstall
                        }
                        TextButton(
                            enabled = !updateUiState.isDownloading,
                            onClick = viewModel::downloadAndInstallUpdate
                        ) {
                            Text(confirmLabel)
                        }
                    },
                    dismissButton = {
                        if (!updateUiState.isDownloading) {
                            TextButton(onClick = viewModel::dismissUpdateDialog) {
                                Text(strings.close)
                            }
                        }
                    }
                )
            }
        }
    }
}
