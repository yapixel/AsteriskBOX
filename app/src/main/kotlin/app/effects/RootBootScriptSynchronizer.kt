// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.AppState
import data.AndroidAppStateStore
import engine.atpd.AtpdSecretRedactor
import engine.proxy.AndroidProxyEngine
import engine.proxy.withResolvedDynamicLocalProxyPort
import features.logs.AndroidAppLogger
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun RootBootScriptSynchronizer(
    stateStore: AndroidAppStateStore,
    proxyEngine: AndroidProxyEngine,
) {
    LaunchedEffect(stateStore, proxyEngine) {
        stateStore.state
            .map { state -> state.toRootBootScriptRefresh() }
            .distinctUntilChanged { previous, next -> previous.signature == next.signature }
            .conflate()
            .collect { refresh ->
                val state = refresh.appState.withResolvedDynamicLocalProxyPort()
                if (state != refresh.appState) {
                    stateStore.update { currentState ->
                        if (currentState == refresh.appState) state else currentState
                    }
                    return@collect
                }
                if (!state.enableRootBootScript) {
                    return@collect
                }
                val current = stateStore.state.value
                if (
                    !current.enableRootBootScript ||
                    current.toRootBootScriptRefresh().signature != refresh.signature
                ) {
                    return@collect
                }
                proxyEngine.syncBootScript(state).onFailure { error ->
                    val detail = AtpdSecretRedactor.redact(error.message.orEmpty())
                    AndroidAppLogger.warn(
                        LogTag,
                        "Skipped Hurge boot script refresh: $detail",
                    )
                }
            }
    }
}

private data class RootBootScriptRefresh(
    val appState: AppState,
    val signature: AppState,
)

private fun AppState.toRootBootScriptRefresh(): RootBootScriptRefresh {
    return RootBootScriptRefresh(
        appState = this,
        signature = copy(
            colorMode = 0,
            languageMode = 0,
            seedIndex = 0,
            networkActivityStyle = 0,
            singBoxProxyLayout = 0,
            singBoxProxyGroupLayout = 0,
            singBoxProxySort = 0,
            proxyRunning = false,
            nextCustomResourceFileId = 0,
        ),
    )
}

private const val LogTag = "RootBootScript"
