// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import android.app.Application
import androidx.compose.runtime.snapshotFlow
import app.effects.AppActivityForegroundTracker
import app.effects.RunningConfigurationApplier
import app.effects.SingBoxRuntimeLifecycleCoordinator
import app.effects.observeProxyStatusWatch
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import data.AndroidAppStateStore
import data.AppSettingsPreferences
import data.toPersistedAppState
import engine.atpd.AtpConfigCompiler
import engine.atpd.AtpdPublisher
import engine.atpd.AtpdSupervisorController
import engine.honk.config.HonkCompileDiagnostic
import engine.honk.config.HonkDaeCompiler
import engine.honk.runtime.HonkRuntimeRepository
import engine.proxy.AndroidProxyEngine
import engine.proxy.ProxyServiceResult
import engine.proxy.ProxyServiceUseCase
import features.home.HomeFlowCityGeoCache
import features.home.HomeGeoIpCountryIndex
import features.home.HomeServiceOperation
import features.home.HomeServiceOperationState
import features.logs.AndroidAppLogger
import features.logs.AndroidCoreLogRepository
import features.logs.AndroidLogcatRepository
import features.monitoring.MonitoringRepository
import features.monitoring.overlay.ConnectionMonitorOverlay
import features.outbound.AndroidOutboundPinger
import features.outbound.OutboundCommandResult
import features.outbound.OutboundListProjectionCache
import features.outbound.OutboundPingRuntimeRepository
import features.outbound.OutboundRepository
import features.outbound.OutboundStateGateway
import features.outbound.PassthroughSingBoxOutboundConfigFormatter
import features.outbound.parseOutboundImportContent
import features.resources.ResourceFileUpdateCoordinator
import features.resources.ResourceFileUpdateRequest
import features.resources.ResourceFileUpdateResult
import features.resources.ResourceFileUseCase
import features.resources.isBusy
import features.resources.resourceAutoUpdateIntervalMillis
import features.resources.runtime.AndroidResourceFileDownloadCancellation
import features.resources.runtime.ResourceAutoUpdateScheduler
import features.singbox.HomeWorldMapRepository
import features.subscription.runtime.AndroidSubscriptionPreparer
import features.subscription.runtime.AndroidSubscriptionScheduleGateway
import features.subscription.runtime.SubscriptionScheduler
import features.subscription.usecase.OutboundSubscriptionUpdater
import features.subscription.usecase.SubscriptionInstallConfigUseCase
import features.subscription.usecase.SubscriptionStateGateway
import features.subscription.usecase.prepareSubscription
import features.subscription.usecase.toSubscriptionFetchOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import system.AndroidAppIconFetcher
import system.AndroidRootShellGateway
import ui.feedback.AndroidToastTipNotifier

class AsteriskApplication : Application(), SingletonImageLoader.Factory {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val homeServiceOperationState = HomeServiceOperationState()
    internal val atpdPublisher: AtpdPublisher by lazy {
        AtpdPublisher(AndroidRootShellGateway())
    }
    internal val atpdSupervisor: AtpdSupervisorController by lazy {
        AtpdSupervisorController(
            rootShell = AndroidRootShellGateway(),
            publisher = atpdPublisher,
        )
    }
    internal val honkRuntime: HonkRuntimeRepository by lazy {
        HonkRuntimeRepository(supervisor = atpdSupervisor)
    }
    internal val monitoring: MonitoringRepository by lazy {
        MonitoringRepository(appScope, this, AndroidRootShellGateway(), stateStore, honkRuntime)
    }
    internal val connectionMonitorOverlay: ConnectionMonitorOverlay by lazy {
        ConnectionMonitorOverlay(this, appScope, monitoring, stateStore.state) { active, connectionsVisible ->
            foregroundTracker.setOverlayObservation(active, connectionsVisible)
        }
    }
    internal val singBoxRuntimeLifecycle: SingBoxRuntimeLifecycleCoordinator by lazy {
        SingBoxRuntimeLifecycleCoordinator(appScope, honkRuntime)
    }
    private lateinit var foregroundTracker: AppActivityForegroundTracker
    internal val outboundPingRuntime: OutboundPingRuntimeRepository by lazy {
        OutboundPingRuntimeRepository(
            scope = appScope,
            pinger = AndroidOutboundPinger(),
        )
    }
    internal val outboundListProjectionCache: OutboundListProjectionCache by lazy {
        OutboundListProjectionCache()
    }
    internal val stateStore: AndroidAppStateStore by lazy {
        AndroidAppStateStore.get(applicationContext)
    }

    /** Shared by every entry point so all `atpd`/`honk` lifecycle operations serialize cleanly. */
    internal val proxyEngine: AndroidProxyEngine by lazy {
        AndroidProxyEngine(
            context = applicationContext,
            supervisor = atpdSupervisor,
            publisher = atpdPublisher,
            honkRuntime = honkRuntime,
        )
    }
    internal val subscriptionInstallConfig by lazy {
        SubscriptionInstallConfigUseCase(
            currentState = { stateStore.state.value },
            repository = outboundRepository,
            updater = outboundSubscriptionUpdater,
        )
    }
    internal val outboundRepository: OutboundRepository by lazy {
        OutboundRepository(
            gateway = object : OutboundStateGateway {
                override fun snapshot(): AppState = stateStore.state.value

                override suspend fun commitPreparedAndAwaitPersistence(
                    expected: AppState,
                    updated: AppState,
                ): Result<Boolean> = stateStore.commitPreparedAndAwaitPersistence(expected, updated)
            },
            validate = { state ->
                withContext(Dispatchers.IO) {
                    validateHurgeConfiguration(state)
                }
            },
            onOutboundChanged = { id, json -> outboundPingRuntime.invalidate(id, json) },
            onOutboundRemoved = outboundPingRuntime::remove,
            reportRuntimeCallbackFailure = { operation, error ->
                AndroidAppLogger.error(
                    tag = "OutboundRepository",
                    message = "Runtime callback failed ($operation)",
                    error = error,
                )
            },
        )
    }
    internal val subscriptionPreparer: AndroidSubscriptionPreparer by lazy {
        AndroidSubscriptionPreparer(
            installationHwid = AppSettingsPreferences(applicationContext)
                .getOrCreateSubscriptionHwid(),
        )
    }
    private val outboundSubscriptionScheduler: SubscriptionScheduler by lazy {
        SubscriptionScheduler(
            AndroidSubscriptionScheduleGateway(applicationContext),
        )
    }
    internal val outboundSubscriptionUpdater: OutboundSubscriptionUpdater by lazy {
        OutboundSubscriptionUpdater(
            stateGateway = object : SubscriptionStateGateway {
                override fun snapshot(): AppState = stateStore.state.value

                override suspend fun compareAndSet(
                    expected: AppState,
                    updated: AppState,
                ): Result<Boolean> = when (
                    val result = outboundRepository.persistImport(expected, updated)
                ) {
                    OutboundCommandResult.ImportPersisted -> {
                        // Failure bookkeeping commits through here too; only new outbounds apply.
                        if (updated.outboundConfigChangedFrom(expected)) runningConfigurationApplier.request()
                        Result.success(true)
                    }
                    OutboundCommandResult.Conflict -> Result.success(false)
                    is OutboundCommandResult.Invalid -> Result.failure(result.error)
                    is OutboundCommandResult.PersistenceFailed -> Result.failure(result.error)
                    else -> Result.failure(
                        IllegalStateException("Unexpected subscription persistence result: $result"),
                    )
                }
            },
            prepare = { group, state ->
                prepareSubscription(
                    sourceUrl = group.url,
                    userAgent = group.userAgent,
                    ageSecretKey = group.ageSecretKey,
                    localContent = null,
                    subscriptionPreparer = subscriptionPreparer,
                    fetchOptions = state.toSubscriptionFetchOptions(group),
                    etag = group.subscriptionEtag,
                    lastModified = group.subscriptionLastModified,
                    verifyConfiguration = false,
                )
            },
            parse = { content, group, state ->
                parseOutboundImportContent(
                    content,
                    jsonFormatter = PassthroughSingBoxOutboundConfigFormatter,
                    providerFetcher = { request ->
                        subscriptionPreparer.fetchProvider(request, group.userAgent, state.toSubscriptionFetchOptions(group))
                    },
                    sourceUrl = group.url,
                )
            },
            validate = { state ->
                withContext(Dispatchers.IO) {
                    validateHurgeConfiguration(state)
                }
            },
            formatDuplicateName = { name, ordinal ->
                applicationContext.getString(R.string.outbound_group_name_duplicate, name, ordinal)
            },
        )
    }

    private val resourceFileUseCase by lazy {
        ResourceFileUseCase(
            context = this,
            resourceFilePicker = { null },
            currentAppState = { stateStore.state.value },
        )
    }
    internal val resourceFileUpdateCoordinator by lazy {
        ResourceFileUpdateCoordinator(
            scope = appScope,
            execute = { request ->
                when (request) {
                    is ResourceFileUpdateRequest.BuiltIn -> resourceFileUseCase.update(
                        kind = request.kind,
                        source = request.source,
                        options = request.options,
                        customResourceFiles = request.customResourceFiles,
                    )
                    is ResourceFileUpdateRequest.Custom -> resourceFileUseCase.updateCustom(
                        customFile = request.file,
                        options = request.options,
                        customResourceFiles = request.customResourceFiles,
                    )
                    is ResourceFileUpdateRequest.CustomBatch -> resourceFileUseCase.updateCustomBatch(
                        customFiles = request.files,
                        options = request.options,
                        allCustomResourceFiles = request.customResourceFiles,
                    )
                    is ResourceFileUpdateRequest.All -> resourceFileUseCase.update(
                        source = request.source,
                        options = request.options,
                        customResourceFiles = request.customResourceFiles,
                    )
                }
            },
            cancelRunning = AndroidResourceFileDownloadCancellation::cancel,
        )
    }

    /** Applies successful resource and subscription updates to a running Hurge core. */
    private val runningConfigurationApplier by lazy {
        RunningConfigurationApplier(
            scope = appScope,
            updatesBusy = resourceFileUpdateCoordinator.state.map { state -> state.isBusy },
            apply = ::applyConfigurationToRunningCore,
            reportFailure = { error ->
                AndroidAppLogger.error(RunningConfigurationLogTag, "Automatic configuration apply failed", error)
            },
        )
    }

    private fun validateHurgeConfiguration(state: AppState) {
        val resolvedPort = state.honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
        val resolvedSecret = state.honkNativeApiSecret.trim().ifEmpty {
            AppSettingsPreferences(applicationContext).getOrCreateHonkNativeApiSecret()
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

    /**
     * Applies updated configuration when the Hurge core is already running, claiming the home
     * service operation state so manual start/stop, banners, and background updates never overlap.
     */
    private suspend fun applyConfigurationToRunningCore() {
        while (true) {
            snapshotFlow { homeServiceOperationState.isIdle() }.first { idle -> idle }
            val claimed = withContext(Dispatchers.Main.immediate) {
                homeServiceOperationState.isIdle().also { idle ->
                    if (idle) homeServiceOperationState.operation = HomeServiceOperation.Applying
                }
            }
            if (claimed) break
        }
        try {
            val useCase = ProxyServiceUseCase(proxyEngine)
            val current = stateStore.state.value
            if (useCase.isRunning(current) != true) return
            val snapshot = current.copy(proxyRunning = true)
            when (val result = useCase.applyConfiguration(snapshot)) {
                is ProxyServiceResult.Success -> {
                    AndroidAppLogger.info(RunningConfigurationLogTag, "Applied updated Hurge configuration")
                    stateStore.update { state ->
                        state.copy(
                            proxyRunning = result.proxyRunning,
                            localProxyPort = result.appState?.localProxyPort ?: state.localProxyPort,
                            honkNativeApiPort = result.appState?.honkNativeApiPort ?: state.honkNativeApiPort,
                            honkNativeApiSecret = result.appState?.honkNativeApiSecret?.takeIf(String::isNotBlank)
                                ?: state.honkNativeApiSecret,
                            pendingConfigRestart = state.pendingConfigRestart &&
                                state.runtimeConfigChangedFrom(snapshot),
                        )
                    }
                }
                is ProxyServiceResult.Failed -> {
                    useCase.isRunning(snapshot)?.let { running ->
                        stateStore.update { state -> state.copy(proxyRunning = running) }
                    }
                    AndroidToastTipNotifier(applicationContext).showError(
                        result.error,
                        getString(R.string.proxy_service_auto_apply_failed),
                    )
                }
            }
        } finally {
            withContext(Dispatchers.Main.immediate) {
                homeServiceOperationState.operation = HomeServiceOperation.Idle
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            resourceFileUpdateCoordinator.results.collect { result ->
                if (result is ResourceFileUpdateResult.Success) runningConfigurationApplier.request()
            }
        }
        appScope.launch {
            runCatching {
                resourceFileUseCase.restoreBundledDefaults(stateStore.state.value.resourceFileSource)
            }.onFailure { error ->
                AndroidAppLogger.warn("AsteriskApplication", "Failed to restore bundled resources", error)
            }
        }
        appScope.launch {
            val scheduler = ResourceAutoUpdateScheduler(applicationContext)
            stateStore.state
                .map { state -> resourceAutoUpdateIntervalMillis(state.enableResourceAutoUpdate, state.resourceAutoUpdateInterval) }
                .distinctUntilChanged()
                .collect(scheduler::reconcile)
        }
        AndroidLogcatRepository.initialize(applicationContext)
        AndroidCoreLogRepository.initialize(applicationContext)
        appScope.launch(Dispatchers.IO) {
            val _ = runCatching { HomeWorldMapRepository.load(applicationContext) }
            val _ = runCatching { HomeGeoIpCountryIndex.load(applicationContext) }
            val _ = runCatching { HomeFlowCityGeoCache.load(applicationContext) }
        }
        foregroundTracker = AppActivityForegroundTracker(singBoxRuntimeLifecycle)
        registerActivityLifecycleCallbacks(foregroundTracker)
        appScope.launch {
            foregroundTracker.statusWatchRequired.collectLatest { required ->
                if (required) {
                    observeProxyStatusWatch(
                        stateStore = stateStore,
                        proxyEngine = proxyEngine,
                        honkRuntime = honkRuntime,
                        updateAppState = stateStore::update,
                    )
                }
            }
        }
        appScope.launch {
            stateStore.state
                .map { state ->
                    state.outboundGroups.map { group ->
                        SubscriptionScheduleKey(
                            id = group.id,
                            url = group.url,
                            interval = group.updateInterval,
                            enabled = group.enabled,
                        )
                    }
                }
                .distinctUntilChanged()
                .collect {
                    outboundSubscriptionScheduler.reconcile(
                        stateStore.state.value.outboundGroups,
                    )
                }
        }
        appScope.launch {
            val initialState = stateStore.state.value
            if (initialState.honkNativeApiPort in 1..65535 && initialState.honkNativeApiSecret.isNotBlank()) {
                honkRuntime.configureApi(
                    port = initialState.honkNativeApiPort,
                    secret = initialState.honkNativeApiSecret,
                )
            }
            runCatching {
                val status = proxyEngine.readStatus(initialState)
                stateStore.update { state ->
                    if (state.proxyRunning == status.running) state else state.copy(proxyRunning = status.running)
                }
                if (status.running) {
                    honkRuntime.refreshStatus()
                }
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(AndroidAppIconFetcher.Factory(this@AsteriskApplication))
                add(AndroidAppIconFetcher.CacheKeyer())
            }
            .build()
    }

    private data class SubscriptionScheduleKey(
        val id: Int,
        val url: String,
        val interval: String,
        val enabled: Boolean,
    )
}

private fun HomeServiceOperationState.isIdle(): Boolean =
    operation == HomeServiceOperation.Idle && !modeOperationInProgress

private const val RunningConfigurationLogTag = "RunningConfiguration"
