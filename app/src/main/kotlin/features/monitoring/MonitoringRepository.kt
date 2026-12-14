// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring

import android.content.Context
import android.os.SystemClock
import data.AndroidAppStateStore
import engine.atpd.AtpdRuntimeStatus
import engine.honk.runtime.HonkConnection
import engine.honk.runtime.HonkConnectionList
import engine.honk.runtime.HonkDnsLogRecord
import engine.honk.runtime.HonkRuntimeRepository
import engine.honk.runtime.HonkTrafficPoint
import engine.network.DnsAnswer
import engine.network.DnsEvent
import engine.network.DnsEventUpdate
import features.home.HomeFlowCityGeoCache
import features.home.HomeGeoIpCountryIndex
import features.home.HomeProxyCountryFlow
import features.home.flowGeoHostKeyOrNull
import features.home.publicIpv4Prefix24OrNull
import features.logs.AndroidAppLogger
import features.monitoring.dns.DnsMonitorCollector
import features.monitoring.dns.DnsMonitorTarget
import features.monitoring.network.AddressFamily
import features.monitoring.network.AndroidNetworkMonitor
import features.monitoring.network.PublicNetworkProbeClient
import features.monitoring.network.PublicNetworkProbeMemoryCache
import features.monitoring.network.PublicNetworkProbeState
import features.monitoring.network.PublicProbeProxy
import features.monitoring.network.applyPublicProbeAttempt
import features.monitoring.network.applyPublicProbeAttempts
import features.monitoring.resource.AndroidProcessStatsSource
import features.monitoring.resource.AppProcessStatsReading
import features.monitoring.resource.ProcessStatsReading
import features.monitoring.resource.ProcessStatsSample
import features.monitoring.resource.ProcessStatsSourceKind
import features.monitoring.resource.ProcessTickSnapshot
import features.monitoring.resource.appendProcessStatsSample
import features.monitoring.resource.calculateProcessCpuPercent
import features.monitoring.resource.readSelfProcessRssBytes
import features.monitoring.traffic.TrafficLedgerSample
import features.monitoring.traffic.TrafficLedgerStore
import features.monitoring.traffic.localTrafficDay
import java.time.Instant
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import system.AndroidRootShellGateway
import system.ShellExecOptions

internal class MonitoringRepository(
    private val appScope: CoroutineScope,
    context: Context,
    private val rootAccess: AndroidRootShellGateway,
    private val stateStore: AndroidAppStateStore,
    private val honkRuntime: HonkRuntimeRepository,
) {
    private val processStatsSource = AndroidProcessStatsSource(rootAccess, honkRuntime)
    private val appContext = context.applicationContext
    private val networkMonitor = AndroidNetworkMonitor(context)
    private val publicNetworkProbeClient = PublicNetworkProbeClient(
        proxyProvider = { resolvePublicProbeProxy() },
    )
    private val trafficLedgerStore = TrafficLedgerStore(context)
    private val dnsCollector by lazy { DnsMonitorCollector(context.applicationContext) }
    private var previousProcessSnapshot: ProcessTickSnapshot? = null
    private var previousProcessSource: ProcessStatsSourceKind? = null
    private var previousSupervisorSnapshot: ProcessTickSnapshot? = null
    private var previousAppSnapshot: ProcessTickSnapshot? = null
    private var previousAppKeys: List<Pair<Int, Long>> = emptyList()
    private var previousAppTicksFromProcStat: Boolean? = null
    private var lastProcessSampleElapsedMillis: Long = 0L
    private var trackedSessionPid: Int? = null
    private var trackedSessionStartMillis: Long = 0L
    private var previousSessionUptimeSec: Long = 0L
    private var networkPageWasVisible = false
    private var networkPageSessionId: String? = null
    private var publicProbeGeneration = 0L
    private var publicProbeJob: Job? = null
    private var publicProbeNetworkPageScoped = false
    private var homeProbeProxyRunning: Boolean? = null
    private var homeProbeContextKey: String? = null

    @Volatile
    private var directSystemNetworkProbe: Boolean = false

    @Volatile
    private var connectionDetailsCollected: Boolean = false
    private var lastPublicProbeCompletedAtMillis: Long = 0L
    private var previousFlowConnBytes: Map<String, Pair<Long, Long>> = emptyMap()
    private val previousFlowDirection = HashMap<String, Boolean>(16)
    private var flowCityLookupJob: Job? = null
    private var lastFlowCityLookupElapsedMillis: Long = 0L
    private val connectionRefreshMutex = Mutex()
    private val exitLocationPrefs =
        context.applicationContext.getSharedPreferences(HomeExitLocationPrefsName, Context.MODE_PRIVATE)
    private val observerCounts = MutableStateFlow<Map<MonitoringIntent, Int>>(emptyMap())
    private val observerRegistry = MonitoringObserverRegistry { counts ->
        observerCounts.value = counts
    }
    private val mutableState = MutableStateFlow(
        MonitoringState(
            network = MonitoringNetworkSummary(publicProbe = restoreInitialPublicProbe()),
        ),
    )

    private fun restoreInitialPublicProbe(): PublicNetworkProbeState {
        val memory = PublicNetworkProbeMemoryCache.read()
        val hasMemoryLocation = listOf(memory.ipv4, memory.ipv6, memory.cloudflareIpv4, memory.cloudflareIpv6)
            .any { it.countryCode.trim().length == 2 }
        if (hasMemoryLocation) return memory
        val countryCode = exitLocationPrefs.getString(PrefExitCountryCode, null)?.trim().orEmpty()
        if (countryCode.length != 2) return memory
        val city = exitLocationPrefs.getString(PrefExitCity, null)?.trim().orEmpty()
        val lat = if (exitLocationPrefs.contains(PrefExitLatitude)) {
            java.lang.Double.longBitsToDouble(exitLocationPrefs.getLong(PrefExitLatitude, 0L))
        } else {
            null
        }
        val lon = if (exitLocationPrefs.contains(PrefExitLongitude)) {
            java.lang.Double.longBitsToDouble(exitLocationPrefs.getLong(PrefExitLongitude, 0L))
        } else {
            null
        }
        return memory.copy(
            ipv4 = memory.ipv4.copy(
                countryCode = countryCode,
                city = city,
                latitude = lat,
                longitude = lon,
            ),
        ).also(PublicNetworkProbeMemoryCache::write)
    }

    private fun persistExitLocation(probe: PublicNetworkProbeState) {
        val candidate = listOf(probe.ipv4, probe.ipv6, probe.cloudflareIpv4, probe.cloudflareIpv6)
            .firstOrNull { it.countryCode.trim().length == 2 } ?: return
        val editor = exitLocationPrefs.edit()
            .putString(PrefExitCountryCode, candidate.countryCode.trim())
        val city = candidate.city.trim()
        if (city.isNotEmpty()) {
            editor.putString(PrefExitCity, city)
        } else {
            editor.remove(PrefExitCity)
        }
        val lat = candidate.latitude
        val lon = candidate.longitude
        if (lat != null && lon != null) {
            editor.putLong(PrefExitLatitude, java.lang.Double.doubleToRawLongBits(lat))
            editor.putLong(PrefExitLongitude, java.lang.Double.doubleToRawLongBits(lon))
        } else {
            editor.remove(PrefExitLatitude).remove(PrefExitLongitude)
        }
        editor.apply()
    }

    val state: StateFlow<MonitoringState> = mutableState.asStateFlow()
    val dns get() = dnsCollector.state
    val dnsAvailable: Flow<Boolean> = flowOf(true)

    init {
        appScope.launch {
            var dnsJob: Job? = null
            observerCounts
                .map(::resolveMonitoringPlan)
                .distinctUntilChanged()
                .map { plan ->
                    if (plan.observeDnsEvents && dnsJob == null) {
                        dnsJob = launch { collectDnsEvents() }
                    } else if (!plan.observeDnsEvents && dnsJob != null) {
                        dnsJob?.cancelAndJoin()
                        dnsJob = null
                    }
                    // Changes to other monitoring demands do not restart DNS.
                    plan.copy(observeDnsEvents = false)
                }
                .distinctUntilChanged()
                .collectLatest { plan ->
                    updateNetworkPageVisibility(plan.networkPageVisible)
                    if (plan.refreshLocalNetworkOnEnter) refreshLocalNetworkSnapshot()
                    coroutineScope {
                        if (plan.observeRuntimeSummary) {
                            launch {
                                combine(stateStore.state, honkRuntime.status) { app, status ->
                                    app.proxyRunning && status.coreRunning
                                }
                                    .distinctUntilChanged()
                                    .collect(::refreshRuntimeSummary)
                            }
                        }
                        plan.resourceIntervalMillis?.let { interval ->
                            launch { collectResourceStats(interval, plan.recordResourceHistory) }
                        }
                        plan.connectionIntervalMillis?.let { interval ->
                            launch { collectConnections(interval, plan.collectConnectionDetails) }
                        }
                        plan.trafficIntervalMillis?.let { interval ->
                            launch { collectTrafficStats(interval) }
                        }
                    }
                }
        }
    }

    private suspend fun collectDnsEvents() {
        val target = combine(stateStore.state, honkRuntime.status) { app, status ->
            val pid = status.corePid?.toLong()
            DnsMonitorTarget(app.runMode, pid, app.proxyRunning && status.coreRunning && status.apiReady)
                .takeIf { app.proxyRunning }
        }.distinctUntilChanged()
        dnsCollector.observe(target) { pollHonkDnsEvents() }
    }

    private fun pollHonkDnsEvents(): Flow<DnsEventUpdate> = flow {
        emit(DnsEventUpdate.Ready)
        var nextSequence = 1L
        val seenIds = LinkedHashSet<String>()
        while (currentCoroutineContext().isActive) {
            val client = honkRuntime.currentClient()
            if (client != null) {
                val response = client.getDnsLog(limit = 200).getOrNull()
                if (response != null) {
                    for (record in response.records) {
                        val dedupKey = record.id.ifBlank {
                            "${record.observedAt}:${record.question?.name.orEmpty()}:${record.question?.rtype.orEmpty()}"
                        }
                        if (!seenIds.add(dedupKey)) continue
                        if (seenIds.size > MaxSeenDnsIds) {
                            val oldest = seenIds.iterator().next()
                            seenIds.remove(oldest)
                        }
                        emit(DnsEventUpdate.Received(record.toDnsEvent(nextSequence++)))
                    }
                }
            }
            delay(DnsPollIntervalMillis.milliseconds)
        }
    }

    fun connectionOverlayStats(): Flow<ConnectionOverlayStats> {
        val traffic = combine(
            stateStore.state,
            honkRuntime.status,
            honkRuntime.trafficStats,
            honkRuntime.trafficHistory,
        ) { appState, status, summary, history ->
            if (!appState.proxyRunning || !status.coreRunning || summary == null) {
                ConnectionOverlayStats()
            } else {
                ConnectionOverlayStats(
                    uploadRate = summary.rates?.uploadBytesPerSecondLong ?: 0L,
                    downloadRate = summary.rates?.downloadBytesPerSecondLong ?: 0L,
                    sessionUploadBytes = summary.bytes.uploadLong,
                    sessionDownloadBytes = summary.bytes.downloadLong,
                    trafficSamples = history.takeLast(ConnectionOverlayTrafficSampleLimit).map(HonkTrafficPoint::toSample),
                )
            }
        }.distinctUntilChanged()
        val resources = state.map { it.resource.cpuPercent to it.resource.memoryBytes }.distinctUntilChanged()
        return combine(traffic, resources) { stats, (cpuPercent, memoryBytes) ->
            stats.copy(cpuPercent = cpuPercent, memoryBytes = memoryBytes)
        }.distinctUntilChanged()
    }

    fun observe(intent: MonitoringIntent, pageSessionId: String? = null): MonitoringObservation {
        if (intent == MonitoringIntent.Network && pageSessionId != null) {
            networkPageSessionId = pageSessionId
        }
        observerRegistry.acquire(intent)
        if (intent == MonitoringIntent.Home) {
            refreshHomePublicIpv4()
        }
        return MonitoringObservation {
            observerRegistry.release(intent)
        }
    }

    suspend fun probeProxyEntry(hosts: List<String>, family: AddressFamily?) =
        networkMonitor.probeProxyEntry(hosts, family)

    fun refreshPublicNetworkProbe(family: AddressFamily? = null) {
        startPublicNetworkProbe(family)
    }

    fun refreshHomeExitProbe(contextKey: String, useDirectSystemNetwork: Boolean = false) {
        val routeChanged = useDirectSystemNetwork != directSystemNetworkProbe
        directSystemNetworkProbe = useDirectSystemNetwork
        val proxyRunning = stateStore.state.value.proxyRunning
        val probe = mutableState.value.network.publicProbe
        val lastCompletedAt = lastPublicProbeCompletedAtMillis
        val age = System.currentTimeMillis() - lastCompletedAt
        val fresh = lastCompletedAt > 0L && age in 0 until HomePublicProbeMinIntervalMillis
        if (proxyRunning == homeProbeProxyRunning && !routeChanged) {
            if (homeProbeContextKey == null && (probe.refreshing || fresh)) {
                homeProbeContextKey = contextKey
                return
            }
            if (contextKey == homeProbeContextKey && (probe.refreshing || fresh)) return
        }
        homeProbeProxyRunning = proxyRunning
        homeProbeContextKey = contextKey
        startPublicNetworkProbe(AddressFamily.Ipv4, networkPageScoped = false)
    }

    private fun refreshHomePublicIpv4() {
        val proxyRunning = stateStore.state.value.proxyRunning
        val probe = mutableState.value.network.publicProbe
        val lastCompletedAt = lastPublicProbeCompletedAtMillis
        val age = System.currentTimeMillis() - lastCompletedAt
        val fresh = lastCompletedAt > 0L && age in 0 until HomePublicProbeMinIntervalMillis
        if (probe.refreshing || (fresh && proxyRunning == homeProbeProxyRunning)) return
        homeProbeProxyRunning = proxyRunning
        startPublicNetworkProbe(AddressFamily.Ipv4, networkPageScoped = false)
    }

    fun refreshNetworkStatus() {
        refreshLocalNetworkSnapshot()
        startPublicNetworkProbe()
    }

    suspend fun closeConnection(connectionId: String): Result<Unit> {
        val connectionIsVisible = mutableState.value.connections.snapshot.connections.any { connection ->
            connection.id == connectionId
        }
        if (!connectionIsVisible) {
            AndroidAppLogger.debug(LogTag, "Discarded close request for vanished connection: $connectionId")
            return Result.success(Unit)
        }
        val result = honkRuntime.closeConnection(connectionId)
        if (result.isFailure) return result
        refreshConnections()
        return Result.success(Unit)
    }

    suspend fun closeAllConnections(): Result<Unit> {
        val result = honkRuntime.closeAllConnections()
        if (result.isSuccess) refreshConnections()
        return result.map { }
    }

    private fun refreshRuntimeSummary(running: Boolean) {
        mutableState.update { current ->
            current.copy(
                serviceRunning = running,
                network = current.network.copy(proxyConnected = running),
            )
        }
    }

    private suspend fun collectResourceStats(
        intervalMillis: Long,
        recordHistory: Boolean,
    ) = coroutineScope {
        launch { collectProcessStats(intervalMillis, recordHistory) }
        launch { collectMemoryStats(maxOf(intervalMillis, MemoryMonitoringIntervalMillis)) }
    }

    private fun resetProcessBaselines() {
        previousProcessSnapshot = null
        previousProcessSource = null
        previousSupervisorSnapshot = null
        previousAppSnapshot = null
        previousAppKeys = emptyList()
        previousAppTicksFromProcStat = null
        lastProcessSampleElapsedMillis = 0L
    }

    private suspend fun collectProcessStats(
        intervalMillis: Long,
        recordHistory: Boolean,
    ) {
        resetProcessBaselines()
        try {
            while (currentCoroutineContext().isActive) {
                val nowElapsed = SystemClock.elapsedRealtime()
                val maxSampleGapMillis = maxOf(intervalMillis * 4L, 10_000L)
                if (lastProcessSampleElapsedMillis > 0L && nowElapsed - lastProcessSampleElapsedMillis > maxSampleGapMillis) {
                    resetProcessBaselines()
                }
                lastProcessSampleElapsedMillis = nowElapsed
                val appState = stateStore.state.value
                val bundle = processStatsSource.read(appState)
                val appBaselineFresh = previousAppSnapshot == null
                val appUsage = computeAppUsage(bundle.app)
                val supervisorReading = bundle.supervisor
                val supervisorBaselineFresh = previousSupervisorSnapshot == null
                val sameSupervisorProcess = previousSupervisorSnapshot != null && supervisorReading != null &&
                    previousSupervisorSnapshot?.pid == supervisorReading.snapshot.pid &&
                    previousSupervisorSnapshot?.startTimeTicks == supervisorReading.snapshot.startTimeTicks
                val supervisorCpuPercent = supervisorReading?.let { current ->
                    calculateProcessCpuPercent(
                        previous = previousSupervisorSnapshot,
                        current = current.snapshot,
                        uptimeMillis = current.uptimeMillis,
                    )
                }
                if (supervisorReading != null) {
                    previousSupervisorSnapshot = supervisorReading.snapshot
                } else if (bundle.supervisorPid == null) {
                    previousSupervisorSnapshot = null
                }

                if (!appState.proxyRunning) {
                    previousProcessSnapshot = null
                    previousProcessSource = null
                    mutableState.update { current ->
                        val previousSupervisorUsage = current.resource.processes
                            .firstOrNull { it.kind == ProcessKind.Supervisor }
                        val supervisorPidUnchanged = bundle.supervisorPid != null &&
                            previousSupervisorUsage?.pids == listOf(bundle.supervisorPid)
                        val supervisorUsage = resolveSupervisorUsage(
                            previousSupervisorUsage = previousSupervisorUsage,
                            supervisorReading = supervisorReading,
                            supervisorCpuPercent = supervisorCpuPercent,
                            sameSupervisorProcess = sameSupervisorProcess,
                            supervisorPidUnchanged = supervisorPidUnchanged,
                        )
                        current.copy(
                            resource = current.resource.copy(
                                cpuPercent = null,
                                source = null,
                                uptimeMillis = null,
                                uptimeMeasuredAtElapsedMillis = 0L,
                                processId = null,
                                processes = listOf(ProcessUsage(ProcessKind.Core), supervisorUsage, appUsage),
                            ),
                        )
                    }
                    val needsFastSample = (supervisorBaselineFresh && supervisorReading != null) ||
                        (appBaselineFresh && bundle.app != null)
                    val nextDelayMillis = if (needsFastSample) {
                        minOf(intervalMillis, InitialCpuSampleGapMillis)
                    } else {
                        intervalMillis
                    }
                    delay(nextDelayMillis.milliseconds)
                    continue
                }

                val reading = bundle.core
                val baseline = previousProcessSnapshot.takeIf {
                    previousProcessSource == reading?.source
                }
                val sameProcess = baseline != null && reading != null &&
                    baseline.pid == reading.snapshot.pid &&
                    baseline.startTimeTicks == reading.snapshot.startTimeTicks
                val cpuPercent = reading?.let { current ->
                    calculateProcessCpuPercent(
                        previous = baseline,
                        current = current.snapshot,
                        uptimeMillis = current.uptimeMillis,
                    )
                }
                if (reading != null) {
                    previousProcessSnapshot = reading.snapshot
                    previousProcessSource = reading.source
                }
                val timestampMillis = System.currentTimeMillis()
                mutableState.update { current ->
                    val latestAppState = stateStore.state.value
                    val previousCoreUsage = current.resource.processes.firstOrNull { it.kind == ProcessKind.Core }
                    val previousSupervisorUsage = current.resource.processes.firstOrNull { it.kind == ProcessKind.Supervisor }
                    val supervisorPidUnchanged = bundle.supervisorPid != null &&
                        previousSupervisorUsage?.pids == listOf(bundle.supervisorPid)
                    val supervisorUsage = resolveSupervisorUsage(
                        previousSupervisorUsage = previousSupervisorUsage,
                        supervisorReading = supervisorReading,
                        supervisorCpuPercent = supervisorCpuPercent,
                        sameSupervisorProcess = sameSupervisorProcess,
                        supervisorPidUnchanged = supervisorPidUnchanged,
                    )
                    if (!latestAppState.proxyRunning) {
                        return@update current.copy(
                            resource = current.resource.copy(
                                processes = listOf(ProcessUsage(ProcessKind.Core), supervisorUsage, appUsage),
                            ),
                        )
                    }
                    val fallbackResource = current.resource
                    val resolvedCpuPercent = when {
                        cpuPercent != null -> cpuPercent
                        reading == null || sameProcess -> fallbackResource.cpuPercent
                        else -> null
                    }
                    val coreMemoryBytes = reading?.memoryBytes
                        ?: previousCoreUsage?.takeIf { reading != null && it.pids == listOf(reading.snapshot.pid) }?.memoryBytes
                    val totalMemoryBytes = coreMemoryBytes?.let { coreMem ->
                        coreMem + (appUsage.memoryBytes ?: readSelfProcessRssBytes())
                    } ?: current.resource.memoryBytes
                    val sample = ProcessStatsSample(
                        timestampMillis = timestampMillis,
                        cpuPercent = resolvedCpuPercent,
                        memoryBytes = totalMemoryBytes,
                    )
                    val history = if (recordHistory) {
                        val previousSamples = current.resource.oneHourSamples.takeIf {
                            reading == null || current.resource.source == reading.source
                        }.orEmpty()
                        appendProcessStatsSample(previousSamples, sample)
                    } else {
                        null
                    }
                    val coreUsage = when {
                        reading != null -> ProcessUsage(
                            kind = ProcessKind.Core,
                            pids = listOf(reading.snapshot.pid),
                            cpuPercent = resolvedCpuPercent,
                            memoryBytes = coreMemoryBytes,
                        )
                        previousCoreUsage != null && previousCoreUsage.pids.isNotEmpty() ->
                            previousCoreUsage.copy(cpuPercent = resolvedCpuPercent)
                        else -> ProcessUsage(ProcessKind.Core)
                    }
                    current.copy(
                        resource = current.resource.copy(
                            cpuPercent = resolvedCpuPercent,
                            memoryBytes = totalMemoryBytes,
                            memoryLimitBytes = current.resource.memoryLimitBytes,
                            source = reading?.source ?: fallbackResource.source,
                            uptimeMillis = reading?.uptimeMillis ?: fallbackResource.uptimeMillis,
                            uptimeMeasuredAtElapsedMillis = if (reading?.uptimeMillis != null) {
                                SystemClock.elapsedRealtime()
                            } else {
                                fallbackResource.uptimeMeasuredAtElapsedMillis
                            },
                            processId = reading?.snapshot?.pid ?: fallbackResource.processId,
                            sampleIntervalMillis = intervalMillis,
                            fifteenMinuteSamples = history?.fifteenMinutes.orEmpty(),
                            oneHourSamples = history?.oneHour.orEmpty(),
                            processes = listOf(coreUsage, supervisorUsage, appUsage),
                        ),
                    )
                }
                val needsFastSample = (baseline == null && reading != null) ||
                    (supervisorBaselineFresh && supervisorReading != null) ||
                    (appBaselineFresh && bundle.app != null)
                val nextDelayMillis = if (needsFastSample) {
                    minOf(intervalMillis, InitialCpuSampleGapMillis)
                } else {
                    intervalMillis
                }
                delay(nextDelayMillis.milliseconds)
            }
        } finally {
            resetProcessBaselines()
        }
    }

    private fun resolveSupervisorUsage(
        previousSupervisorUsage: ProcessUsage?,
        supervisorReading: ProcessStatsReading?,
        supervisorCpuPercent: Double?,
        sameSupervisorProcess: Boolean,
        supervisorPidUnchanged: Boolean,
    ): ProcessUsage = when {
        supervisorReading != null -> ProcessUsage(
            kind = ProcessKind.Supervisor,
            pids = listOf(supervisorReading.snapshot.pid),
            cpuPercent = supervisorCpuPercent ?: previousSupervisorUsage?.takeIf { sameSupervisorProcess }?.cpuPercent,
            memoryBytes = supervisorReading.memoryBytes
                ?: previousSupervisorUsage?.takeIf { it.pids == listOf(supervisorReading.snapshot.pid) }?.memoryBytes,
        )
        supervisorPidUnchanged && previousSupervisorUsage != null -> previousSupervisorUsage
        else -> ProcessUsage(ProcessKind.Supervisor)
    }

    private fun computeAppUsage(app: AppProcessStatsReading?): ProcessUsage {
        if (app == null) {
            previousAppSnapshot = null
            previousAppKeys = emptyList()
            previousAppTicksFromProcStat = null
            return ProcessUsage(ProcessKind.App)
        }
        val sameAppSet = previousAppKeys == app.processKeys &&
            previousAppTicksFromProcStat == app.ticksFromProcStat
        val cpuPercent = calculateProcessCpuPercent(
            previous = previousAppSnapshot.takeIf { sameAppSet },
            current = app.snapshot,
            uptimeMillis = app.uptimeMillis,
        )
        previousAppSnapshot = app.snapshot
        previousAppKeys = app.processKeys
        previousAppTicksFromProcStat = app.ticksFromProcStat
        return ProcessUsage(
            kind = ProcessKind.App,
            pids = app.pids,
            cpuPercent = cpuPercent,
            memoryBytes = app.memoryBytes,
        )
    }

    private suspend fun collectMemoryStats(intervalMillis: Long) {
        while (currentCoroutineContext().isActive) {
            val appState = stateStore.state.value
            if (!appState.proxyRunning) {
                mutableState.update { current ->
                    current.copy(
                        resource = current.resource.copy(
                            memoryBytes = null,
                            memoryLimitBytes = null,
                        ),
                    )
                }
            } else {
                val mem = honkRuntime.currentClient()?.getMemory()?.getOrNull()
                    ?: honkRuntime.memoryMetrics.value
                val coreMemoryBytes = mem?.process?.rssBytesLong?.takeIf { it > 0L }
                    ?: honkRuntime.status.value.memoryBytes.takeIf { it > 0L }
                val memoryBytes = coreMemoryBytes?.let { it + readSelfProcessRssBytes() }
                val memoryLimitBytes = mem?.cgroup?.limitBytes?.toLongOrNull()?.takeIf { it > 0L }
                mutableState.update { current ->
                    if (!stateStore.state.value.proxyRunning) return@update current
                    current.copy(
                        resource = current.resource.copy(
                            memoryBytes = memoryBytes ?: current.resource.memoryBytes,
                            memoryLimitBytes = memoryLimitBytes ?: current.resource.memoryLimitBytes,
                        ),
                    )
                }
                if (mutableState.value.resource.memoryBytes == null) {
                    delay(minOf(intervalMillis, FastInitialRetryMillis).milliseconds)
                    continue
                }
            }
            delay(intervalMillis.milliseconds)
        }
    }

    private suspend fun collectTrafficStats(intervalMillis: Long) {
        try {
            while (currentCoroutineContext().isActive) {
                val appState = stateStore.state.value
                val status = honkRuntime.status.value
                if (appState.proxyRunning && status.coreRunning && status.apiReady) {
                    honkRuntime.refreshRuntime()
                }
                val traffic = honkRuntime.trafficStats.value
                val connected = appState.proxyRunning && status.coreRunning && traffic != null
                val now = System.currentTimeMillis()
                val today = localTrafficDay(now)
                if (!connected || traffic == null) {
                    trackedSessionPid = null
                    trackedSessionStartMillis = 0L
                    previousSessionUptimeSec = 0L
                    updateTrafficSummary(
                        ledger = trafficLedgerStore.snapshot(),
                        today = today,
                        runtimeTraffic = null,
                    )
                } else {
                    val sessionStart = resolveStableSessionStartMillis(status, now)
                    val upTotal = traffic.bytes.uploadLong
                    val downTotal = traffic.bytes.downloadLong
                    val upRate = traffic.rates?.uploadBytesPerSecondLong ?: 0L
                    val downRate = traffic.rates?.downloadBytesPerSecondLong ?: 0L
                    val ledger = if (sessionStart > 0L) {
                        trafficLedgerStore.update(
                            TrafficLedgerSample(
                                sessionId = "hurge:${status.corePid ?: 0}:$sessionStart",
                                serviceStartedAtMillis = sessionStart,
                                uploadTotalBytes = upTotal,
                                downloadTotalBytes = downTotal,
                                observedAtMillis = now,
                                localDay = localTrafficDay(now),
                                sourceId = "hurge",
                            ),
                        ).ledger
                    } else {
                        trafficLedgerStore.snapshot()
                    }
                    updateTrafficSummary(
                        ledger = ledger,
                        today = today,
                        runtimeTraffic = TrafficRuntimeSummary(
                            uploadBytesPerSecond = upRate,
                            downloadBytesPerSecond = downRate,
                            sessionUploadBytes = upTotal,
                            sessionDownloadBytes = downTotal,
                        ),
                    )
                }
                delay(intervalMillis.milliseconds)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                trafficLedgerStore.flush()
            }
        }
    }

    private fun resolveStableSessionStartMillis(status: AtpdRuntimeStatus, nowMillis: Long): Long {
        val pid = status.corePid
        val uptimeSec = status.uptimeSec
        if (pid == null || pid != trackedSessionPid || uptimeSec < previousSessionUptimeSec || trackedSessionStartMillis <= 0L) {
            trackedSessionPid = pid
            trackedSessionStartMillis = (nowMillis - uptimeSec.coerceAtLeast(0L) * 1_000L).coerceAtLeast(1L)
        }
        previousSessionUptimeSec = uptimeSec
        return trackedSessionStartMillis
    }

    private suspend fun collectConnections(
        intervalMillis: Long,
        includeDetails: Boolean,
    ) {
        while (currentCoroutineContext().isActive) {
            connectionDetailsCollected = includeDetails
            refreshConnections(includeDetails)
            val appState = stateStore.state.value
            val needsFastRetry = appState.proxyRunning && mutableState.value.connections.activeCount == null
            val nextDelay = if (needsFastRetry) minOf(intervalMillis, FastInitialRetryMillis) else intervalMillis
            delay(nextDelay.milliseconds)
        }
    }

    private suspend fun refreshConnections(includeDetails: Boolean = true) = connectionRefreshMutex.withLock {
        val appState = stateStore.state.value
        if (!appState.proxyRunning) {
            mutableState.update { current ->
                current.copy(
                    connections = MonitoringConnectionsSummary(status = ConnectionMonitorStatus.ServiceStopped),
                )
            }
            return@withLock
        }
        mutableState.update { current ->
            when {
                !includeDetails && current.connections.snapshot.updatedAtMillis > 0L -> {
                    current.copy(connections = current.connections.copy(snapshot = HurgeConnectionsState()))
                }

                includeDetails && current.connections.snapshot.updatedAtMillis == 0L -> {
                    current.copy(connections = current.connections.copy(status = ConnectionMonitorStatus.Loading, error = ""))
                }

                else -> current
            }
        }
        val result = honkRuntime.refreshConnections()
        result
            .onSuccess { list ->
                val rawSnapshot = list.toConnectionsState(System.currentTimeMillis())
                val snapshot = if (includeDetails && rawSnapshot.connections.any { it.uid == null }) {
                    val uidBySocket = resolveSocketUidTableCached(rawSnapshot.connections)
                    if (uidBySocket.isNotEmpty()) {
                        rawSnapshot.copy(
                            connections = rawSnapshot.connections.map { conn ->
                                if (conn.uid != null) {
                                    conn
                                } else {
                                    val port = extractPortOrNull(conn.sourceAddress)
                                    val resolvedUid = port?.let { uidBySocket[conn.network.lowercase(Locale.ROOT) to it] }
                                    if (resolvedUid != null) conn.copy(uid = resolvedUid) else conn
                                }
                            },
                        )
                    } else {
                        rawSnapshot
                    }
                } else {
                    rawSnapshot
                }
                val counts = snapshot.connections.connectionCounts()
                val proxyFlows = computeProxyCountryFlows(snapshot.connections)
                if (!includeDetails) {
                    mutableState.update { current ->
                        current.copy(
                            connections = MonitoringConnectionsSummary(
                                activeCount = counts.activeCount,
                                directCount = counts.directCount,
                                proxyCount = counts.proxyCount,
                                proxyFlows = proxyFlows,
                                status = ConnectionMonitorStatus.Available,
                            ),
                        )
                    }
                } else {
                    mutableState.update { current ->
                        val detailSnapshot = deriveConnectionRates(
                            previous = current.connections.snapshot.takeIf { it.updatedAtMillis > 0L },
                            current = snapshot,
                        )
                        current.copy(
                            connections = MonitoringConnectionsSummary(
                                activeCount = counts.activeCount,
                                directCount = counts.directCount,
                                proxyCount = counts.proxyCount,
                                proxyFlows = proxyFlows,
                                uploadBytesPerSecond = detailSnapshot.connections
                                    .sumKnownRates(HurgeConnection::uploadBytesPerSecond),
                                downloadBytesPerSecond = detailSnapshot.connections
                                    .sumKnownRates(HurgeConnection::downloadBytesPerSecond),
                                sessionUploadBytes = detailSnapshot.uploadTotalBytes,
                                sessionDownloadBytes = detailSnapshot.downloadTotalBytes,
                                snapshot = detailSnapshot,
                                status = ConnectionMonitorStatus.Available,
                            ),
                        )
                    }
                }
            }
            .onFailure { error ->
                if (error is CancellationException) throw error
                mutableState.update { current ->
                    current.copy(
                        connections = current.connections.copy(
                            snapshot = if (includeDetails) current.connections.snapshot else HurgeConnectionsState(),
                            status = ConnectionMonitorStatus.Error,
                            error = error.message.orEmpty(),
                            stale = includeDetails && current.connections.snapshot.updatedAtMillis > 0L,
                        ),
                    )
                }
            }
    }

    private fun updateTrafficSummary(
        ledger: features.monitoring.traffic.TrafficLedger,
        today: String,
        runtimeTraffic: TrafficRuntimeSummary?,
    ) {
        mutableState.update { current ->
            current.copy(
                traffic = current.traffic.copy(
                    uploadBytesPerSecond = runtimeTraffic?.uploadBytesPerSecond,
                    downloadBytesPerSecond = runtimeTraffic?.downloadBytesPerSecond,
                    sessionUploadBytes = runtimeTraffic?.sessionUploadBytes,
                    sessionDownloadBytes = runtimeTraffic?.sessionDownloadBytes,
                    today = ledger.totalForDay(today),
                    sevenDays = ledger.totalForLastDays(7, today),
                    thirtyDays = ledger.totalForLastDays(30, today),
                    dailyTotals = ledger.days,
                ),
            )
        }
    }

    private fun updateNetworkPageVisibility(visible: Boolean) {
        if (visible && !networkPageWasVisible) {
            networkPageWasVisible = true
            if (PublicNetworkProbeMemoryCache.shouldProbe(networkPageSessionId)) {
                refreshLocalNetworkSnapshot()
                startPublicNetworkProbe()
            }
        } else if (!visible && networkPageWasVisible) {
            networkPageWasVisible = false
            if (!publicProbeNetworkPageScoped) return
            publicProbeGeneration += 1L
            publicProbeJob?.cancel()
            publicProbeJob = null
            mutableState.update { current ->
                current.copy(
                    network = current.network.copy(
                        publicProbe = current.network.publicProbe.copy(refreshingFamilies = emptyList()),
                    ),
                )
            }
        }
    }

    private fun refreshLocalNetworkSnapshot() {
        val snapshot = networkMonitor.snapshot()
        mutableState.update { current ->
            current.copy(network = current.network.copy(local = snapshot))
        }
    }

    private fun startPublicNetworkProbe(family: AddressFamily? = null, networkPageScoped: Boolean = true) {
        publicProbeNetworkPageScoped = networkPageScoped
        publicProbeGeneration += 1L
        val generation = publicProbeGeneration
        publicProbeJob?.cancel()
        mutableState.update { current ->
            current.copy(
                network = current.network.copy(
                    publicProbe = current.network.publicProbe.copy(
                        refreshingFamilies = family?.let(::listOf) ?: AddressFamily.entries,
                    ),
                ),
            )
        }
        publicProbeJob = appScope.launch {
            try {
                if (generation != publicProbeGeneration) return@launch
                val batch = if (family == null) publicNetworkProbeClient.probe() else null
                val single = family?.let { selected -> publicNetworkProbeClient.probe(selected) }
                if (generation != publicProbeGeneration) return@launch
                mutableState.update { current ->
                    val next = current.copy(
                        network = current.network.copy(
                            publicProbe = if (family == null) {
                                applyPublicProbeAttempts(checkNotNull(batch))
                            } else {
                                applyPublicProbeAttempt(
                                    previous = current.network.publicProbe,
                                    family = family,
                                    batch = checkNotNull(single),
                                )
                            },
                        ),
                    )
                    PublicNetworkProbeMemoryCache.write(next.network.publicProbe)
                    persistExitLocation(next.network.publicProbe)
                    next
                }
            } catch (error: CancellationException) {
                throw error
            } finally {
                if (generation == publicProbeGeneration) {
                    lastPublicProbeCompletedAtMillis = System.currentTimeMillis()
                    mutableState.update { current ->
                        current.copy(
                            network = current.network.copy(
                                publicProbe = current.network.publicProbe.copy(refreshingFamilies = emptyList()),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun resolvePublicProbeProxy(): PublicProbeProxy? = null

    @Volatile
    private var cachedSocketUids: Map<Pair<String, Int>, Long> = emptyMap()

    @Volatile
    private var lastSocketUidReadAtElapsedMillis: Long = 0L

    private suspend fun resolveSocketUidTableCached(
        connections: List<HurgeConnection>,
    ): Map<Pair<String, Int>, Long> {
        val currentCache = cachedSocketUids
        val hasCacheMiss = connections.any { conn ->
            if (conn.uid != null) return@any false
            val port = extractPortOrNull(conn.sourceAddress) ?: return@any false
            (conn.network.lowercase(Locale.ROOT) to port) !in currentCache
        }
        if (!hasCacheMiss) return currentCache
        val nowElapsed = SystemClock.elapsedRealtime()
        if (currentCache.isNotEmpty() && nowElapsed - lastSocketUidReadAtElapsedMillis < SocketUidCacheThrottleMillis) {
            return currentCache
        }
        val fresh = readSocketUidTable()
        lastSocketUidReadAtElapsedMillis = nowElapsed
        if (fresh.isNotEmpty()) {
            cachedSocketUids = fresh
        }
        return cachedSocketUids
    }

    private suspend fun readSocketUidTable(): Map<Pair<String, Int>, Long> {
        val execResult = runCatching {
            rootAccess.exec(
                command = "echo __TCP__; cat /proc/net/tcp /proc/net/tcp6 2>/dev/null; echo __UDP__; cat /proc/net/udp /proc/net/udp6 2>/dev/null",
                options = ShellExecOptions(logFailure = false),
            )
        }.getOrNull() ?: return emptyMap()
        if (execResult.stdout.isBlank()) return emptyMap()
        return parseProcNetSocketUids(execResult.stdout)
    }

    private suspend fun computeProxyCountryFlows(
        connections: List<HurgeConnection>,
    ): List<HomeProxyCountryFlow> {
        if (connections.isEmpty()) {
            previousFlowConnBytes = emptyMap()
            previousFlowDirection.clear()
            return emptyList()
        }
        val geoTable = HomeGeoIpCountryIndex.peekCached()
            ?: runCatching { HomeGeoIpCountryIndex.load(appContext) }.getOrNull()

        class FlowAccumulator(
            val countryCode: String,
            var city: String?,
            var lat: Float?,
            var lon: Float?,
            var count: Int = 0,
            var deltaUp: Long = 0L,
            var deltaDown: Long = 0L,
            var totalUp: Long = 0L,
            var totalDown: Long = 0L,
        )

        val buckets = HashMap<String, FlowAccumulator>(12)
        val nextConnBytes = HashMap<String, Pair<Long, Long>>(connections.size)
        val pendingCityPrefixes = LinkedHashMap<String, String>(MaxFlowCityLookups)

        for (connection in connections) {
            val rawIp = connection.destinationIp
            val prefix24 = if (rawIp.isNotEmpty()) publicIpv4Prefix24OrNull(rawIp) else null
            val geoKey = prefix24 ?: flowGeoHostKeyOrNull(rawIp, connection.destinationAddress)
            val cachedCity = geoKey?.let { HomeFlowCityGeoCache.peek(it) }
            // Queue the lookup before the offline fallback so destinations it cannot place still get resolved.
            if (geoKey != null && cachedCity == null && pendingCityPrefixes.size < MaxFlowCityLookups) {
                if (HomeFlowCityGeoCache.shouldQuery(geoKey)) {
                    pendingCityPrefixes.putIfAbsent(geoKey, if (prefix24 != null) rawIp else geoKey)
                }
            }
            if (geoTable == null || connection.resolvedConnectionRoute() != ConnectionRouteKind.Proxy) continue
            val iso = cachedCity?.countryCode
                ?: geoTable.lookupConnectionDestination(rawIp, connection.destinationAddress)
                ?: continue
            val cityName = cachedCity?.city
            val lat = cachedCity?.latitude
            val lon = cachedCity?.longitude
            val bucketKey = when {
                !cityName.isNullOrBlank() -> "$iso:$cityName"
                lat != null && lon != null -> "$iso:${(lat * 2f).toInt()},${(lon * 2f).toInt()}"
                else -> iso
            }
            val prev = previousFlowConnBytes[connection.id]
            val dUp = if (prev != null) (connection.uploadBytes - prev.first).coerceAtLeast(0L) else 0L
            val dDown = if (prev != null) (connection.downloadBytes - prev.second).coerceAtLeast(0L) else 0L
            nextConnBytes[connection.id] = connection.uploadBytes to connection.downloadBytes

            val acc = buckets.getOrPut(bucketKey) {
                FlowAccumulator(countryCode = iso, city = cityName, lat = lat, lon = lon)
            }
            acc.count += 1
            acc.deltaUp += dUp
            acc.deltaDown += dDown
            acc.totalUp += connection.uploadBytes
            acc.totalDown += connection.downloadBytes
            if (acc.city == null && cityName != null) acc.city = cityName
            if (acc.lat == null && lat != null && lon != null) {
                acc.lat = lat
                acc.lon = lon
            }
        }
        previousFlowConnBytes = nextConnBytes

        if (pendingCityPrefixes.isNotEmpty() && !directSystemNetworkProbe) {
            scheduleFlowCityLookup(pendingCityPrefixes)
        }
        if (buckets.isEmpty()) return emptyList()

        val sorted = buckets.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, FlowAccumulator>> { it.value.count }
                    .thenByDescending { it.value.deltaUp + it.value.deltaDown }
                    .thenBy { it.key },
            )
            .take(MaxHomeProxyCountryFlows)
        val maxCount = sorted.first().value.count.coerceAtLeast(1).toFloat()
        val flows = sorted.map { (key, acc) ->
            val outboundDominant = when {
                acc.deltaUp > 0L || acc.deltaDown > 0L -> acc.deltaUp >= acc.deltaDown
                else -> previousFlowDirection[key] ?: (acc.totalUp >= acc.totalDown)
            }
            previousFlowDirection[key] = outboundDominant
            HomeProxyCountryFlow(
                countryCode = acc.countryCode,
                connectionCount = acc.count,
                weight = (acc.count / maxCount).coerceIn(0.35f, 1f),
                city = acc.city,
                latitude = acc.lat,
                longitude = acc.lon,
                outboundDominant = outboundDominant,
            )
        }
        previousFlowDirection.keys.retainAll(sorted.mapTo(HashSet<String>()) { it.key })
        return flows
    }

    private fun scheduleFlowCityLookup(pendingPrefixes: Map<String, String>) {
        val now = SystemClock.elapsedRealtime()
        if (flowCityLookupJob?.isActive == true) return
        if (now - lastFlowCityLookupElapsedMillis < FlowCityLookupCooldownMillis) return
        lastFlowCityLookupElapsedMillis = now
        val snapshot = HashMap(pendingPrefixes)
        flowCityLookupJob = appScope.launch {
            val proxy = resolvePublicProbeProxy()
            val updated = HomeFlowCityGeoCache.fetchBatch(snapshot, proxy, appContext)
            if (updated && stateStore.state.value.proxyRunning) {
                refreshConnections(includeDetails = connectionDetailsCollected)
            }
        }
    }
}

private data class TrafficRuntimeSummary(
    val uploadBytesPerSecond: Long,
    val downloadBytesPerSecond: Long,
    val sessionUploadBytes: Long,
    val sessionDownloadBytes: Long,
)

private fun HonkTrafficPoint.toSample(): HurgeTrafficSample = HurgeTrafficSample(
    up = uploadBytesPerSecondLong,
    down = downloadBytesPerSecondLong,
    timestampMillis = parseIsoEpochMillis(sampledAt) ?: System.currentTimeMillis(),
)

private fun HonkConnectionList.toConnectionsState(nowMillis: Long): HurgeConnectionsState {
    val all = (tcp.map { it.toMonitoringConnection("tcp") } + udp.map { it.toMonitoringConnection("udp") })
    val totalUp = all.fold(0L) { acc, conn -> acc + conn.uploadBytes.coerceAtLeast(0L) }
    val totalDown = all.fold(0L) { acc, conn -> acc + conn.downloadBytes.coerceAtLeast(0L) }
    return HurgeConnectionsState(
        uploadTotalBytes = totalUp,
        downloadTotalBytes = totalDown,
        connections = all,
        updatedAtMillis = parseIsoEpochMillis(observedAt) ?: nowMillis,
    )
}

private fun HonkConnection.toMonitoringConnection(networkName: String): HurgeConnection {
    val destination = domain?.takeIf { it.isNotBlank() } ?: dst.orEmpty()
    val destinationIp = dst?.let(::extractHostWithoutPort).orEmpty()
    val outboundName = outbound.orEmpty()
    val effectiveChain = if (chain.isNotEmpty()) {
        chain
    } else {
        listOfNotNull(outboundName.takeIf(String::isNotBlank))
    }
    val isDirect = outboundName.equals("direct", ignoreCase = true) ||
        effectiveChain.lastOrNull().equals("direct", ignoreCase = true)
    return HurgeConnection(
        id = id,
        network = networkName,
        inboundType = ingress?.takeIf { it.isNotBlank() } ?: observedBy,
        sourceAddress = src.orEmpty(),
        destinationAddress = destination,
        destinationIp = destinationIp,
        process = pname.orEmpty(),
        processPath = processPath.orEmpty(),
        uid = uid,
        outbound = outboundName,
        outboundType = if (isDirect) "direct" else "proxy",
        chains = effectiveChain,
        rule = ruleExpression?.takeIf { it.isNotBlank() } ?: ruleId.orEmpty(),
        uploadBytes = uploadBytesLong,
        downloadBytes = downloadBytesLong,
        uploadBytesPerSecond = uploadBytesPerSecond?.toLongOrNull(),
        downloadBytesPerSecond = downloadBytesPerSecond?.toLongOrNull(),
        startedAtMillis = parseIsoEpochMillis(startedAt),
    )
}

private fun HonkDnsLogRecord.toDnsEvent(seq: Long): DnsEvent {
    val qname = question?.name.orEmpty().ifBlank { "." }
    val qtype = parseDnsQtype(question?.rtype)
    val mappedStatus = when (status.trim().lowercase(Locale.ROOT)) {
        "ok", "noerror", "answered", "cached" -> "answered"
        "timeout", "timed_out" -> "timeout"
        else -> if (status.isBlank()) "answered" else "failed"
    }
    val routeObj = route as? JsonObject
    val outboundTag = (routeObj?.get("outbound") as? JsonPrimitive)?.contentOrNull
        ?: (routeObj?.get("target") as? JsonPrimitive)?.contentOrNull
    val normalizedRoute = when {
        outboundTag.equals("direct", ignoreCase = true) -> "direct"
        !outboundTag.isNullOrBlank() -> "proxy"
        else -> null
    }
    val parsedAnswers = answers.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val data = (obj["data"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["value"] as? JsonPrimitive)?.contentOrNull
            ?: return@mapNotNull null
        DnsAnswer(
            name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: qname,
            type = parseDnsQtype((obj["type"] as? JsonPrimitive)?.contentOrNull ?: question?.rtype),
            data = data,
        )
    }
    return DnsEvent(
        seq = seq,
        time = parseIsoEpochMillis(observedAt) ?: System.currentTimeMillis(),
        delay = elapsedMs,
        qname = qname,
        qtype = qtype,
        status = mappedStatus,
        rcode = if (mappedStatus == "answered") 0 else 2,
        answers = parsedAnswers,
        answerSource = if (cached) "cache" else null,
        upstream = upstream,
        uid = null,
        route = normalizedRoute,
        outboundTag = outboundTag,
    )
}

private fun parseDnsQtype(raw: String?): Int = when (raw?.trim()?.uppercase(Locale.ROOT)) {
    "A" -> 1
    "NS" -> 2
    "CNAME" -> 5
    "SOA" -> 6
    "PTR" -> 12
    "MX" -> 15
    "TXT" -> 16
    "AAAA" -> 28
    "SRV" -> 33
    "NAPTR" -> 35
    "DS" -> 43
    "RRSIG" -> 46
    "DNSKEY" -> 48
    "SVCB" -> 64
    "HTTPS" -> 65
    "ANY" -> 255
    "CAA" -> 257
    else -> raw?.toIntOrNull() ?: 1
}

private fun parseIsoEpochMillis(raw: String?): Long? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
}

private fun extractHostWithoutPort(endpoint: String): String {
    val trimmed = endpoint.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith('[')) {
        val close = trimmed.indexOf(']')
        if (close > 1) return trimmed.substring(1, close)
    }
    val colon = trimmed.lastIndexOf(':')
    return if (colon > 0 && trimmed.indexOf(':') == colon) {
        trimmed.substring(0, colon)
    } else {
        trimmed
    }
}

internal fun extractPortOrNull(endpoint: String): Int? {
    val trimmed = endpoint.trim()
    if (trimmed.isEmpty()) return null
    val portText = if (trimmed.startsWith('[')) {
        val close = trimmed.indexOf(']')
        if (close <= 1 || close + 1 >= trimmed.length || trimmed[close + 1] != ':') return null
        trimmed.substring(close + 2)
    } else {
        val colon = trimmed.lastIndexOf(':')
        if (colon <= 0 || trimmed.indexOf(':') != colon) return null
        trimmed.substring(colon + 1)
    }
    return portText.toIntOrNull()?.takeIf { it in 1..65535 }
}

internal fun parseProcNetSocketUids(output: String): Map<Pair<String, Int>, Long> {
    val result = HashMap<Pair<String, Int>, Long>(64)
    var currentProto: String? = null
    for (rawLine in output.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        when (line) {
            "__TCP__" -> {
                currentProto = "tcp"
                continue
            }
            "__UDP__" -> {
                currentProto = "udp"
                continue
            }
        }
        val proto = currentProto ?: continue
        val parts = line.split(ProcNetWhitespaceRegex)
        if (parts.size < 8 || !parts[0].endsWith(':')) continue
        val localAddr = parts[1]
        val colonIdx = localAddr.lastIndexOf(':')
        if (colonIdx <= 0 || colonIdx + 1 >= localAddr.length) continue
        val port = localAddr.substring(colonIdx + 1).toIntOrNull(16) ?: continue
        if (port !in 1..65535) continue
        val uid = parts[7].toLongOrNull() ?: continue
        if (uid < 0L) continue
        val key = proto to port
        if (uid > 0L || key !in result) {
            result[key] = uid
        }
    }
    return result
}

private val ProcNetWhitespaceRegex = Regex("\\s+")

private fun List<HurgeConnection>.sumKnownRates(selector: (HurgeConnection) -> Long?): Long? {
    val rates = mapNotNull(selector)
    if (rates.isEmpty()) return null
    return rates.fold(0L) { total, rate ->
        if (Long.MAX_VALUE - total < rate.coerceAtLeast(0L)) Long.MAX_VALUE else total + rate.coerceAtLeast(0L)
    }
}

private const val HomePublicProbeMinIntervalMillis = 5L * 60L * 1_000L
private const val MemoryMonitoringIntervalMillis = 3_000L
private const val DnsPollIntervalMillis = 1_000L
private const val MaxSeenDnsIds = 1_000
private const val InitialCpuSampleGapMillis = 250L
private const val FastInitialRetryMillis = 300L
private const val HomeExitLocationPrefsName = "home_exit_location_cache"
private const val PrefExitCountryCode = "country_code"
private const val PrefExitCity = "city"
private const val PrefExitLatitude = "latitude_bits"
private const val PrefExitLongitude = "longitude_bits"
private const val MaxHomeProxyCountryFlows = 8
private const val MaxFlowCityLookups = 24
private const val FlowCityLookupCooldownMillis = 4_000L
private const val SocketUidCacheThrottleMillis = 800L
private const val LogTag = "MonitoringRepository"
