// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.DefaultHonkNativeApiPort
import app.DefaultHonkWanInterface
import app.ProjectInfo
import app.R
import app.SupportedAtpdTcpCongestionModes
import app.SupportedHonkDialModes
import app.normalizeAtpdTcpCongestion
import app.normalizeHonkDialMode
import app.normalizeHonkLogLevel
import system.AndroidLauncherIcon
import ui.components.IconAccent
import ui.components.WarningConfirmDialog
import ui.icons.AsteriskIcons as Icons
import ui.theme.AsteriskMotion

internal fun settingsCoreLogLevelLabels(): List<String> =
    SettingsCoreLogLevelOptions

@Composable
internal fun tcpCongestionLabels(): List<String> =
    SupportedAtpdTcpCongestionModes.map { mode ->
        stringResource(
            when (mode) {
                "bbr3" -> R.string.settings_atpd_tcp_congestion_bbr3
                "bbr" -> R.string.settings_atpd_tcp_congestion_bbr
                "cubic" -> R.string.settings_atpd_tcp_congestion_cubic
                "off" -> R.string.settings_atpd_tcp_congestion_off
                else -> R.string.settings_atpd_tcp_congestion_auto
            },
        )
    }

@Composable
internal fun SettingsAppSection(
    languageOptions: List<String>,
    languageMode: Int,
    colorModeOptions: List<String>,
    keyColorOptions: List<String>,
    chartStyleOptions: List<String>,
    onLanguageModeChange: (Int) -> Unit,
    onOpenPersonalization: () -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_app))
    SettingsSectionCard {
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_language),
            icon = Icons.Rounded.Language,
            items = languageOptions,
            selectedIndex = languageMode,
            onSelectedIndexChange = onLanguageModeChange,
            accent = IconAccent.MaskBlue,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_personalization),
            summary = stringResource(R.string.settings_personalization_summary),
            icon = Icons.Rounded.Palette,
            onClick = onOpenPersonalization,
            accent = IconAccent.MaskPurple,
            // Keep every personalization option reachable from the settings
            // search even though its controls now live behind the popup.
            optionText = personalizationSearchTerms(
                colorModeOptions = colorModeOptions,
                keyColorOptions = keyColorOptions,
                chartStyleOptions = chartStyleOptions,
            ),
        )
    }
}

@Composable
internal fun SettingsPrivacySection(
    hideRecentTasks: Boolean,
    onHideRecentTasksChange: (Boolean) -> Unit,
    allowScreenshots: Boolean,
    onAllowScreenshotsChange: (Boolean) -> Unit,
    hideLauncherIcon: Boolean,
    onHideLauncherIconChange: (Boolean) -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_privacy))
    SettingsSectionCard {
        SwitchPreference(
            title = stringResource(R.string.settings_hide_recent_tasks),
            icon = Icons.Rounded.Apps,
            summary = stringResource(R.string.settings_hide_recent_tasks_summary),
            checked = hideRecentTasks,
            onCheckedChange = onHideRecentTasksChange,
            accent = IconAccent.MaskGrey,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_allow_screenshots),
            icon = Icons.Rounded.Lock,
            summary = stringResource(R.string.settings_allow_screenshots_summary),
            checked = allowScreenshots,
            onCheckedChange = onAllowScreenshotsChange,
            accent = IconAccent.MaskPurple,
        )
        if (AndroidLauncherIcon.isSupported) {
            HideLauncherIconPreference(
                hideLauncherIcon = hideLauncherIcon,
                onHideLauncherIconChange = onHideLauncherIconChange,
            )
        }
    }
}

@Composable
private fun HideLauncherIconPreference(
    hideLauncherIcon: Boolean,
    onHideLauncherIconChange: (Boolean) -> Unit,
) {
    var showConfirm by remember { mutableStateOf(false) }
    val dialCode = AndroidLauncherIcon.DIAL_CODE
    SwitchPreference(
        title = stringResource(R.string.settings_hide_launcher_icon),
        icon = Icons.Rounded.Widgets,
        summary = stringResource(R.string.settings_hide_launcher_icon_summary, dialCode),
        checked = hideLauncherIcon,
        onCheckedChange = { hide ->
            if (hide) {
                showConfirm = true
            } else {
                onHideLauncherIconChange(false)
            }
        },
        accent = IconAccent.MaskPink,
    )
    WarningConfirmDialog(
        show = showConfirm,
        title = stringResource(R.string.settings_hide_launcher_icon),
        summary = stringResource(R.string.settings_hide_launcher_icon_confirm, dialCode),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_ok),
        onDismissRequest = { showConfirm = false },
        onConfirm = {
            showConfirm = false
            onHideLauncherIconChange(true)
        },
    )
}

@Composable
internal fun SettingsToolsSection(
    onOpenNetworkDiagnostics: () -> Unit,
    onOpenConfigPreview: () -> Unit,
    onOpenNetworkQualityTest: () -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_tools))
    SettingsSectionCard {
        SettingsToolsItems.forEach { item ->
            when (item) {
                SettingsToolsItem.NetworkDiagnostics -> ArrowPreference(
                    title = stringResource(R.string.settings_network_diagnostics),
                    icon = Icons.Rounded.VpnLock,
                    summary = stringResource(R.string.settings_network_diagnostics_summary),
                    onClick = onOpenNetworkDiagnostics,
                    accent = IconAccent.MaskGreen,
                )
                SettingsToolsItem.ConfigPreview -> ArrowPreference(
                    title = stringResource(R.string.settings_config_preview),
                    icon = Icons.Rounded.DataObject,
                    summary = stringResource(R.string.settings_config_preview_summary),
                    onClick = onOpenConfigPreview,
                    accent = IconAccent.MaskBlue,
                )
                SettingsToolsItem.NetworkQualityTest -> ArrowPreference(
                    title = stringResource(R.string.settings_network_quality_test),
                    icon = Icons.Rounded.Speed,
                    summary = stringResource(R.string.settings_network_quality_test_summary),
                    onClick = onOpenNetworkQualityTest,
                    accent = IconAccent.MaskBlueVariant,
                )
            }
        }
    }
}

@Composable
internal fun SettingsCoreSection(
    onOpenDnsManagement: () -> Unit,
    onOpenOutbounds: () -> Unit,
    onOpenResourceManagement: () -> Unit,
    onOpenSelectors: () -> Unit,
    onOpenEndpoints: () -> Unit,
    onOpenRouting: () -> Unit,
    onOpenConnectionTest: () -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_core))
    SettingsSectionCard {
        SettingsCoreItems.forEach { item ->
            when (item) {
                SettingsCoreItem.DnsManagement -> ArrowPreference(
                    title = stringResource(R.string.settings_dns_management),
                    icon = Icons.Rounded.Dns,
                    summary = stringResource(R.string.settings_dns_summary),
                    onClick = onOpenDnsManagement,
                    accent = IconAccent.MaskBlueVariant,
                )
                SettingsCoreItem.Outbounds -> ArrowPreference(
                    title = stringResource(R.string.settings_outbound_management),
                    icon = Icons.Rounded.Router,
                    summary = stringResource(R.string.settings_outbound_management_summary),
                    onClick = onOpenOutbounds,
                    accent = IconAccent.MaskBlue,
                )
                SettingsCoreItem.Resources -> ArrowPreference(
                    title = stringResource(R.string.settings_resource_management),
                    icon = Icons.Rounded.Folder,
                    summary = stringResource(R.string.settings_resource_management_summary),
                    onClick = onOpenResourceManagement,
                    accent = IconAccent.MaskOrange,
                )
                SettingsCoreItem.Selectors -> ArrowPreference(
                    title = stringResource(R.string.settings_selector_management),
                    icon = Icons.Rounded.Tune,
                    summary = stringResource(R.string.settings_selector_management_summary),
                    onClick = onOpenSelectors,
                    accent = IconAccent.MaskGrey,
                )
                SettingsCoreItem.Endpoints -> ArrowPreference(
                    title = stringResource(R.string.settings_endpoint_management),
                    icon = Icons.Rounded.VpnLock,
                    summary = stringResource(R.string.settings_endpoint_management_summary),
                    onClick = onOpenEndpoints,
                    accent = IconAccent.MaskRed,
                )
                SettingsCoreItem.Routing -> ArrowPreference(
                    title = stringResource(R.string.settings_routing_management),
                    icon = Icons.AutoMirrored.Rounded.AltRoute,
                    summary = stringResource(R.string.settings_routing_management_summary),
                    onClick = onOpenRouting,
                    accent = IconAccent.MaskGreen,
                )
                SettingsCoreItem.ConnectionTest -> ArrowPreference(
                    title = stringResource(R.string.connection_test_settings_title),
                    icon = Icons.Rounded.Speed,
                    summary = stringResource(R.string.connection_test_settings_summary),
                    onClick = onOpenConnectionTest,
                    accent = IconAccent.MaskBlue,
                )
            }
        }
    }
}

@Composable
internal fun SettingsHonkSection(
    honkDialMode: String,
    honkWanInterface: String,
    honkLanInterface: String,
    honkPreconnectNodeCount: String,
    honkUtlsEnabled: Boolean,
    honkTlsFragment: Boolean,
    honkMptcp: Boolean,
    honkDisableWaitingNetwork: Boolean,
    honkShutdownWaitConnections: Boolean,
    coreLogLevel: String,
    honkNativeApiPort: Int,
    honkNativeApiRemoteAccess: Boolean,
    onHonkDialModeChange: (String) -> Unit,
    onOpenWanInterface: () -> Unit,
    onOpenLanInterface: () -> Unit,
    onHonkPreconnectNodeCountChange: (String) -> Unit,
    onHonkUtlsEnabledChange: (Boolean) -> Unit,
    onHonkTlsFragmentChange: (Boolean) -> Unit,
    onHonkMptcpChange: (Boolean) -> Unit,
    onHonkDisableWaitingNetworkChange: (Boolean) -> Unit,
    onHonkShutdownWaitConnectionsChange: (Boolean) -> Unit,
    onCoreLogLevelChange: (String) -> Unit,
    onOpenNativeApiPort: () -> Unit,
    onHonkNativeApiRemoteAccessChange: (Boolean) -> Unit,
    onCopyMcpConfig: () -> Unit,
) {
    val logLevelLabels = settingsCoreLogLevelLabels()
    val normalizedLogLevel = normalizeHonkLogLevel(coreLogLevel)
    val selectedLogLevelIndex = SettingsCoreLogLevelOptions
        .indexOf(normalizedLogLevel)
        .coerceAtLeast(0)
    val normalizedDialMode = normalizeHonkDialMode(honkDialMode)
    val selectedDialModeIndex = SupportedHonkDialModes
        .indexOf(normalizedDialMode)
        .coerceAtLeast(0)
    val preconnectOptions = listOf("auto", "0", "2", "4", "8")
    val normalizedPreconnect = honkPreconnectNodeCount.trim().lowercase().ifEmpty { "auto" }
    val selectedPreconnectIndex = preconnectOptions.indexOf(normalizedPreconnect).coerceAtLeast(0)
    val resolvedWan = honkWanInterface.trim().ifEmpty { DefaultHonkWanInterface }
    val resolvedLan = honkLanInterface.trim().ifEmpty {
        stringResource(R.string.settings_honk_lan_interface_disabled)
    }
    val resolvedApiPort = honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort

    SmallTitle(text = stringResource(R.string.settings_honk_engine))
    SettingsSectionCard {
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_honk_dial_mode),
            icon = Icons.Rounded.TravelExplore,
            summary = stringResource(R.string.settings_honk_dial_mode_summary),
            items = SupportedHonkDialModes,
            selectedIndex = selectedDialModeIndex,
            onSelectedIndexChange = { index ->
                SupportedHonkDialModes.getOrNull(index)?.let(onHonkDialModeChange)
            },
            accent = IconAccent.MaskGreen,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_honk_wan_interface),
            icon = Icons.Rounded.SettingsEthernet,
            summary = resolvedWan,
            onClick = onOpenWanInterface,
            accent = IconAccent.MaskCyan,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_honk_lan_interface),
            icon = Icons.Rounded.SettingsEthernet,
            summary = resolvedLan,
            onClick = onOpenLanInterface,
            accent = IconAccent.MaskCyan,
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_honk_preconnect),
            icon = Icons.Rounded.TravelExplore,
            summary = stringResource(R.string.settings_honk_preconnect_summary),
            items = preconnectOptions,
            selectedIndex = selectedPreconnectIndex,
            onSelectedIndexChange = { index ->
                preconnectOptions.getOrNull(index)?.let(onHonkPreconnectNodeCountChange)
            },
            accent = IconAccent.MaskBlueVariant,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_utls),
            icon = Icons.Rounded.VpnLock,
            summary = stringResource(R.string.settings_honk_utls_summary),
            checked = honkUtlsEnabled,
            onCheckedChange = onHonkUtlsEnabledChange,
            accent = IconAccent.MaskGreen,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_tls_fragment),
            icon = Icons.Rounded.VpnLock,
            summary = stringResource(R.string.settings_honk_tls_fragment_summary),
            checked = honkTlsFragment,
            onCheckedChange = onHonkTlsFragmentChange,
            accent = IconAccent.MaskCyan,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_mptcp),
            icon = Icons.Rounded.Hub,
            summary = stringResource(R.string.settings_honk_mptcp_summary),
            checked = honkMptcp,
            onCheckedChange = onHonkMptcpChange,
            accent = IconAccent.MaskBlueVariant,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_disable_waiting_network),
            icon = Icons.Rounded.TravelExplore,
            summary = stringResource(R.string.settings_honk_disable_waiting_network_summary),
            checked = honkDisableWaitingNetwork,
            onCheckedChange = onHonkDisableWaitingNetworkChange,
            accent = IconAccent.MaskGreen,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_shutdown_wait),
            icon = Icons.Rounded.Hub,
            summary = stringResource(R.string.settings_honk_shutdown_wait_summary),
            checked = honkShutdownWaitConnections,
            onCheckedChange = onHonkShutdownWaitConnectionsChange,
            accent = IconAccent.MaskCyan,
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_log_level),
            icon = Icons.Rounded.BugReport,
            items = logLevelLabels,
            selectedIndex = selectedLogLevelIndex,
            onSelectedIndexChange = { index ->
                SettingsCoreLogLevelOptions.getOrNull(index)?.let(onCoreLogLevelChange)
            },
            accent = IconAccent.MaskRed,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_honk_native_api_port),
            icon = Icons.Rounded.Hub,
            summary = if (honkNativeApiRemoteAccess) {
                "0.0.0.0:$resolvedApiPort"
            } else {
                "127.0.0.1:$resolvedApiPort"
            },
            onClick = onOpenNativeApiPort,
            accent = IconAccent.MaskBlueVariant,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_honk_mcp_remote_access),
            icon = Icons.Rounded.VpnLock,
            summary = stringResource(R.string.settings_honk_mcp_remote_access_summary),
            checked = honkNativeApiRemoteAccess,
            onCheckedChange = onHonkNativeApiRemoteAccessChange,
            accent = IconAccent.MaskGreen,
        )
        AnimatedVisibility(
            visible = honkNativeApiRemoteAccess,
            enter = AsteriskMotion.contentEnter(),
            exit = AsteriskMotion.contentExit(),
        ) {
            ArrowPreference(
                title = stringResource(R.string.settings_honk_mcp_copy_config),
                icon = Icons.Rounded.SettingsEthernet,
                summary = stringResource(R.string.settings_honk_mcp_copy_config_summary, resolvedApiPort),
                onClick = onCopyMcpConfig,
                accent = IconAccent.MaskCyan,
            )
        }
    }
}

@Composable
internal fun SettingsSupervisorSection(
    enableRootBootScript: Boolean,
    atpdVpnAutoMode: Boolean,
    atpdVpnTargetMode: String,
    atpdVpnFallbackMode: String,
    vpnBypassRoutesSummary: String,
    atpdTcpCongestion: String,
    onEnableRootBootScriptChange: (Boolean) -> Unit,
    onAtpdVpnAutoModeChange: (Boolean) -> Unit,
    onAtpdVpnTargetModeChange: (String) -> Unit,
    onAtpdVpnFallbackModeChange: (String) -> Unit,
    onOpenVpnBypassRoutes: () -> Unit,
    onAtpdTcpCongestionChange: (String) -> Unit,
) {
    val tcpLabels = tcpCongestionLabels()
    val selectedCongestionIndex = SupportedAtpdTcpCongestionModes
        .indexOf(normalizeAtpdTcpCongestion(atpdTcpCongestion))
        .coerceAtLeast(0)
    val selectedTargetIndex = AtpdVpnTargetModes
        .indexOfFirst { it.equals(atpdVpnTargetMode.trim(), ignoreCase = true) }
        .coerceAtLeast(0)
    val selectedFallbackIndex = AtpdVpnFallbackModes
        .indexOfFirst { it.equals(atpdVpnFallbackMode.trim(), ignoreCase = true) }
        .coerceAtLeast(0)

    SmallTitle(text = stringResource(R.string.settings_atpd_supervisor))
    SettingsSectionCard {
        SwitchPreference(
            title = stringResource(R.string.settings_start_on_boot),
            icon = Icons.Rounded.PowerSettingsNew,
            summary = stringResource(R.string.settings_atpd_boot_script_summary),
            checked = enableRootBootScript,
            onCheckedChange = onEnableRootBootScriptChange,
            accent = IconAccent.MaskPink,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_atpd_vpn_auto_mode),
            icon = Icons.Rounded.VpnLock,
            summary = stringResource(R.string.settings_atpd_vpn_auto_mode_summary),
            checked = atpdVpnAutoMode,
            onCheckedChange = onAtpdVpnAutoModeChange,
            accent = IconAccent.MaskBlue,
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_atpd_vpn_target_mode),
            icon = Icons.Rounded.SwapHoriz,
            summary = stringResource(R.string.settings_atpd_vpn_target_mode_summary),
            items = AtpdVpnTargetModes,
            selectedIndex = selectedTargetIndex,
            onSelectedIndexChange = { index ->
                AtpdVpnTargetModes.getOrNull(index)?.let(onAtpdVpnTargetModeChange)
            },
            accent = IconAccent.MaskBlueVariant,
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_atpd_vpn_fallback_mode),
            icon = Icons.Rounded.AccountTree,
            summary = stringResource(R.string.settings_atpd_vpn_fallback_mode_summary),
            items = AtpdVpnFallbackModes,
            selectedIndex = selectedFallbackIndex,
            onSelectedIndexChange = { index ->
                AtpdVpnFallbackModes.getOrNull(index)?.let(onAtpdVpnFallbackModeChange)
            },
            accent = IconAccent.MaskPurple,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_atpd_vpn_bypass_routes),
            icon = Icons.Rounded.Route,
            summary = vpnBypassRoutesSummary,
            onClick = onOpenVpnBypassRoutes,
            accent = IconAccent.MaskGreen,
        )
        OverlayDropdownPreference(
            title = stringResource(R.string.settings_atpd_tcp_congestion),
            icon = Icons.Rounded.Speed,
            summary = stringResource(R.string.settings_atpd_tcp_congestion_summary),
            items = tcpLabels,
            selectedIndex = selectedCongestionIndex,
            onSelectedIndexChange = { index ->
                SupportedAtpdTcpCongestionModes.getOrNull(index)?.let(onAtpdTcpCongestionChange)
            },
            accent = IconAccent.MaskOrange,
        )
    }
}

@Composable
internal fun SettingsAdvancedSection(
    enableBroadcastControl: Boolean,
    enableIpv6: Boolean,
    enableIpv6Prefer: Boolean,
    onEnableBroadcastControlChange: (Boolean) -> Unit,
    onEnableIpv6Change: (Boolean) -> Unit,
    onEnableIpv6PreferChange: (Boolean) -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_advanced))
    SettingsSectionCard {
        SwitchPreference(
            title = stringResource(R.string.settings_broadcast_control),
            icon = Icons.Rounded.CellTower,
            summary = stringResource(R.string.settings_broadcast_control_summary),
            checked = enableBroadcastControl,
            onCheckedChange = onEnableBroadcastControlChange,
            accent = IconAccent.MaskYellow,
        )
        SwitchPreference(
            title = stringResource(R.string.common_ipv6),
            icon = Icons.Rounded.Public,
            summary = stringResource(R.string.settings_ipv6_summary),
            checked = enableIpv6,
            onCheckedChange = onEnableIpv6Change,
            accent = IconAccent.MaskBlue,
        )
        AnimatedVisibility(
            visible = enableIpv6,
            enter = AsteriskMotion.contentEnter(),
            exit = AsteriskMotion.contentExit(),
        ) {
            SwitchPreference(
                title = stringResource(R.string.settings_ipv6_prefer),
                icon = Icons.Rounded.Route,
                summary = stringResource(R.string.settings_ipv6_prefer_summary),
                checked = enableIpv6Prefer,
                onCheckedChange = onEnableIpv6PreferChange,
                accent = IconAccent.MaskGreen,
            )
        }
    }
}

@Composable
internal fun SettingsLogsSection(
    onOpenCoreLogs: () -> Unit,
    onOpenLogcatLogs: () -> Unit,
) {
    SmallTitle(text = stringResource(R.string.settings_logs))
    SettingsSectionCard {
        ArrowPreference(
            title = stringResource(R.string.core_logs_title),
            icon = Icons.AutoMirrored.Rounded.Article,
            onClick = onOpenCoreLogs,
            accent = IconAccent.MaskGreen,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_logcat),
            icon = Icons.Rounded.Terminal,
            onClick = onOpenLogcatLogs,
            accent = IconAccent.MaskPurple,
        )
    }
}

@Composable
internal fun SettingsBackupRestoreSection(
    progressText: String?,
    onBackupUserData: () -> Unit,
    onRestoreUserData: () -> Unit,
    onImportDaeConfig: () -> Unit,
) {
    val busy = progressText != null
    SmallTitle(text = stringResource(R.string.settings_backup_restore))
    SettingsSectionCard {
        ArrowPreference(
            title = stringResource(R.string.settings_backup_user_data),
            summary = stringResource(R.string.settings_backup_user_data_summary),
            icon = Icons.Rounded.FileUpload,
            enabled = !busy,
            onClick = onBackupUserData,
            accent = IconAccent.MaskYellow,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_restore_user_data),
            summary = stringResource(R.string.settings_restore_user_data_summary),
            icon = Icons.Rounded.FileDownload,
            enabled = !busy,
            onClick = onRestoreUserData,
            accent = IconAccent.MaskYellow,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_import_dae_config),
            summary = stringResource(R.string.settings_import_dae_config_summary),
            icon = Icons.Rounded.FileDownload,
            enabled = !busy,
            onClick = onImportDaeConfig,
            accent = IconAccent.MaskYellow,
        )
        AnimatedVisibility(
            visible = progressText != null,
            enter = AsteriskMotion.contentEnter(),
            exit = AsteriskMotion.contentExit(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = progressText.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
internal fun SettingsAboutSection(
    onOpenAbout: () -> Unit,
    onOpenLicenses: () -> Unit,
    onCheckUpdate: () -> Unit,
    autoCheckUpdate: Boolean,
    onToggleAutoCheckUpdate: (Boolean) -> Unit,
) {
    SmallTitle(text = stringResource(R.string.about_title))
    SettingsSectionCard(bottomPadding = 0.dp) {
        ArrowPreference(
            title = stringResource(R.string.settings_about_project),
            icon = Icons.AutoMirrored.Rounded.Help,
            onClick = onOpenAbout,
            accent = IconAccent.MaskBlue,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_check_update),
            summary = "v${ProjectInfo.VERSION_NAME} (${ProjectInfo.VERSION_CODE})",
            icon = Icons.Rounded.Sync,
            onClick = onCheckUpdate,
            accent = IconAccent.MaskGreen,
        )
        SwitchPreference(
            title = stringResource(R.string.settings_auto_check_update_title),
            summary = stringResource(R.string.settings_auto_check_update_summary),
            checked = autoCheckUpdate,
            onCheckedChange = onToggleAutoCheckUpdate,
            accent = IconAccent.MaskYellow,
        )
        ArrowPreference(
            title = stringResource(R.string.settings_open_source_licenses),
            icon = Icons.Rounded.Policy,
            onClick = onOpenLicenses,
            accent = IconAccent.MaskGrey,
        )
    }
}
