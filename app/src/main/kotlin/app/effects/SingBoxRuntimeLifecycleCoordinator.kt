// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import app.AppState
import engine.honk.runtime.HonkRuntimeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Coordinates the loopback `honk` SSE observation streams across foreground activity transitions,
 * overlay visibility, and proxy lifecycle changes. The proxy engine owns the API client
 * configuration (it must match the running core, not edited settings); streams follow it.
 */
internal class SingBoxRuntimeLifecycleCoordinator(
    private val appScope: CoroutineScope,
    private val honkRuntime: HonkRuntimeRepository,
    private val backgroundGraceMillis: Long = DefaultBackgroundGraceMillis,
) {
    private val lock = Any()
    private var observation: RuntimeObservation? = null
    private var latestAppState: AppState? = null
    private var backgroundJob: Job? = null
    private var streamingActive: Boolean = false

    fun updateAppState(appState: AppState) {
        var shouldStartStream = false
        var shouldRefreshStatus = false
        synchronized(lock) {
            latestAppState = appState
            if (!appState.proxyRunning) {
                if (streamingActive) {
                    honkRuntime.stopStreaming()
                    streamingActive = false
                }
                honkRuntime.clearLiveTelemetry()
                return
            }

            if (observation != null && !streamingActive) {
                streamingActive = true
                shouldStartStream = true
                shouldRefreshStatus = true
            }
        }

        if (shouldStartStream) {
            honkRuntime.startStreaming(appScope)
        }
        if (shouldRefreshStatus) {
            appScope.launch {
                honkRuntime.refreshStatus()
            }
        }
    }

    fun updateObservation(demand: RuntimeObservation?) {
        var shouldStartStream = false
        var shouldRefreshStatus = false
        synchronized(lock) {
            if (observation == demand) return
            observation = demand
            backgroundJob?.cancel()
            backgroundJob = null

            if (demand != null) {
                val appState = latestAppState
                if (appState != null && appState.proxyRunning) {
                    if (!streamingActive) {
                        streamingActive = true
                        shouldStartStream = true
                    }
                    shouldRefreshStatus = true
                }
            } else {
                backgroundJob = appScope.launch {
                    delay(backgroundGraceMillis.milliseconds)
                    synchronized(lock) {
                        if (observation != null) return@launch
                        backgroundJob = null
                        if (streamingActive) {
                            honkRuntime.stopStreaming()
                            streamingActive = false
                        }
                    }
                }
            }
        }

        if (shouldStartStream) {
            honkRuntime.startStreaming(appScope)
        }
        if (shouldRefreshStatus) {
            appScope.launch {
                honkRuntime.refreshStatus()
            }
        }
    }

    fun close() {
        synchronized(lock) {
            backgroundJob?.cancel()
            backgroundJob = null
            observation = null
            if (streamingActive) {
                honkRuntime.stopStreaming()
                streamingActive = false
            }
        }
    }
}

internal const val DefaultBackgroundGraceMillis = 5_000L
