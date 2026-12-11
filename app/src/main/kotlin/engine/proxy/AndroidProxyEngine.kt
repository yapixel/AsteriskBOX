// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import android.content.Context
import app.AppState
import app.DefaultAtpdVpnTargetMode
import app.DefaultHonkNativeApiPort
import app.deriveAtpdIpcPort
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
import kotlinx.coroutines.CancellationException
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
    private val nativeLibDirProvider: () -> String?,
    private val supervisor: AtpdSupervisorController,
    private val publisher: AtpdPublisher,
    private val honkRuntime: HonkRuntimeRepository,
    private val defaultApiSecretProvider: () -> String,
    private val resourceDirProvider: () -> String? = { null },
    private val portInUseChecker: suspend (Int) -> Boolean = { false },
) : ProxyLifecycleLock {
    constructor(
        context: Context,
        supervisor: AtpdSupervisorController = AtpdSupervisorController(),
        publisher: AtpdPublisher = AtpdPublisher(),
        honkRuntime: HonkRuntimeRepository,
        settingsPreferences: AppSettingsPreferences = AppSettingsPreferences(context.applicationContext),
    ) : this(
        nativeLibDirProvider = { context.applicationContext.applicationInfo.nativeLibraryDir },
        supervisor = supervisor,
        publisher = publisher,
        honkRuntime = honkRuntime,
        defaultApiSecretProvider = settingsPreferences::getOrCreateHonkNativeApiSecret,
        resourceDirProvider = {
            features.resources.runtime.AndroidResourceFileStore(context.applicationContext).dataDir.absolutePath
        },
        portInUseChecker = ::isLoopbackPortInUse,
    )

    private val operationMutex = Mutex()
    private val mutableStatusWatchGeneration = MutableStateFlow(0L)

    /** What the running `atpd` was last started with; on-disk files may be newer (boot sync). */
    private var appliedRuntime: AppliedRuntime? = null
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
                val running = supervisor.queryStatus().getOrNull()
                    ?.let { status -> status.daemonRunning || status.coreRunning } == true
                if (running) {
                    // Configs and binaries on disk must keep matching the running atpd until Apply restarts it;
                    // the running instance already published configs the boot script can use.
                    if (resolvedState.enableRootBootScript) {
                        supervisor.installBootScript().getOrThrow()
                    } else {
                        supervisor.removeBootScript().getOrThrow()
                    }
                } else {
                    val compiled = compileConfigs(resolvedState)
                    publisher.publish(
                        AtpdPublishRequest(
                            nativeLibDir = requireNativeLibDir(),
                            atpConfContent = compiled.atpConf,
                            honkConfContent = compiled.honkConf,
                            installBootScript = resolvedState.enableRootBootScript,
                            resourceDir = resolveResourceDirOrNull(),
                        ),
                    ).getOrThrow()
                }
                Unit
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
        if (existing == null) {
            supervisor.stopLegacyIfPresent()
        }
        if (existing?.daemonRunning != true) {
            supervisor.stopExternalAtpIfPresent().getOrThrow()
        }
        val reusingSamePort = existing?.coreRunning == true &&
            existing.apiPort == resolvedState.honkNativeApiPort
        if (!reusingSamePort) {
            ensureApiPortAvailable(resolvedState.honkNativeApiPort)
        }

        LocalProxyRuntime.clear()
        val publishResult = publisher.publish(
            AtpdPublishRequest(
                nativeLibDir = requireNativeLibDir(),
                atpConfContent = compiled.atpConf,
                honkConfContent = compiled.honkConf,
                installBootScript = resolvedState.enableRootBootScript,
                resourceDir = resolveResourceDirOrNull(),
            ),
        ).getOrThrow()

        configureRuntimeApi(
            resolvedState.honkNativeApiPort,
            resolvedState.effectiveRuntimeApiSecret(),
            resolvedState.honkNativeApiSecret,
        )

        appliedRuntime = null
        try {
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
        } catch (error: Throwable) {
            // Do not leave traffic redirected by an instance whose API never became ready.
            if (error !is CancellationException) {
                supervisor.stop().onFailure { stopError ->
                    AndroidAppLogger.warn(
                        LogTag,
                        "Failed to stop atpd after failed start: ${AtpdSecretRedactor.redact(stopError.message.orEmpty())}",
                    )
                }
            }
            throw error
        }
        appliedRuntime = resolvedState.toAppliedRuntime(compiled)
        val liveStatus = supervisor.queryStatus().getOrNull()
        reconcileDesiredMode(resolvedState, liveStatus)
        if (liveStatus != null) {
            honkRuntime.applyStatus(liveStatus)
        }
        buildStatus(liveStatus, resolvedState.copy(proxyRunning = true))
    }

    private suspend fun applyConfigurationIfRunningUnlocked(
        request: ProxyEngineStartRequest,
    ): ProxyEngineStatus = withContext(Dispatchers.Default) {
        val live = statusUnlocked(request.appState)
        if (!live.running) return@withContext live

        val resolvedState = resolveRuntimeState(request.appState)
        val compiled = compileConfigs(resolvedState)
        val desiredRuntime = resolvedState.toAppliedRuntime(compiled)
        val runtimeChanged = appliedRuntime != desiredRuntime

        if (!runtimeChanged && live.apiReady) {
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
                resourceDir = resolveResourceDirOrNull(),
            ),
        ).getOrThrow()

        val needsSupervisorRestart = runtimeChanged ||
            publishResult.atpdUpdated ||
            publishResult.honkUpdated ||
            !live.apiReady

        if (needsSupervisorRestart) {
            if (appliedRuntime?.apiPort != desiredRuntime.apiPort) {
                ensureApiPortAvailable(resolvedState.honkNativeApiPort)
            }
            appliedRuntime = null
            configureRuntimeApi(
                resolvedState.honkNativeApiPort,
                resolvedState.effectiveRuntimeApiSecret(),
            )
            try {
                supervisor.restart().getOrThrow()
                awaitNativeApiReady(resolvedState.honkNativeApiPort)
            } catch (error: Throwable) {
                if (error !is CancellationException) {
                    supervisor.stop().onFailure { stopError ->
                        AndroidAppLogger.warn(
                            LogTag,
                            "Failed to stop atpd after failed apply restart: ${AtpdSecretRedactor.redact(stopError.message.orEmpty())}",
                        )
                    }
                }
                throw error
            }
            appliedRuntime = desiredRuntime
        } else {
            val reloaded = honkRuntime.reloadConfigAndAwait().isSuccess
            if (!reloaded) {
                supervisor.restart().getOrThrow()
                awaitNativeApiReady(resolvedState.honkNativeApiPort)
            }
        }

        val liveStatus = supervisor.queryStatus().getOrNull()
        reconcileDesiredMode(resolvedState, liveStatus)
        if (liveStatus != null) {
            honkRuntime.applyStatus(liveStatus)
        }
        buildStatus(liveStatus, resolvedState.copy(proxyRunning = true))
    }

    private suspend fun stopUnlocked(): ProxyEngineStatus = withContext(Dispatchers.Default) {
        // Streams are owned by the lifecycle coordinator; they reconnect when the core comes back.
        val live = supervisor.queryStatus().getOrNull()
        if (live == null || live.daemonRunning || live.coreRunning) {
            supervisor.stop().getOrThrow()
        }
        appliedRuntime = null
        LocalProxyRuntime.clear()
        honkRuntime.clearLiveTelemetry()
        val finalStatus = supervisor.queryStatus().getOrNull()
        if (finalStatus != null) {
            honkRuntime.applyStatus(finalStatus)
        }
        buildStatus(finalStatus, appState = null)
    }

    private suspend fun statusUnlocked(appState: AppState?): ProxyEngineStatus =
        withContext(Dispatchers.Default) {
            if (appState != null) {
                val ipcSecret = appState.honkNativeApiSecret.trim()
                    .takeIf { it.isNotEmpty() }
                    ?: runCatching { defaultApiSecretProvider() }.getOrDefault("")
                if (ipcSecret.length >= AtpConfigCompiler.MIN_IPC_SECRET_LENGTH) {
                    supervisor.configureIpc(deriveAtpdIpcPort(appState.honkNativeApiPort), ipcSecret)
                }
            }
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
            } else {
                // Talk to the API the running core serves, not to edited settings that Apply has not restarted into.
                val applied = appliedRuntime
                val port = applied?.apiPort
                    ?: runtimeStatus.apiPort.takeIf { it in 1..65535 }
                    ?: appState?.honkNativeApiPort?.takeIf { it in 1..65535 }
                    ?: DefaultHonkNativeApiPort
                val secret = applied?.apiSecret
                    ?: appState?.let {
                        if (it.honkNativeApiRemoteAccess) {
                            ""
                        } else {
                            it.honkNativeApiSecret.trim().takeIf(String::isNotEmpty)
                                ?: runCatching { defaultApiSecretProvider() }.getOrNull()
                        }
                    }
                if (secret != null) {
                    val ipcSecret = appState?.honkNativeApiSecret?.trim()?.takeIf(String::isNotEmpty)
                        ?: runCatching { defaultApiSecretProvider() }.getOrDefault("")
                    configureRuntimeApi(port, secret, ipcSecret)
                }
            }
            buildStatus(runtimeStatus, appState)
        }

    private fun resolveRuntimeState(state: AppState): AppState {
        val port = state.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
        val secret = state.honkNativeApiSecret.trim()
            .takeIf { it.isNotEmpty() }
            ?: defaultApiSecretProvider()
        return state.copy(
            honkNativeApiPort = port,
            honkNativeApiSecret = secret,
        ).withResolvedDynamicLocalProxyPort()
    }

    private fun compileConfigs(state: AppState): CompiledHurgeConfigs {
        val atpConf = AtpConfigCompiler.compile(
            state.toAtpConfigSettings(
                resolvedApiSecret = state.effectiveRuntimeApiSecret(),
                resolvedIpcSecret = state.honkNativeApiSecret,
            ),
        )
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

    private fun configureRuntimeApi(port: Int, secret: String, ipcSecret: String = secret) {
        val key = port to secret
        if (configuredApiKey != key || honkRuntime.currentClient() == null) {
            honkRuntime.configureApi(port = port, secret = secret)
            configuredApiKey = key
        }
        if (ipcSecret.length >= AtpConfigCompiler.MIN_IPC_SECRET_LENGTH) {
            supervisor.configureIpc(deriveAtpdIpcPort(port), ipcSecret)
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
                    if (!status.coreRunning) {
                        val baseReason = if (!status.daemonRunning) {
                            "atpd and honk exited unexpectedly during startup"
                        } else {
                            "honk core failed to stay running on 127.0.0.1:$port"
                        }
                        val detail = status.lastError?.takeIf(String::isNotBlank)
                            ?: if (!status.daemonRunning) supervisor.readRecentLogTail() else null
                        val reason = if (detail != null) "$baseReason: $detail" else baseReason
                        throw IllegalStateException(reason)
                    }
                }
            }
            delay(ApiReadyPollIntervalMillis)
        }
        throw IllegalStateException("Timed out waiting for honk Native API on 127.0.0.1:$port")
    }

    private suspend fun reconcileDesiredMode(state: AppState, status: AtpdRuntimeStatus?) {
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

    private suspend fun ensureApiPortAvailable(port: Int) {
        if (portInUseChecker(port)) {
            throw IllegalStateException(
                "Native API port $port is already in use by another process. " +
                    "Stop the conflicting service or change the Native API port in Settings.",
            )
        }
    }

    private fun resolveResourceDirOrNull(): String? =
        runCatching { resourceDirProvider() }.getOrNull()

    private fun requireNativeLibDir(): String {
        val dir = nativeLibDirProvider()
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

    private data class AppliedRuntime(
        val atpConf: String,
        val apiPort: Int,
        val apiSecret: String,
        val apiRemoteAccess: Boolean,
    ) {
        override fun toString(): String =
            "AppliedRuntime(apiPort=$apiPort, apiRemoteAccess=$apiRemoteAccess)"
    }

    private fun AppState.effectiveRuntimeApiSecret(): String =
        if (honkNativeApiRemoteAccess) "" else honkNativeApiSecret

    private fun AppState.toAppliedRuntime(compiled: CompiledHurgeConfigs) = AppliedRuntime(
        atpConf = compiled.atpConf,
        apiPort = honkNativeApiPort,
        apiSecret = effectiveRuntimeApiSecret(),
        apiRemoteAccess = honkNativeApiRemoteAccess,
    )

    private companion object {
        const val LogTag = "AndroidProxyEngine"
        const val ApiReadyTimeoutMillis = 10_000L
        const val ProcessExitCheckDelayMillis = 1_500L
        const val ApiReadyPollIntervalMillis = 200L
        const val PortProbeTimeoutMillis = 250

        private suspend fun isLoopbackPortInUse(port: Int): Boolean = withContext(Dispatchers.IO) {
            runCatching {
                java.net.Socket().use { socket ->
                    socket.connect(
                        java.net.InetSocketAddress("127.0.0.1", port),
                        PortProbeTimeoutMillis,
                    )
                }
                true
            }.getOrDefault(false)
        }
    }
}
