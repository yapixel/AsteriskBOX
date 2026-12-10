// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import app.AppState
import engine.atpd.AtpdRuntimeStatus

internal data class ProxyEngineStartRequest(
    val appState: AppState,
)

data class ProxyEngineStatus(
    val running: Boolean,
    val apiReady: Boolean = false,
    val vpnBypassActive: Boolean = false,
    val atpdStatus: AtpdRuntimeStatus? = null,
    val appState: AppState? = null,
)
