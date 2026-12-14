// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.AppState
import app.LocalAppServices
import app.R
import engine.honk.config.validateHurgeConfiguration
import features.logs.FailureLogContext
import features.logs.reportFailure
import features.settings.sheets.ConnectionTestSettingsBottomSheet
import features.settings.sheets.LanInterfaceBottomSheet
import features.settings.sheets.NativeApiPortBottomSheet
import features.settings.sheets.NetworkQualitySettingsSheet
import features.settings.sheets.NetworkQualityTestSheet
import features.settings.sheets.PersonalizationSettingsBottomSheet
import features.settings.sheets.VpnBypassRoutesBottomSheet
import features.settings.sheets.WanInterfaceBottomSheet
import features.settings.sheets.rememberNetworkQualityTestController
import features.settings.sheets.sanitizeAtpdBypassRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsBottomSheetsHost(
    appState: AppState,
    sheetState: SettingsSheetState,
    colorModeOptions: List<String>,
    keyColorOptions: List<String>,
    chartStyleOptions: List<String>,
    updateAppState: ((AppState) -> AppState) -> Unit,
) {
    val context = LocalContext.current
    val services = LocalAppServices.current
    val tipNotifier = services.tipNotifier
    val scope = rememberCoroutineScope()
    val validationFailedMessage = stringResource(R.string.settings_sing_box_validation_failed)
    var validating by remember { mutableStateOf(false) }

    fun validateAndCommit(
        operation: String,
        transform: (AppState) -> AppState,
        close: () -> Unit,
    ) {
        if (validating) return
        val candidateState = transform(appState)
        validating = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    validateHurgeConfiguration(context, candidateState)
                }
                var committed = false
                updateAppState { current ->
                    if (current === appState) {
                        committed = true
                        candidateState
                    } else {
                        current
                    }
                }
                if (committed) {
                    close()
                } else {
                    tipNotifier.show(validationFailedMessage)
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                reportFailure(
                    context = FailureLogContext(
                        operation = operation,
                        stage = "validate",
                    ),
                    error = error,
                )
                tipNotifier.show(validationFailedMessage)
            } finally {
                validating = false
            }
        }
    }

    ConnectionTestSettingsBottomSheet(
        show = sheetState.showConnectionTestSettings,
        draft = sheetState.connectionTestSettingsDraft,
        onDraftChange = { sheetState.connectionTestSettingsDraft = it },
        onDismissRequest = { sheetState.showConnectionTestSettings = false },
        onSave = { draft ->
            updateAppState { state -> state.withConnectionTestSettings(draft) }
            sheetState.showConnectionTestSettings = false
        },
    )

    VpnBypassRoutesBottomSheet(
        show = sheetState.showVpnBypassRoutes,
        saving = validating,
        routes = sheetState.vpnBypassRoutesDraft,
        onRoutesChange = { sheetState.vpnBypassRoutesDraft = it },
        onDismissRequest = { if (!validating) sheetState.showVpnBypassRoutes = false },
        onSave = { sanitizedRoutes ->
            validateAndCommit(
                operation = "save_atpd_vpn_bypass_routes",
                transform = { state -> state.copy(atpdVpnBypassRoutes = sanitizedRoutes.sanitizeAtpdBypassRoutes()) },
                close = { sheetState.showVpnBypassRoutes = false },
            )
        },
    )

    WanInterfaceBottomSheet(
        show = sheetState.showWanInterface,
        saving = validating,
        value = sheetState.wanInterfaceDraft,
        onValueChange = { sheetState.wanInterfaceDraft = it },
        onDismissRequest = { if (!validating) sheetState.showWanInterface = false },
        onSave = { wanInterface ->
            validateAndCommit(
                operation = "save_honk_wan_interface",
                transform = { state -> state.copy(honkWanInterface = wanInterface) },
                close = { sheetState.showWanInterface = false },
            )
        },
    )

    LanInterfaceBottomSheet(
        show = sheetState.showLanInterface,
        saving = validating,
        value = sheetState.lanInterfaceDraft,
        onValueChange = { sheetState.lanInterfaceDraft = it },
        onDismissRequest = { if (!validating) sheetState.showLanInterface = false },
        onSave = { lanInterface ->
            validateAndCommit(
                operation = "save_honk_lan_interface",
                transform = { state -> state.copy(honkLanInterface = lanInterface) },
                close = { sheetState.showLanInterface = false },
            )
        },
    )

    NativeApiPortBottomSheet(
        show = sheetState.showNativeApiPort,
        saving = validating,
        value = sheetState.nativeApiPortDraft,
        onValueChange = { sheetState.nativeApiPortDraft = it },
        onDismissRequest = { if (!validating) sheetState.showNativeApiPort = false },
        onSave = { apiPort ->
            validateAndCommit(
                operation = "save_honk_native_api_port",
                transform = { state -> state.copy(honkNativeApiPort = apiPort) },
                close = { sheetState.showNativeApiPort = false },
            )
        },
    )

    val networkQualityController = rememberNetworkQualityTestController()
    NetworkQualityTestSheet(
        controller = networkQualityController,
        show = sheetState.showNetworkQualityTest,
        onDismiss = {
            networkQualityController.close()
            sheetState.showNetworkQualityTest = false
        },
    )
    NetworkQualitySettingsSheet(
        controller = networkQualityController,
        onDismissRequest = { networkQualityController.showSettings = false },
    )

    PersonalizationSettingsBottomSheet(
        show = sheetState.showPersonalizationSettings,
        colorModeOptions = colorModeOptions,
        colorMode = appState.colorMode,
        keyColorOptions = keyColorOptions,
        seedIndex = appState.seedIndex,
        chartStyleOptions = chartStyleOptions,
        networkActivityStyle = appState.networkActivityStyle,
        navigationBarStyle = appState.navigationBarStyle,
        glassEffect = appState.glassEffect,
        autoHideNavigationBar = appState.autoHideNavigationBar,
        onColorModeChange = { index ->
            updateAppState { state -> state.copy(colorMode = index) }
        },
        onSeedIndexChange = { index ->
            updateAppState { state -> state.copy(seedIndex = index) }
        },
        onNetworkActivityStyleChange = { index ->
            updateAppState { state -> state.copy(networkActivityStyle = index) }
        },
        onNavigationBarStyleChange = { style ->
            updateAppState { state -> state.copy(navigationBarStyle = style) }
        },
        onGlassEffectChange = { enabled ->
            updateAppState { state -> state.copy(glassEffect = enabled) }
        },
        onAutoHideNavigationBarChange = { enabled ->
            updateAppState { state -> state.copy(autoHideNavigationBar = enabled) }
        },
        onDismissRequest = { sheetState.showPersonalizationSettings = false },
    )
}
