// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import android.content.Context
import app.AppState
import app.DefaultAtpdVpnTargetMode
import app.DefaultHonkNativeApiPort
import app.toAtpConfigSettings
import app.toHonkCompileOptions
import data.AppSettingsPreferences
import data.toPersistedAppState
import engine.atpd.AtpConfigCompiler

internal fun validateHurgeConfiguration(
    context: Context,
    state: AppState,
) {
    val resolvedPort = state.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
    val resolvedSecret = state.honkNativeApiSecret.trim().ifEmpty {
        AppSettingsPreferences(context.applicationContext).getOrCreateHonkNativeApiSecret()
    }
    AtpConfigCompiler.compile(state.toAtpConfigSettings(resolvedSecret))
    val enableGoogleVpnMode = state.atpdVpnAutoMode ||
        state.atpdVpnTargetMode.equals(DefaultAtpdVpnTargetMode, ignoreCase = true)
    val compileResult = HonkDaeCompiler.compile(
        state = state.toPersistedAppState(),
        apiPort = resolvedPort,
        apiSecret = resolvedSecret,
        enableGoogleVpnMode = enableGoogleVpnMode,
        options = state.toHonkCompileOptions(),
    )
    val errors = compileResult.diagnostics.filterIsInstance<HonkCompileDiagnostic.Error>()
    if (errors.isNotEmpty()) {
        throw IllegalStateException(
            errors.joinToString("; ") { diagnostic -> "${diagnostic.code}: ${diagnostic.message}" },
        )
    }
}
