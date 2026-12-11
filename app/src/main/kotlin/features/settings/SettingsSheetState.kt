// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.AppState
import app.DefaultHonkNativeApiPort
import app.DefaultHonkWanInterface
import features.settings.sheets.sanitizeAtpdBypassRoutes

internal class SettingsSheetState {
    var showConnectionTestSettings by mutableStateOf(false)
    var connectionTestSettingsDraft by mutableStateOf(ConnectionTestSettingsDraft())

    var showVpnBypassRoutes by mutableStateOf(false)
    var vpnBypassRoutesDraft by mutableStateOf(emptyList<String>())

    var showWanInterface by mutableStateOf(false)
    var wanInterfaceDraft by mutableStateOf(DefaultHonkWanInterface)

    var showLanInterface by mutableStateOf(false)
    var lanInterfaceDraft by mutableStateOf("")

    var showNativeApiPort by mutableStateOf(false)
    var nativeApiPortDraft by mutableStateOf(DefaultHonkNativeApiPort.toString())

    var showNetworkQualityTest by mutableStateOf(false)
    var showPersonalizationSettings by mutableStateOf(false)

    fun openConnectionTestSettings(appState: AppState) {
        connectionTestSettingsDraft = appState.toConnectionTestSettingsDraft()
        showConnectionTestSettings = true
    }

    fun openVpnBypassRoutes(appState: AppState) {
        vpnBypassRoutesDraft = appState.atpdVpnBypassRoutes.sanitizeAtpdBypassRoutes()
        showVpnBypassRoutes = true
    }

    fun openWanInterface(appState: AppState) {
        wanInterfaceDraft = appState.honkWanInterface.trim().ifEmpty { DefaultHonkWanInterface }
        showWanInterface = true
    }

    fun openLanInterface(appState: AppState) {
        lanInterfaceDraft = appState.honkLanInterface.trim()
        showLanInterface = true
    }

    fun openNativeApiPort(appState: AppState) {
        val port = appState.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
        nativeApiPortDraft = port.toString()
        showNativeApiPort = true
    }

    fun openNetworkQualityTest() {
        showNetworkQualityTest = true
    }
}

@Composable
internal fun rememberSettingsSheetState(): SettingsSheetState {
    return remember { SettingsSheetState() }
}
