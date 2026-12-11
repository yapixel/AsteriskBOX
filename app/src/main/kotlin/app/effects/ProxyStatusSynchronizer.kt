// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.AppState
import data.AndroidAppStateStore
import engine.atpd.AtpdRuntimeStatus
import engine.honk.runtime.HonkRuntimeRepository
import engine.proxy.AndroidProxyEngine
import engine.proxy.ProxyEngineStatus
import features.logs.AndroidAppLogger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlin.coroutines.cancellation.CancellationException

@Composable
internal fun ProxyStatusSynchronizer(
    stateStore: AndroidAppStateStore,
    proxyEngine: AndroidProxyEngine,
    updateAppState: ((AppState) -> AppState) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var foregroundSyncGeneration by remember(stateStore, proxyEngine) { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner, stateStore, proxyEngine) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                foregroundSyncGeneration += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(stateStore, proxyEngine, foregroundSyncGeneration) {
        observeProxyStatus(
            states = stateStore.state,
            readStatus = { snapshot ->
                runCatching { proxyEngine.status(snapshot) }.getOrNull()
            },
            updateAppState = updateAppState,
        )
    }
}

/**
 * Periodically polls `atpd` status while UI/overlay observation is active so unexpected exits
 * and Google VPN auto-mode transitions (`vpn_active`) stay reflected in [AppState] and
 * [HonkRuntimeRepository].
 */
internal suspend fun observeProxyStatusWatch(
    stateStore: AndroidAppStateStore,
    proxyEngine: AndroidProxyEngine,
    honkRuntime: HonkRuntimeRepository,
    updateAppState: ((AppState) -> AppState) -> Unit,
) {
    combine(
        stateStore.state.distinctUntilChangedBy { state ->
            Triple(state.proxyRunning, state.honkNativeApiPort, state.honkNativeApiSecret)
        },
        proxyEngine.statusWatchGeneration,
    ) { state, generation ->
        StatusWatchTarget(
            expectedRunning = state.proxyRunning,
            runtimeGeneration = generation,
        )
    }
        .distinctUntilChanged()
        .collectLatest { _ ->
            while (currentCoroutineContext().isActive) {
                val snapshot = stateStore.state.value
                val status = try {
                    proxyEngine.status(snapshot)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AndroidAppLogger.warn(ProxyStatusWatchLogTag, "atpd status poll failed", error)
                    null
                }
                if (status != null) {
                    updateAppState { currentState ->
                        currentState.withSynchronizedProxyStatus(status)
                    }
                    val observed = status.atpdStatus
                    val previous = honkRuntime.status.value
                    if (observed != null && observed.hasMeaningfulChangeFrom(previous)) {
                        runCatching { honkRuntime.applyStatus(observed) }
                            .onFailure { error ->
                                if (error is CancellationException) throw error
                            }
                    }
                }
                delay(ProxyStatusWatchPollMillis)
            }
        }
}

internal suspend fun observeProxyStatus(
    states: Flow<AppState>,
    readStatus: suspend (AppState) -> ProxyEngineStatus?,
    updateAppState: (((AppState) -> AppState) -> Unit),
) {
    states
        .distinctUntilChangedBy { state -> state.proxyRunning }
        .collect { snapshot ->
            synchronizeProxyStatus(
                currentState = { snapshot },
                readStatus = readStatus,
                updateAppState = updateAppState,
            )
        }
}

internal suspend fun synchronizeProxyStatus(
    currentState: () -> AppState,
    readStatus: suspend (AppState) -> ProxyEngineStatus?,
    updateAppState: (((AppState) -> AppState) -> Unit),
): Boolean {
    val snapshot = currentState()
    val status = readStatus(snapshot) ?: return false
    updateAppState { state ->
        if (state.proxyRunning != snapshot.proxyRunning) {
            return@updateAppState state
        }
        state.withSynchronizedProxyStatus(status)
    }
    return true
}

internal fun AppState.withSynchronizedProxyStatus(status: ProxyEngineStatus): AppState {
    return if (proxyRunning == status.running) {
        this
    } else {
        copy(proxyRunning = status.running)
    }
}

private fun AtpdRuntimeStatus.hasMeaningfulChangeFrom(previous: AtpdRuntimeStatus): Boolean =
    daemonRunning != previous.daemonRunning ||
        daemonPid != previous.daemonPid ||
        coreRunning != previous.coreRunning ||
        corePid != previous.corePid ||
        apiReady != previous.apiReady ||
        vpnActive != previous.vpnActive ||
        currentMode != previous.currentMode

private data class StatusWatchTarget(
    val expectedRunning: Boolean,
    val runtimeGeneration: Long,
)

private const val ProxyStatusWatchPollMillis = 4_000L
private const val ProxyStatusWatchLogTag = "ProxyStatusSynchronizer"
