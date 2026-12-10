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
 * Coordinates the loopback `honk` Native API client configuration and SSE observation streams
 * across foreground activity transitions, overlay visibility, and proxy lifecycle changes.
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
    private var configuredStream: StreamConfig? = null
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

            val nextConfig = appState.toStreamConfigOrNull() ?: return
            val configChanged = configuredStream != nextConfig || honkRuntime.currentClient() == null
            if (configChanged) {
                honkRuntime.configureApi(port = nextConfig.port, secret = nextConfig.secret)
                configuredStream = nextConfig
            }

            if (observation != null && (!streamingActive || configChanged)) {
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
                    val config = appState.toStreamConfigOrNull()
                    if (config != null) {
                        val configChanged = configuredStream != config || honkRuntime.currentClient() == null
                        if (configChanged) {
                            honkRuntime.configureApi(port = config.port, secret = config.secret)
                            configuredStream = config
                        }
                        if (!streamingActive || configChanged) {
                            streamingActive = true
                            shouldStartStream = true
                        }
                        shouldRefreshStatus = true
                    }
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

    private fun AppState.toStreamConfigOrNull(): StreamConfig? {
        if (honkNativeApiPort !in 1..65535 || honkNativeApiSecret.isBlank()) {
            return null
        }
        return StreamConfig(
            port = honkNativeApiPort,
            secret = honkNativeApiSecret,
        )
    }

    private data class StreamConfig(
        val port: Int,
        val secret: String,
    )
}

internal const val DefaultBackgroundGraceMillis = 5_000L
