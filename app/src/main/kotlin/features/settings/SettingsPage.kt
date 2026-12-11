// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.DefaultHonkNativeApiPort
import app.DefaultHonkWanInterface
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalIsWideScreen
import app.LocalNavigator
import app.LocalUpdateAppState
import app.ProjectInfo
import app.R
import app.SupportedAtpdTcpCongestionModes
import app.collectAppState
import app.navigation.Route
import app.normalizeAtpdTcpCongestion
import app.normalizeHonkDialMode
import app.normalizeHonkLogLevel
import data.backup.AppBackupRestorePreview
import engine.proxy.ProxyServiceResult
import features.settings.sheets.vpnBypassRoutesSummary
import features.updater.rememberAppUpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.KeyColors
import ui.components.AsteriskContentHeader
import ui.components.AsteriskScaffold
import ui.components.AsteriskSearchTopAppBar
import ui.layout.LocalAdaptiveWindow
import ui.layout.pageContentPaddingWithCutout
import ui.layout.pageHorizontalPadding
import ui.layout.pageListPadding
import ui.layout.pageReadableWidth
import ui.layout.pageScrollModifiers
import ui.layout.rememberPageGutter

private enum class SettingsBackupRestoreOperation {
    Exporting,
    Reading,
    Restoring,
}

@Composable
fun SettingsPage(
    padding: PaddingValues,
) {
    val topAppBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var searchQuery by rememberSaveable { mutableStateOf("") }

    AsteriskScaffold(
        topBar = {
            AsteriskSearchTopAppBar(
                modifier = if (LocalIsWideScreen.current) {
                    Modifier.pageReadableWidth()
                        .padding(horizontal = (rememberPageGutter() - 16.dp).coerceAtLeast(0.dp))
                } else {
                    Modifier
                },
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = stringResource(R.string.common_search),
                scrollBehavior = topAppBarScrollBehavior,
                title = {
                    Column {
                        Text(
                            stringResource(R.string.settings_title),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            "v${ProjectInfo.VERSION_NAME} (${ProjectInfo.VERSION_CODE})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        SettingsContent(
            innerPadding = innerPadding,
            outerPadding = padding,
            topAppBarScrollBehavior = topAppBarScrollBehavior,
            searchQuery = searchQuery,
        )
    }
}

@Composable
private fun SettingsContent(
    innerPadding: PaddingValues,
    outerPadding: PaddingValues,
    topAppBarScrollBehavior: TopAppBarScrollBehavior,
    searchQuery: String,
) {
    val stateStore = LocalAppStateStore.current
    val appState by stateStore.collectAppState()
    val context = LocalContext.current
    val resources = LocalResources.current
    val isWideScreen = LocalIsWideScreen.current
    val updateAppState = LocalUpdateAppState.current
    val navigator = LocalNavigator.current
    val updateState = rememberAppUpdateState()
    val services = LocalAppServices.current
    val appBackupUseCase = services.appBackupUseCase
    val proxyServiceUseCase = services.proxyServiceUseCase
    val tipNotifier = services.tipNotifier
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val wideGridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState()
    val hasSearch = searchQuery.isNotBlank()
    val wideSearch = isWideScreen && hasSearch
    LaunchedEffect(searchQuery, wideSearch) {
        if (wideSearch) searchGridState.scrollToItem(0)
    }
    var showConfigPreview by remember { mutableStateOf(false) }
    var rootBootScriptSwitchInProgress by rememberSaveable { mutableStateOf(false) }
    var backupRestoreOperation by remember {
        mutableStateOf<SettingsBackupRestoreOperation?>(null)
    }
    var pendingRestorePreview by remember {
        mutableStateOf<AppBackupRestorePreview?>(null)
    }
    val daeImportFailedMessage = stringResource(R.string.settings_import_dae_config_failed)
    val daeImportEmptyMessage = stringResource(R.string.settings_import_dae_config_empty)
    val daeImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || backupRestoreOperation != null) return@rememberLauncherForActivityResult
        backupRestoreOperation = SettingsBackupRestoreOperation.Reading
        scope.launch {
            try {
                val daeText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }
                if (daeText.isNullOrBlank() || !engine.honk.config.HonkDaeConfigImporter.looksLikeDaeConfig(daeText)) {
                    tipNotifier.show(daeImportFailedMessage)
                    return@launch
                }
                val baseState = appState
                val importResult = withContext(Dispatchers.Default) {
                    engine.honk.config.HonkDaeConfigImporter.importFullConfig(daeText, baseState)
                }
                if (importResult.totalImported <= 0) {
                    tipNotifier.show(daeImportEmptyMessage)
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    engine.honk.config.validateHurgeConfiguration(context, importResult.updatedState)
                }
                var committed = false
                updateAppState { current ->
                    if (current === baseState) {
                        committed = true
                        importResult.updatedState
                    } else {
                        current
                    }
                }
                if (!committed) {
                    tipNotifier.show(daeImportFailedMessage)
                    return@launch
                }
                val existingGroupIds = baseState.outboundGroups.mapTo(mutableSetOf()) { it.id }
                val newRemoteGroups = importResult.updatedState.outboundGroups.filter { group ->
                    group.id !in existingGroupIds && group.url.isNotBlank()
                }
                for (group in newRemoteGroups) {
                    runCatching {
                        services.outboundSubscriptionUpdater.update(
                            group.id,
                            features.subscription.usecase.SubscriptionUpdateTrigger.MANUAL,
                        )
                    }
                }
                val latestState = stateStore.state.value
                if (latestState.proxyRunning) {
                    runCatching {
                        services.proxyEngine.applyConfigurationIfRunning(
                            engine.proxy.ProxyEngineStartRequest(latestState),
                        )
                    }
                }
                tipNotifier.show(
                    resources.getString(
                        R.string.settings_import_dae_config_success,
                        importResult.subscriptionsAdded,
                        importResult.nodesAdded,
                        importResult.groupsAdded,
                        importResult.rulesAdded,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                tipNotifier.showError(error, daeImportFailedMessage)
            } finally {
                backupRestoreOperation = null
            }
        }
    }
    val contentPadding = pageContentPaddingWithCutout(
        innerPadding = innerPadding,
        outerPadding = outerPadding,
        isWideScreen = isWideScreen,
    )
    val listPadding = pageListPadding(contentPadding, topExtra = 0.dp)

    val colorModeOptions = listOf(
        stringResource(R.string.option_follow_system),
        stringResource(R.string.option_light),
        stringResource(R.string.option_dark),
    )
    val chartStyleOptions = listOf(
        stringResource(R.string.option_chart_dots),
        stringResource(R.string.option_chart_lines),
    )
    val languageOptions = listOf(
        stringResource(R.string.option_follow_system),
        stringResource(R.string.option_english),
        stringResource(R.string.option_simplified_chinese),
    )
    val keyColorOptions = listOf(
        stringResource(R.string.theme_color_default),
        stringResource(R.string.theme_color_blue),
        stringResource(R.string.theme_color_green),
        stringResource(R.string.theme_color_violet),
        stringResource(R.string.theme_color_yellow),
        stringResource(R.string.theme_color_orange),
        stringResource(R.string.theme_color_sakura),
        stringResource(R.string.theme_color_cyan),
        stringResource(R.string.theme_color_coffee),
    ).take(KeyColors.size + 1)
    val rootRequiredMessage = stringResource(R.string.settings_root_required)
    val rootBootScriptFailedMessage = stringResource(R.string.settings_root_boot_script_failed)
    val backupExportedMessage = stringResource(R.string.settings_backup_exported)
    val backupExportFailedMessage = stringResource(R.string.settings_backup_export_failed)
    val restoreReadFailedMessage = stringResource(R.string.settings_restore_read_failed)
    val restoreCompletedMessage = stringResource(R.string.settings_restore_completed)
    val restoreFailedMessage = stringResource(R.string.settings_restore_failed)
    val restoreStopFailedMessage = stringResource(R.string.settings_restore_stop_failed)
    val restoreRootCleanupFailedMessage =
        stringResource(R.string.settings_restore_root_cleanup_failed)
    val backupRestoreProgressText = when (backupRestoreOperation) {
        SettingsBackupRestoreOperation.Exporting -> stringResource(R.string.settings_backup_exporting)
        SettingsBackupRestoreOperation.Reading -> stringResource(R.string.settings_backup_reading)
        SettingsBackupRestoreOperation.Restoring -> stringResource(R.string.settings_backup_restoring)
        null -> null
    }
    val backupRestoreExecutor = remember(
        proxyServiceUseCase,
        services.proxyEngine,
        services.rootAccess,
        updateAppState,
    ) {
        SettingsBackupRestoreExecutor(
            stopProxy = {
                when (val result = proxyServiceUseCase.stop()) {
                    is ProxyServiceResult.Success -> {
                        updateAppState { state -> state.copy(proxyRunning = false) }
                        SettingsBackupCleanupResult.Success
                    }
                    is ProxyServiceResult.Failed -> SettingsBackupCleanupResult.Failed(result.error)
                }
            },
            uninstallRootBootScript = { finalizeRestore ->
                if (!services.rootAccess.hasRootAccess()) {
                    SettingsBackupCleanupResult.Unavailable
                } else {
                    val removeResult = services.proxyEngine.removeBootScript()
                    if (removeResult.isSuccess) {
                        finalizeRestore()
                        SettingsBackupCleanupResult.Success
                    } else {
                        SettingsBackupCleanupResult.Failed(
                            removeResult.exceptionOrNull()
                                ?: IllegalStateException("Failed to remove Hurge boot script"),
                        )
                    }
                }
            },
            replaceState = { restoredState ->
                try {
                    stateStore.replaceAllAndAwaitPersistence(restoredState)
                } catch (error: Throwable) {
                    updateAppState { state ->
                        state.copy(
                            proxyRunning = false,
                            enableRootBootScript = false,
                        )
                    }
                    throw error
                }
            },
        )
    }
    val vpnBypassRoutesSummaryText = vpnBypassRoutesSummary(appState.atpdVpnBypassRoutes)
    val normalizedCongestion = normalizeAtpdTcpCongestion(appState.atpdTcpCongestion)
    val congestionIndex = SupportedAtpdTcpCongestionModes.indexOf(normalizedCongestion).coerceAtLeast(0)
    val congestionLabel = tcpCongestionLabels().getOrElse(congestionIndex) { normalizedCongestion }
    val resolvedWan = appState.honkWanInterface.trim().ifEmpty { DefaultHonkWanInterface }
    val resolvedApiPort = appState.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
    val sheetState = rememberSettingsSheetState()
    val nestedSearchEntries = settingsNestedSearchEntries(
        onOpenDns = { navigator.push(Route.DnsManagement(openSettings = true)) },
        onOpenWanInterface = { sheetState.openWanInterface(appState) },
        onOpenNativeApiPort = { sheetState.openNativeApiPort(appState) },
        onOpenVpnBypassRoutes = { sheetState.openVpnBypassRoutes(appState) },
    )
    val topLevelSearchItems = settingsTopLevelSearchItems(
        colorModeOptions = colorModeOptions,
        keyColorOptions = keyColorOptions,
        chartStyleOptions = chartStyleOptions,
        languageOptions = languageOptions,
        languageMode = appState.languageMode,
        honkDialMode = normalizeHonkDialMode(appState.honkDialMode),
        honkWanInterface = resolvedWan,
        coreLogLevel = normalizeHonkLogLevel(appState.coreLogLevel),
        honkNativeApiPort = resolvedApiPort,
        atpdVpnTargetMode = appState.atpdVpnTargetMode,
        atpdVpnFallbackMode = appState.atpdVpnFallbackMode,
        vpnBypassRoutesSummary = vpnBypassRoutesSummaryText,
        atpdTcpCongestionLabel = congestionLabel,
    )
    val searchMatchCount = if (searchQuery.isBlank()) {
        0
    } else {
        filterSettingsItems(topLevelSearchItems, searchQuery).size +
            filterSettingsSearchEntries(nestedSearchEntries, searchQuery).size
    }
    val searchFocusState = reduceSettingsSearchFocusState(searchQuery, searchMatchCount)

    SettingsSearchProvider(searchQuery) {
    BoxWithConstraints(Modifier.pageReadableWidth()) {
        val direction = LocalLayoutDirection.current
        val availableWidth = maxWidth - listPadding.calculateStartPadding(direction) -
            listPadding.calculateEndPadding(direction)
        val useTwoColumns = LocalAdaptiveWindow.current.showTwoColumns && availableWidth >= 720.dp &&
            LocalDensity.current.fontScale <= 1.3f && !hasSearch
        val gridPadding = if (isWideScreen) {
            PaddingValues(
                start = listPadding.calculateStartPadding(direction),
                end = listPadding.calculateEndPadding(direction),
                bottom = listPadding.calculateBottomPadding(),
            )
        } else {
            listPadding
        }
        val gridModifier = if (isWideScreen) {
            Modifier.padding(top = listPadding.calculateTopPadding()).clipToBounds()
        } else {
            Modifier
        }
        val activeGridState = when {
            wideSearch -> searchGridState
            useTwoColumns -> wideGridState
            else -> gridState
        }
        val sections = SettingsPageSections().apply {
            settingsSection("settings_core") {
                SettingsCoreSection(
                    onOpenDnsManagement = { navigator.push(Route.DnsManagement()) },
                    onOpenOutbounds = { navigator.push(Route.OutboundList) },
                    onOpenResourceManagement = { navigator.push(Route.ResourceManagement) },
                    onOpenSelectors = { navigator.push(Route.SelectorManagement) },
                    onOpenEndpoints = { navigator.push(Route.EndpointList) },
                    onOpenRouting = { navigator.push(Route.RoutingManagement) },
                    onOpenConnectionTest = { sheetState.openConnectionTestSettings(appState) },
                )
            }
            settingsSection("settings_honk") {
                SettingsHonkSection(
                    honkDialMode = appState.honkDialMode,
                    honkWanInterface = resolvedWan,
                    honkLanInterface = appState.honkLanInterface,
                    honkPreconnectNodeCount = appState.honkPreconnectNodeCount,
                    honkUtlsEnabled = appState.honkTlsImplementation.equals("utls", ignoreCase = true),
                    honkTlsFragment = appState.honkTlsFragment,
                    honkMptcp = appState.honkMptcp,
                    honkDisableWaitingNetwork = appState.honkDisableWaitingNetwork,
                    honkShutdownWaitConnections = appState.honkShutdownWaitConnections,
                    coreLogLevel = appState.coreLogLevel,
                    honkNativeApiPort = resolvedApiPort,
                    honkNativeApiRemoteAccess = appState.honkNativeApiRemoteAccess,
                    onHonkDialModeChange = { dialMode ->
                        val normalized = normalizeHonkDialMode(dialMode)
                        updateAppState { state -> state.copy(honkDialMode = normalized) }
                    },
                    onOpenWanInterface = { sheetState.openWanInterface(appState) },
                    onOpenLanInterface = { sheetState.openLanInterface(appState) },
                    onHonkPreconnectNodeCountChange = { count ->
                        if (count != appState.honkPreconnectNodeCount) {
                            updateAppState { state -> state.copy(honkPreconnectNodeCount = count) }
                        }
                    },
                    onHonkUtlsEnabledChange = { enabled ->
                        val next = if (enabled) "utls" else "tls"
                        if (next != appState.honkTlsImplementation) {
                            updateAppState { state -> state.copy(honkTlsImplementation = next) }
                        }
                    },
                    onHonkTlsFragmentChange = { enabled ->
                        if (enabled != appState.honkTlsFragment) {
                            updateAppState { state -> state.copy(honkTlsFragment = enabled) }
                        }
                    },
                    onHonkMptcpChange = { enabled ->
                        if (enabled != appState.honkMptcp) {
                            updateAppState { state -> state.copy(honkMptcp = enabled) }
                        }
                    },
                    onHonkDisableWaitingNetworkChange = { enabled ->
                        if (enabled != appState.honkDisableWaitingNetwork) {
                            updateAppState { state -> state.copy(honkDisableWaitingNetwork = enabled) }
                        }
                    },
                    onHonkShutdownWaitConnectionsChange = { enabled ->
                        if (enabled != appState.honkShutdownWaitConnections) {
                            updateAppState { state -> state.copy(honkShutdownWaitConnections = enabled) }
                        }
                    },
                    onCoreLogLevelChange = { level ->
                        val normalized = normalizeHonkLogLevel(level)
                        if (normalized != appState.coreLogLevel) {
                            updateAppState { state -> state.copy(coreLogLevel = normalized) }
                        }
                    },
                    onOpenNativeApiPort = { sheetState.openNativeApiPort(appState) },
                    onHonkNativeApiRemoteAccessChange = { enabled ->
                        if (enabled != appState.honkNativeApiRemoteAccess) {
                            updateAppState { state ->
                                state.copy(honkNativeApiRemoteAccess = enabled)
                            }
                        }
                    },
                    onCopyMcpConfig = {
                        val snippet = """
                            {
                              "mcpServers": {
                                "hurge": {
                                  "url": "http://<tailscale-or-lan-ip>:$resolvedApiPort/mcp"
                                }
                              }
                            }
                        """.trimIndent()
                        val clipboard = context.getSystemService(
                            android.content.ClipboardManager::class.java,
                        )
                        clipboard?.setPrimaryClip(
                            android.content.ClipData.newPlainText("Hurge MCP config", snippet),
                        )
                        services.appScope.launch {
                            tipNotifier.show(
                                resources.getString(R.string.settings_honk_mcp_copied),
                            )
                        }
                    },
                )
            }
            settingsSection("settings_supervisor") {
                SettingsSupervisorSection(
                    enableRootBootScript = appState.enableRootBootScript,
                    atpdVpnAutoMode = appState.atpdVpnAutoMode,
                    atpdVpnTargetMode = appState.atpdVpnTargetMode,
                    atpdVpnFallbackMode = appState.atpdVpnFallbackMode,
                    vpnBypassRoutesSummary = vpnBypassRoutesSummaryText,
                    atpdTcpCongestion = appState.atpdTcpCongestion,
                    onEnableRootBootScriptChange = { enabled ->
                        if (!rootBootScriptSwitchInProgress) {
                            rootBootScriptSwitchInProgress = true
                            val stateSnapshot = appState.copy(enableRootBootScript = enabled)
                            val bootScriptJob = services.appScope.launch {
                                if (!services.rootAccess.hasRootAccess()) {
                                    tipNotifier.show(rootRequiredMessage)
                                    return@launch
                                }
                                val result = if (enabled) {
                                    services.proxyEngine.syncBootScript(stateSnapshot)
                                } else {
                                    services.proxyEngine.removeBootScript()
                                }
                                result.onSuccess {
                                    updateAppState { state -> state.copy(enableRootBootScript = enabled) }
                                }.onFailure { error ->
                                    tipNotifier.showError(error, rootBootScriptFailedMessage)
                                }
                            }
                            scope.launch {
                                try {
                                    bootScriptJob.join()
                                } finally {
                                    rootBootScriptSwitchInProgress = false
                                }
                            }
                        }
                    },
                    onAtpdVpnAutoModeChange = { enabled ->
                        updateAppState { state -> state.copy(atpdVpnAutoMode = enabled) }
                    },
                    onAtpdVpnTargetModeChange = { mode ->
                        updateAppState { state -> state.copy(atpdVpnTargetMode = mode) }
                    },
                    onAtpdVpnFallbackModeChange = { mode ->
                        updateAppState { state -> state.copy(atpdVpnFallbackMode = mode) }
                    },
                    onOpenVpnBypassRoutes = { sheetState.openVpnBypassRoutes(appState) },
                    onAtpdTcpCongestionChange = { mode ->
                        val normalized = normalizeAtpdTcpCongestion(mode)
                        updateAppState { state -> state.copy(atpdTcpCongestion = normalized) }
                    },
                )
            }
            settingsSection("settings_run_mode") {
                SettingsAdvancedSection(
                    enableBroadcastControl = appState.enableBroadcastControl,
                    enableIpv6 = appState.enableIpv6,
                    enableIpv6Prefer = appState.enableIpv6Prefer,
                    onEnableBroadcastControlChange = { enabled ->
                        updateAppState { state -> state.copy(enableBroadcastControl = enabled) }
                    },
                    onEnableIpv6Change = { enabled ->
                        updateAppState { state -> state.copy(enableIpv6 = enabled) }
                    },
                    onEnableIpv6PreferChange = { enabled ->
                        updateAppState { state -> state.copy(enableIpv6Prefer = enabled) }
                    },
                )
            }
            settingsSection("settings_privacy") {
                SettingsPrivacySection(
                    hideRecentTasks = appState.hideRecentTasks,
                    onHideRecentTasksChange = { hidden -> updateAppState { it.copy(hideRecentTasks = hidden) } },
                    allowScreenshots = appState.allowScreenshots,
                    onAllowScreenshotsChange = { allowed -> updateAppState { it.copy(allowScreenshots = allowed) } },
                    hideLauncherIcon = appState.hideLauncherIcon,
                    onHideLauncherIconChange = { hidden -> updateAppState { it.copy(hideLauncherIcon = hidden) } },
                )
            }
            settingsSection("settings_app") {
                SettingsAppSection(
                    languageOptions = languageOptions,
                    languageMode = appState.languageMode,
                    colorModeOptions = colorModeOptions,
                    keyColorOptions = keyColorOptions,
                    chartStyleOptions = chartStyleOptions,
                    onLanguageModeChange = { index -> updateAppState { state -> state.copy(languageMode = index) } },
                    onOpenPersonalization = { sheetState.showPersonalizationSettings = true },
                )
            }
            settingsSection("settings_tools") {
                SettingsToolsSection(
                    onOpenNetworkDiagnostics = { navigator.push(Route.NetworkMonitor) },
                    onOpenConfigPreview = { showConfigPreview = true },
                    onOpenNetworkQualityTest = { sheetState.openNetworkQualityTest() },
                )
            }
            settingsSection("settings_backup_restore") {
                SettingsBackupRestoreSection(
                    progressText = backupRestoreProgressText,
                    onBackupUserData = {
                        if (backupRestoreOperation == null) {
                            val stateSnapshot = appState
                            backupRestoreOperation = SettingsBackupRestoreOperation.Exporting
                            scope.launch {
                                try {
                                    if (appBackupUseCase.export(stateSnapshot)) {
                                        tipNotifier.show(backupExportedMessage)
                                    }
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    tipNotifier.showError(error, backupExportFailedMessage)
                                } finally {
                                    backupRestoreOperation = null
                                }
                            }
                        }
                    },
                    onRestoreUserData = {
                        if (backupRestoreOperation == null) {
                            backupRestoreOperation = SettingsBackupRestoreOperation.Reading
                            scope.launch {
                                try {
                                    appBackupUseCase.readRestorePreview()?.let { preview ->
                                        pendingRestorePreview = preview
                                    }
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    tipNotifier.showError(error, restoreReadFailedMessage)
                                } finally {
                                    backupRestoreOperation = null
                                }
                            }
                        }
                    },
                    onImportDaeConfig = {
                        if (backupRestoreOperation == null) {
                            daeImportLauncher.launch(arrayOf("*/*"))
                        }
                    },
                )
            }
            settingsSection("settings_logs") {
                SettingsLogsSection(
                    onOpenCoreLogs = { navigator.push(Route.CoreLogs) },
                    onOpenLogcatLogs = { navigator.push(Route.LogcatLogs) },
                )
            }
            settingsSection("settings_about") {
                SettingsAboutSection(
                    onOpenAbout = { navigator.push(Route.About) },
                    onOpenLicenses = { navigator.push(Route.License) },
                    onCheckUpdate = { updateState.checkForUpdate(context, manual = true) },
                    autoCheckUpdate = appState.enableAppAutoUpdateCheck,
                    onToggleAutoCheckUpdate = { enabled ->
                        updateAppState { it.copy(enableAppAutoUpdateCheck = enabled) }
                    },
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(1),
            state = activeGridState,
            modifier = gridModifier.pageScrollModifiers(topAppBarScrollBehavior),
            contentPadding = gridPadding,
        ) {
            if (searchQuery.isNotBlank()) {
                item(key = "settings_search_status", span = { GridItemSpan(maxLineSpan) }) {
                    SettingsSearchStatus(
                        state = searchFocusState,
                        modifier = if (isWideScreen) {
                            Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                        } else {
                            Modifier.fillMaxWidth().pageHorizontalPadding().padding(vertical = 8.dp)
                        },
                    )
                }
            }
            if (searchQuery.isNotBlank()) {
                item(key = "settings_nested_search_results", span = { GridItemSpan(maxLineSpan) }) {
                    SettingsNestedSearchResults(
                        query = searchQuery,
                        entries = nestedSearchEntries,
                    )
                }
            }
            sections.addTo(this, useTwoColumns)
        }
        if (showConfigPreview) {
            ConfigPreviewDialog(
                appState = appState,
                onDismissRequest = { showConfigPreview = false },
            )
        }
        SettingsBottomSheetsHost(
            appState = appState,
            sheetState = sheetState,
            colorModeOptions = colorModeOptions,
            keyColorOptions = keyColorOptions,
            chartStyleOptions = chartStyleOptions,
            updateAppState = updateAppState,
        )
        SettingsRestoreConfirmDialog(
            preview = pendingRestorePreview,
            busy = backupRestoreOperation == SettingsBackupRestoreOperation.Restoring,
            onDismissRequest = {
                if (backupRestoreOperation == null) pendingRestorePreview = null
            },
            onRestore = {
                val preview = pendingRestorePreview ?: return@SettingsRestoreConfirmDialog
                if (backupRestoreOperation != null) return@SettingsRestoreConfirmDialog
                val currentState = appState
                backupRestoreOperation = SettingsBackupRestoreOperation.Restoring
                scope.launch {
                    try {
                        when (
                            val result = backupRestoreExecutor.execute(
                                currentState = currentState,
                                restoredState = preview.restoredState,
                            )
                        ) {
                            SettingsBackupRestoreResult.Success -> {
                                pendingRestorePreview = null
                                tipNotifier.show(restoreCompletedMessage)
                            }
                            is SettingsBackupRestoreResult.ProxyStopFailed -> {
                                tipNotifier.showError(result.error, restoreStopFailedMessage)
                            }
                            SettingsBackupRestoreResult.RootUnavailable -> {
                                tipNotifier.show(rootRequiredMessage)
                            }
                            is SettingsBackupRestoreResult.RootUninstallFailed -> {
                                tipNotifier.showError(result.error, restoreRootCleanupFailedMessage)
                            }
                            is SettingsBackupRestoreResult.StateReplaceFailed -> {
                                tipNotifier.showError(result.error, restoreFailedMessage)
                            }
                        }
                    } finally {
                        backupRestoreOperation = null
                    }
                }
            },
        )
    }
    }
}

@Composable
private fun SettingsSearchStatus(
    state: SettingsSearchFocusState,
    modifier: Modifier = Modifier,
) {
    val summary = when (state.status) {
        SettingsSearchFocusStatus.Idle -> null
        SettingsSearchFocusStatus.Matches -> pluralStringResource(
            R.plurals.settings_search_match_count,
            state.matchCount,
            state.matchCount,
        )
        SettingsSearchFocusStatus.NoResults -> stringResource(R.string.settings_search_no_results)
    }
    AsteriskContentHeader(
        status = summary,
        modifier = modifier,
    ) {}
}
