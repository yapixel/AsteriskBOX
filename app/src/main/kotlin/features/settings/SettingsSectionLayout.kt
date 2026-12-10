// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import app.HurgeLogLevels

internal enum class SettingsToolsItem {
    NetworkDiagnostics,
    ConfigPreview,
    NetworkQualityTest,
}

internal val SettingsToolsItems = listOf(
    SettingsToolsItem.NetworkDiagnostics,
    SettingsToolsItem.ConfigPreview,
    SettingsToolsItem.NetworkQualityTest,
)

internal enum class SettingsCoreItem {
    DnsManagement,
    Outbounds,
    Resources,
    Selectors,
    Endpoints,
    Routing,
    ConnectionTest,
}

internal val SettingsCoreItems = listOf(
    SettingsCoreItem.Resources,
    SettingsCoreItem.DnsManagement,
    SettingsCoreItem.Outbounds,
    SettingsCoreItem.Endpoints,
    SettingsCoreItem.Selectors,
    SettingsCoreItem.Routing,
    SettingsCoreItem.ConnectionTest,
)

internal val SettingsCoreLogLevelOptions = HurgeLogLevels
internal val AtpdVpnTargetModes = listOf("Google VPN", "Rule", "Global", "Direct")
internal val AtpdVpnFallbackModes = listOf("Rule", "Global", "Direct")
