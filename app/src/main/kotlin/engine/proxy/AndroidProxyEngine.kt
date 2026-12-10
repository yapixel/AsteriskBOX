// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import android.content.Context
import app.AppState
import app.DefaultAtpdVpnTargetMode
import app.DefaultHonkNativeApiPort
import app.toAtpConfigSettings
import app.toHonkCompileOptions
import app.honkModeName
import data.AppSettingsPreferences
import data.toPersistedAppState
import engine.atpd.AtpConfigCompiler
import engine.atpd.AtpdPublishRequest
import engine.atpd.AtpdPublisher
import engine.atpd.AtpdRuntimeStatus
import engine.atpd.AtpdSecretRedactor
import engine.atpd.AtpdSupervisorController
import engine.honk.config.HonkCompileDiagnostic
import engine.honk.config.HonkDaeCompiler
import engine.honk.runtime.HonkRuntimeRepository
import features.logs.AndroidAppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Process-wide Hurge proxy engine shared by the UI, Quick Settings tile, boot script sync,
 * and broadcast control so every lifecycle transition is serialized by one mutex and driven
 * strictly through `atpd` and the loopback `honk` Native API.
 */
internal class AndroidProxyEngine(
    context: Context,
    private val supervisor: AtpdSupervisorController = AtpdSupervisorController(),
    private val publisher: AtpdPublisher = AtpdPublisher(),
    private val honkRuntime: HonkRuntimeRepository,
    private val settingsPreferences: AppSettingsPreferences = AppSettingsPreferences(context.applicationContext),
) : ProxyLifecycleLock {
    private val appContext = context.applicationContext
    private val operationMutex = Mutex()
    private val mutableStatusWatchGeneration = MutableStateFlow(0L)
    private var lastPublishedAtpConf: String? = null
    private var configuredApiKey: Pair<Int, String>? = null

    internal val statusWatchGeneration: StateFlow<Long> =
        mutableStatusWatchGeneration.asStateFlow()

    suspend fun start(request: ProxyEngineStartRequest): ProxyEngineStatus =
        operationMutex.withLock {
            startUnlocked(request = request, explicitRestart = false)
        }

    suspend fun stop(): ProxyEngineStatus = operationMutex.withLock {
        stopUnlocked()
    }

    suspend fun restart(request: ProxyEngineStartRequest): ProxyEngineStatus {
        val status = operationMutex.withLock {
            startUnlocked(request = request, explicitRestart = true)
        }
        mutableStatusWatchGeneration.update { generation -> generation + 1L }
        return status
    }

    /**
     * Explicit restart gated by live `atpd` status under the lifecycle lock so a concurrent stop
     * from Quick Settings or broadcast control is not undone.
     */
    suspend fun restartIfRunning(request: ProxyEngineStartRequest): ProxyEngineStatus {
        val status = operationMutex.withLock {
            val live = statusUnlocked(request.appState)
            if (!live.running) return@withLock live
            startUnlocked(request = request, explicitRestart = true)
        }
        mutableStatusWatchGeneration.update { generation -> generation + 1L }
        return status
    }

    /**
     * Applies updated configuration to an already-running Hurge instance.
     *
     * Hot-reloads `config.dae` via `honk` Native API when binaries and `atp.conf` are unchanged;
     * falls back to a checked `atpd restart` whenever `atp.conf`, API credentials, or native
     * binaries changed.
     */
    suspend fun applyConfigurationIfRunning(request: ProxyEngineStartRequest): ProxyEngineStatus {
        val status = operationMutex.withLock {
            applyConfigurationIfRunningUnlocked(request)
        }
        mutableStatusWatchGeneration.update { generation -> generation + 1L }
        return status
    }

    suspend fun status(appState: AppState? = null): ProxyEngineStatus =
        operationMutex.withLock {
            statusUnlocked(appState)
        }

    internal suspend fun readStatus(appState: AppState? = null): ProxyEngineStatus =
        operationMutex.withLock {
            statusUnlocked(appState)
        }

    suspend fun syncBootScript(state: AppState): Result<Unit> = operationMutex.withLock {
        withContext(Dispatchers.Default) {
            runCatching {
                check(supervisor.checkRootAccess()) {
                    "Root access is required to manage Hurge boot startup"
                }
                val resolvedState = resolveRuntimeState(state)
                val compiled = compileConfigs(resolvedState)
                publisher.publish(
                    AtpdPublishRequest(
                        nativeLibDir = requireNativeLibDir(),
                        atpConfContent = compiled.atpConf,
                        honkConfContent = compiled.honkConf,
                        installBootScript = resolvedState.enableRootBootScript,
                    ),
                ).getOrThrow()
                lastPublishedAtpConf = compiled.atpConf
            }
        }
    }

    suspend fun removeBootScript(): Result<Unit> = operationMutex.withLock {
        withContext(Dispatchers.Default) {
            runCatching {
                check(supervisor.checkRootAccess()) {
                    "Root access is required to remove Hurge boot script"
                }
                supervisor.removeBootScript().getOrThrow()
            }
        }
    }

    override suspend fun <T> withLifecycleLock(action: suspend () -> T): T =
        operationMutex.withLock { action() }

    private suspend fun startUnlocked(
        request: ProxyEngineStartRequest,
        explicitRestart: Boolean,
    ): ProxyEngineStatus = withContext(Dispatchers.Default) {
        check(supervisor.checkRootAccess()) {
            "Root access is required to run Hurge"
        }
        val resolvedState = resolveRuntimeState(request.appState)
        val compiled = compileConfigs(resolvedState)
        val existing = supervisor.queryStatus().getOrNull()

        LocalProxyRuntime.clear()
        val publishResult = publisher.publish(
            AtpdPublishRequest(
                nativeLibDir = requireNativeLibDir(),
                atpConfContent = compiled.atpConf,
                honkConfContent = compiled.honkConf,
                installBootScript = resolvedState.enableRootBootScript,
            ),
        ).getOrThrow()
        lastPublishedAtpConf = compiled.atpConf

        configureRuntimeApi(resolvedState.honkNativeApiPort, resolvedState.honkNativeApiSecret)

        if (
            explicitRestart ||
            publishResult.atpdUpdated ||
            publishResult.honkUpdated ||
            existing?.daemonRunning == true
        ) {
            supervisor.restart().getOrThrow()
        } else {
            supervisor.start().getOrThrow()
        }

        awaitNativeApiReady(resolvedState.honkNativeApiPort)
        reconcileDesiredMode(resolvedState)
        val finalStatus = honkRuntime.refreshStatus().getOrNull()
            ?: supervisor.queryStatus().getOrNull()
        buildStatus(finalStatus, resolvedState.copy(proxyRunning = true))
    }

    private suspend fun applyConfigurationIfRunningUnlocked(
        request: ProxyEngineStartRequest,
    ): ProxyEngineStatus = withContext(Dispatchers.Default) {
        val live = statusUnlocked(request.appState)
        if (!live.running) return@withContext live

        val resolvedState = resolveRuntimeState(request.appState)
        val compiled = compileConfigs(resolvedState)
        val atpChanged = lastPublishedAtpConf == null || lastPublishedAtpConf != compiled.atpConf
        val apiChanged = configuredApiKey == null ||
            configuredApiKey != (resolvedState.honkNativeApiPort to resolvedState.honkNativeApiSecret)

        if (!atpChanged && !apiChanged && live.apiReady) {
            honkRuntime.currentClient()?.let { client ->
                val validation = client.validateConfig(
                    daeText = compiled.honkConf,
                    mode = "full",
                    sourceId = "config.dae",
                ).getOrElse { error ->
                    throw IllegalStateException(
                        "Failed to validate config.dae via honk Native API: ${AtpdSecretRedactor.redact(error.message.orEmpty())}",
                        error,
                    )
                }
                if (!validation.valid) {
                    val errors = validation.diagnostics
                        .filter { diagnostic -> diagnostic.level.equals("error", ignoreCase = true) }
                        .joinToString("; ") { diagnostic ->
                            val code = diagnostic.code?.takeIf(String::isNotBlank)
                            if (code != null) "$code: ${diagnostic.message}" else diagnostic.message
                        }
                    throw IllegalStateException(
                        errors.ifBlank { "Compiled config.dae failed honk validation" },
                    )
                }
            }
        }

        LocalProxyRuntime.clear()
        val publishResult = publisher.publish(
            AtpdPublishRequest(
                nativeLibDir = requireNativeLibDir(),
                atpConfContent = compiled.atpConf,
                honkConfContent = compiled.honkConf,
                installBootScript = resolvedState.enableRootBootScript,
            ),
        ).getOrThrow()
        lastPublishedAtpConf = compiled.atpConf

        val needsSupervisorRestart = atpChanged ||
            apiChanged ||
            publishResult.atpdUpdated ||
            publishResult.honkUpdated ||
            !live.apiReady

        if (needsSupervisorRestart) {
            configureRuntimeApi(resolvedState.honkNativeApiPort, resolvedState.honkNativeApiSecret)
            supervisor.restart().getOrThrow()
            awaitNativeApiReady(resolvedState.honkNativeApiPort)
        } else {
            val reloaded = honkRuntime.currentClient()?.reloadConfig()?.isSuccess == true
            if (!reloaded) {
                val fallback = supervisor.reload()
                if (fallback.isFailure) {
                    supervisor.restart().getOrThrow()
                }
                awaitNativeApiReady(resolvedState.honkNativeApiPort)
            }
        }

        reconcileDesiredMode(resolvedState)
        val finalStatus = honkRuntime.refreshStatus().getOrNull()
            ?: supervisor.queryStatus().getOrNull()
        buildStatus(finalStatus, resolvedState.copy(proxyRunning = true))
    }

    private suspend fun stopUnlocked(): ProxyEngineStatus = withContext(Dispatchers.Default) {
        honkRuntime.stopStreaming()
        val live = supervisor.queryStatus().getOrNull()
        if (live == null || live.daemonRunning || live.coreRunning) {
            supervisor.stop().getOrThrow()
        }
        LocalProxyRuntime.clear()
        honkRuntime.clearLiveTelemetry()
        val finalStatus = honkRuntime.refreshStatus().getOrNull()
            ?: supervisor.queryStatus().getOrNull()
        buildStatus(finalStatus, appState = null)
    }

    private suspend fun statusUnlocked(appState: AppState?): ProxyEngineStatus =
        withContext(Dispatchers.Default) {
            val statusResult = supervisor.queryStatus()
            val runtimeStatus = statusResult.getOrNull()
            if (runtimeStatus == null) {
                LocalProxyRuntime.clear()
                return@withContext ProxyEngineStatus(
                    running = false,
                    apiReady = false,
                    vpnBypassActive = false,
                    atpdStatus = null,
                    appState = appState,
                )
            }
            val running = runtimeStatus.daemonRunning && runtimeStatus.coreRunning
            if (!running) {
                LocalProxyRuntime.clear()
            } else if (appState != null && appState.honkNativeApiSecret.isNotBlank()) {
                val port = appState.honkNativeApiPort.takeIf { it in 1..65535 }
                    ?: runtimeStatus.apiPort.takeIf { it in 1..65535 }
                    ?: DefaultHonkNativeApiPort
                configureRuntimeApi(port, appState.honkNativeApiSecret)
            }
            buildStatus(runtimeStatus, appState)
        }

    private fun resolveRuntimeState(state: AppState): AppState {
        val port = state.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
        val secret = state.honkNativeApiSecret.trim()
            .takeIf { it.isNotEmpty() }
            ?: settingsPreferences.getOrCreateHonkNativeApiSecret()
        return state.copy(
            honkNativeApiPort = port,
            honkNativeApiSecret = secret,
        ).withResolvedDynamicLocalProxyPort()
    }

    private fun compileConfigs(state: AppState): CompiledHurgeConfigs {
        val atpConf = AtpConfigCompiler.compile(state.toAtpConfigSettings(state.honkNativeApiSecret))
        val enableGoogleVpnMode = state.atpdVpnAutoMode ||
            state.atpdVpnTargetMode.equals(DefaultAtpdVpnTargetMode, ignoreCase = true)
        val compileResult = HonkDaeCompiler.compile(
            state = state.toPersistedAppState(),
            apiPort = state.honkNativeApiPort,
            apiSecret = state.honkNativeApiSecret,
            enableGoogleVpnMode = enableGoogleVpnMode,
            options = state.toHonkCompileOptions(),
        )
        compileResult.diagnostics
            .filterIsInstance<HonkCompileDiagnostic.Warning>()
            .forEach { warning ->
                AndroidAppLogger.warn(LogTag, "${warning.code}: ${warning.message}")
            }
        val errors = compileResult.diagnostics.filterIsInstance<HonkCompileDiagnostic.Error>()
        if (errors.isNotEmpty()) {
            throw IllegalStateException(
                errors.joinToString("; ") { diagnostic -> "${diagnostic.code}: ${diagnostic.message}" },
            )
        }
        return CompiledHurgeConfigs(
            atpConf = atpConf,
            honkConf = compileResult.daeText,
        )
    }

    private fun configureRuntimeApi(port: Int, secret: String) {
        val key = port to secret
        if (configuredApiKey != key || honkRuntime.currentClient() == null) {
            honkRuntime.configureApi(port = port, secret = secret)
            configuredApiKey = key
        }
    }

    private suspend fun awaitNativeApiReady(port: Int) {
        val startNanos = System.nanoTime()
        while (elapsedMillis(startNanos) < ApiReadyTimeoutMillis) {
            val client = honkRuntime.currentClient()
            if (client != null && client.getVersion().isSuccess) {
                return
            }
            if (elapsedMillis(startNanos) >= ProcessExitCheckDelayMillis) {
                val status = supervisor.queryStatus().getOrNull()
                if (status != null) {
                    if (status.apiReady) {
                        return
                    }
                    if (!status.daemonRunning && !status.coreRunning) {
                        throw IllegalStateException("atpd and honk exited unexpectedly during startup")
                    }
                }
            }
            delay(ApiReadyPollIntervalMillis)
        }
        throw IllegalStateException("Timed out waiting for honk Native API on 127.0.0.1:$port")
    }

    private suspend fun reconcileDesiredMode(state: AppState) {
        val status = supervisor.queryStatus().getOrNull()
        if (status?.vpnActive == true) {
            return
        }
        val desiredMode = state.honkModeName()
        if (!desiredMode.equals(status?.currentMode, ignoreCase = true)) {
            honkRuntime.setMode(desiredMode).onFailure { error ->
                AndroidAppLogger.warn(
                    LogTag,
                    "Failed to apply mode '$desiredMode': ${AtpdSecretRedactor.redact(error.message.orEmpty())}",
                )
            }
        }
    }

    private fun requireNativeLibDir(): String {
        val dir = appContext.applicationInfo.nativeLibraryDir
        require(!dir.isNullOrBlank()) { "Application nativeLibraryDir is unavailable" }
        return dir
    }

    private fun buildStatus(
        atpdStatus: AtpdRuntimeStatus?,
        appState: AppState?,
    ): ProxyEngineStatus {
        val running = atpdStatus != null && atpdStatus.daemonRunning && atpdStatus.coreRunning
        return ProxyEngineStatus(
            running = running,
            apiReady = atpdStatus?.apiReady == true,
            vpnBypassActive = atpdStatus?.vpnActive == true,
            atpdStatus = atpdStatus,
            appState = appState,
        )
    }

    private fun elapsedMillis(startNanos: Long): Long =
        (System.nanoTime() - startNanos) / 1_000_000L

    private data class CompiledHurgeConfigs(
        val atpConf: String,
        val honkConf: String,
    )

    private companion object {
        const val LogTag = "AndroidProxyEngine"
        const val ApiReadyTimeoutMillis = 10_000L
        const val ProcessExitCheckDelayMillis = 1_500L
        const val ApiReadyPollIntervalMillis = 200L
    }
}
