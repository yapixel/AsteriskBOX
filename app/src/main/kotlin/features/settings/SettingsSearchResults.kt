// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.R
import app.SupportedHonkDialModes
import system.AndroidLauncherIcon
import ui.components.IconAccent
import ui.icons.AsteriskIcons as Icons

internal data class SettingsSearchEntry(
    val title: String,
    val parent: String,
    val icon: ImageVector,
    val accent: IconAccent,
    val onClick: () -> Unit,
)

internal fun filterSettingsSearchEntries(
    entries: List<SettingsSearchEntry>,
    query: String,
): List<SettingsSearchEntry> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return entries
    return entries.filter { entry ->
        entry.title.contains(normalizedQuery, ignoreCase = true) ||
            entry.parent.contains(normalizedQuery, ignoreCase = true)
    }
}

/**
 * Terms the 个性化 entry must match in settings search. Shared by the entry row
 * and the search index so the two lists can never drift apart.
 */
@Composable
internal fun personalizationSearchTerms(
    colorModeOptions: List<String>,
    keyColorOptions: List<String>,
    chartStyleOptions: List<String>,
): List<String> = listOf(
    stringResource(R.string.settings_color_mode),
    stringResource(R.string.settings_theme_color),
    stringResource(R.string.settings_network_activity_style),
    stringResource(R.string.settings_navigation_bar_style),
    stringResource(R.string.option_nav_bar_classic),
    stringResource(R.string.option_nav_bar_compact),
    stringResource(R.string.settings_auto_hide_navigation_bar),
    stringResource(R.string.settings_auto_hide_navigation_bar_summary),
) + colorModeOptions + keyColorOptions + chartStyleOptions

@Composable
internal fun settingsTopLevelSearchItems(
    colorModeOptions: List<String>,
    keyColorOptions: List<String>,
    chartStyleOptions: List<String>,
    languageOptions: List<String>,
    languageMode: Int,
    honkDialMode: String,
    honkWanInterface: String,
    coreLogLevel: String,
    honkNativeApiPort: Int,
    atpdVpnTargetMode: String,
    atpdVpnFallbackMode: String,
    vpnBypassRoutesSummary: String,
    atpdTcpCongestionLabel: String,
): List<SettingsSearchItem> {
    fun optionValue(options: List<String>, index: Int): String =
        options.getOrNull(index).orEmpty()

    val coreLogLevelLabels = settingsCoreLogLevelLabels()
    val tcpCongestionLabels = tcpCongestionLabels()
    return listOfNotNull(
        SettingsSearchItem(
            SettingsSectionId.Privacy,
            stringResource(R.string.settings_hide_recent_tasks),
            stringResource(R.string.settings_hide_recent_tasks_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Privacy,
            stringResource(R.string.settings_allow_screenshots),
            stringResource(R.string.settings_allow_screenshots_summary),
        ),
        if (AndroidLauncherIcon.isSupported) {
            SettingsSearchItem(
                SettingsSectionId.Privacy,
                stringResource(R.string.settings_hide_launcher_icon),
                stringResource(R.string.settings_hide_launcher_icon_summary, AndroidLauncherIcon.DIAL_CODE),
            )
        } else {
            null
        },
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_personalization),
            stringResource(R.string.settings_personalization_summary),
            optionText = personalizationSearchTerms(
                colorModeOptions = colorModeOptions,
                keyColorOptions = keyColorOptions,
                chartStyleOptions = chartStyleOptions,
            ),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_language),
            value = optionValue(languageOptions, languageMode),
            optionText = languageOptions,
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_resource_management),
            stringResource(R.string.settings_resource_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_dns_management),
            stringResource(R.string.settings_dns_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_outbound_management),
            stringResource(R.string.settings_outbound_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_endpoint_management),
            stringResource(R.string.settings_endpoint_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_selector_management),
            stringResource(R.string.settings_selector_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.settings_routing_management),
            stringResource(R.string.settings_routing_management_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Core,
            stringResource(R.string.connection_test_settings_title),
            stringResource(R.string.connection_test_settings_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Honk,
            stringResource(R.string.settings_honk_dial_mode),
            summary = stringResource(R.string.settings_honk_dial_mode_summary),
            value = honkDialMode,
            optionText = SupportedHonkDialModes,
        ),
        SettingsSearchItem(
            SettingsSectionId.Honk,
            stringResource(R.string.settings_honk_wan_interface),
            summary = stringResource(R.string.settings_honk_wan_interface_summary),
            value = honkWanInterface,
        ),
        SettingsSearchItem(
            SettingsSectionId.Honk,
            stringResource(R.string.settings_log_level),
            value = coreLogLevel,
            optionText = coreLogLevelLabels,
        ),
        SettingsSearchItem(
            SettingsSectionId.Honk,
            stringResource(R.string.settings_honk_native_api_port),
            summary = stringResource(R.string.settings_honk_native_api_port_summary),
            value = honkNativeApiPort.toString(),
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_start_on_boot),
            stringResource(R.string.settings_atpd_boot_script_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_atpd_vpn_auto_mode),
            stringResource(R.string.settings_atpd_vpn_auto_mode_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_atpd_vpn_target_mode),
            summary = stringResource(R.string.settings_atpd_vpn_target_mode_summary),
            value = atpdVpnTargetMode,
            optionText = AtpdVpnTargetModes,
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_atpd_vpn_fallback_mode),
            summary = stringResource(R.string.settings_atpd_vpn_fallback_mode_summary),
            value = atpdVpnFallbackMode,
            optionText = AtpdVpnFallbackModes,
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_atpd_vpn_bypass_routes),
            vpnBypassRoutesSummary,
        ),
        SettingsSearchItem(
            SettingsSectionId.Supervisor,
            stringResource(R.string.settings_atpd_tcp_congestion),
            summary = stringResource(R.string.settings_atpd_tcp_congestion_summary),
            value = atpdTcpCongestionLabel,
            optionText = tcpCongestionLabels,
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.settings_broadcast_control),
            stringResource(R.string.settings_broadcast_control_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.common_ipv6),
            stringResource(R.string.settings_ipv6_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            stringResource(R.string.settings_ipv6_prefer),
            stringResource(R.string.settings_ipv6_prefer_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_config_preview),
            stringResource(R.string.settings_config_preview_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_network_quality_test),
            stringResource(R.string.settings_network_quality_test_summary),
        ),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.core_logs_title)),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.settings_logcat)),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_backup_user_data),
            stringResource(R.string.settings_backup_user_data_summary),
        ),
        SettingsSearchItem(
            SettingsSectionId.Apps,
            stringResource(R.string.settings_restore_user_data),
            stringResource(R.string.settings_restore_user_data_summary),
        ),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.settings_about_project)),
        SettingsSearchItem(SettingsSectionId.Apps, stringResource(R.string.settings_open_source_licenses)),
        SettingsSearchItem(
            SettingsSectionId.Advanced,
            title = stringResource(R.string.common_boolean),
            optionText = listOf("true", "false"),
        ),
    )
}

@Composable
internal fun SettingsNestedSearchResults(
    query: String,
    entries: List<SettingsSearchEntry>,
) {
    val results = filterSettingsSearchEntries(entries, query)
    if (results.isEmpty()) return
    SmallTitle(text = stringResource(R.string.settings_search_results))
    SettingsSectionCard {
        results.forEach { entry ->
            SettingsActionRow(
                title = entry.title,
                summary = entry.parent,
                icon = entry.icon,
                accent = entry.accent,
                onClick = entry.onClick,
            )
        }
    }
}

@Composable
internal fun settingsNestedSearchEntries(
    onOpenDns: () -> Unit,
    onOpenWanInterface: () -> Unit,
    onOpenNativeApiPort: () -> Unit,
    onOpenVpnBypassRoutes: () -> Unit,
): List<SettingsSearchEntry> {
    val dns = stringResource(R.string.settings_dns)
    val honkSection = stringResource(R.string.settings_honk_engine)
    val supervisorSection = stringResource(R.string.settings_atpd_supervisor)

    val dnsItems = listOf(
        stringResource(R.string.settings_vpn_local_dns),
        stringResource(R.string.settings_dns_final),
        stringResource(R.string.settings_dns_default_domain_resolver),
        stringResource(R.string.settings_dns_cache_capacity),
        stringResource(R.string.settings_dns_optimistic_cache),
        stringResource(R.string.settings_dns_disable_cache),
        stringResource(R.string.settings_dns_disable_expire),
        stringResource(R.string.settings_dns_timeout),
        stringResource(R.string.settings_dns_section_servers),
    )

    return buildList {
        dnsItems.forEach { add(SettingsSearchEntry(it, dns, Icons.Rounded.Dns, IconAccent.MaskBlueVariant, onOpenDns)) }
        add(
            SettingsSearchEntry(
                stringResource(R.string.settings_atpd_vpn_bypass_routes_input),
                supervisorSection,
                Icons.Rounded.Route,
                IconAccent.MaskGreen,
                onOpenVpnBypassRoutes,
            ),
        )
        add(
            SettingsSearchEntry(
                stringResource(R.string.settings_honk_wan_interface),
                honkSection,
                Icons.Rounded.SettingsEthernet,
                IconAccent.MaskCyan,
                onOpenWanInterface,
            ),
        )
        add(
            SettingsSearchEntry(
                stringResource(R.string.settings_honk_native_api_port),
                honkSection,
                Icons.Rounded.Hub,
                IconAccent.MaskBlueVariant,
                onOpenNativeApiPort,
            ),
        )
    }
}
