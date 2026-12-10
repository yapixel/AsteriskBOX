// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import app.AppState
import engine.atpd.AtpdSecretRedactor
import features.logs.AndroidAppLogger
import kotlin.coroutines.cancellation.CancellationException

internal class ProxyServiceUseCase(
    private val proxyEngine: AndroidProxyEngine,
) {
    suspend fun toggle(state: AppState): ProxyServiceResult {
        val live = try {
            proxyEngine.status(state)
        } catch (error: Throwable) {
            return error.toFailure()
        }
        return if (live.running) {
            stop()
        } else {
            start(state)
        }
    }

    suspend fun start(state: AppState): ProxyServiceResult =
        runProxyOperation {
            proxyEngine.start(ProxyEngineStartRequest(state))
        }

    suspend fun stop(): ProxyServiceResult =
        runProxyOperation {
            proxyEngine.stop()
        }

    suspend fun restart(state: AppState): ProxyServiceResult =
        runProxyOperation {
            proxyEngine.restart(ProxyEngineStartRequest(state))
        }

    /**
     * Applies updated configuration to a running Hurge core without starting a stopped one.
     */
    suspend fun applyConfiguration(state: AppState): ProxyServiceResult =
        runProxyOperation {
            proxyEngine.applyConfigurationIfRunning(ProxyEngineStartRequest(state))
        }

    /** The live running state, or `null` when it cannot be read. */
    suspend fun isRunning(state: AppState? = null): Boolean? = try {
        proxyEngine.readStatus(state).running
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        AndroidAppLogger.warn(LogTag, "Failed to read Hurge proxy status", error)
        null
    }

    private suspend inline fun runProxyOperation(
        block: () -> ProxyEngineStatus,
    ): ProxyServiceResult = try {
        val status = block()
        ProxyServiceResult.Success(
            proxyRunning = status.running,
            appState = status.appState,
        )
    } catch (error: Throwable) {
        error.toFailure()
    }

    private fun Throwable.toFailure(): ProxyServiceResult.Failed {
        if (this is CancellationException) throw this
        val sanitizedDetail = AtpdSecretRedactor.redact(message.orEmpty())
        AndroidAppLogger.error(LogTag, "Proxy operation failed: $sanitizedDetail")
        return ProxyServiceResult.Failed(this)
    }
}

internal sealed interface ProxyServiceResult {
    data class Success(
        val proxyRunning: Boolean,
        val appState: AppState? = null,
    ) : ProxyServiceResult

    data class Failed(val error: Throwable) : ProxyServiceResult
}

private const val LogTag = "ProxyServiceUseCase"
