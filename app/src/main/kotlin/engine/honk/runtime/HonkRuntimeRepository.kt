// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import engine.atpd.AtpdRuntimePaths
import engine.atpd.AtpdRuntimeStatus
import engine.atpd.AtpdSupervisorController
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates `atpd` supervisor status and `honk` Native API telemetry/control streams into
 * observable [StateFlow]s for Hurge UI and runtime consumers.
 */
class HonkRuntimeRepository(
    private val supervisor: AtpdSupervisorController = AtpdSupervisorController(),
    private val clientFactory: (host: String, port: Int, secret: String) -> HonkNativeApiClient =
        { host, port, secret -> HonkNativeApiClient(host = host, port = port, secret = secret) },
    initialClient: HonkNativeApiClient? = null,
    private val maxLogEntries: Int = DEFAULT_MAX_LOG_ENTRIES,
    private val streamRetryInitialMillis: Long = STREAM_RETRY_INITIAL_MILLIS,
) {
    private val activeClient = AtomicReference<HonkNativeApiClient?>(initialClient)
    private val streamingJob = AtomicReference<Job?>(null)

    private val _status = MutableStateFlow(AtpdRuntimeStatus())
    val status: StateFlow<AtpdRuntimeStatus> = _status.asStateFlow()

    private val _modeState = MutableStateFlow<HonkRuntimeModeResponse?>(null)
    val modeState: StateFlow<HonkRuntimeModeResponse?> = _modeState.asStateFlow()

    private val _trafficStats = MutableStateFlow<HonkTrafficSummary?>(null)
    val trafficStats: StateFlow<HonkTrafficSummary?> = _trafficStats.asStateFlow()

    private val _trafficHistory = MutableStateFlow<List<HonkTrafficPoint>>(emptyList())
    val trafficHistory: StateFlow<List<HonkTrafficPoint>> = _trafficHistory.asStateFlow()

    private val _memoryMetrics = MutableStateFlow<HonkMemoryResponse?>(null)
    val memoryMetrics: StateFlow<HonkMemoryResponse?> = _memoryMetrics.asStateFlow()

    private val _connections = MutableStateFlow<HonkConnectionList?>(null)
    val connections: StateFlow<HonkConnectionList?> = _connections.asStateFlow()

    private val _groups = MutableStateFlow<List<HonkGroupSummary>>(emptyList())
    val groups: StateFlow<List<HonkGroupSummary>> = _groups.asStateFlow()

    private val _vpnBypassActive = MutableStateFlow(false)
    val vpnBypassActive: StateFlow<Boolean> = _vpnBypassActive.asStateFlow()

    private val _datapathDiagnostics = MutableStateFlow<HonkDatapathDiagnostics?>(null)
    val datapathDiagnostics: StateFlow<HonkDatapathDiagnostics?> = _datapathDiagnostics.asStateFlow()

    private val _logs = MutableStateFlow<List<HonkLogRecord>>(emptyList())
    val logs: StateFlow<List<HonkLogRecord>> = _logs.asStateFlow()

    fun configureApi(
        port: Int,
        secret: String,
        host: String = HonkNativeApiClient.DEFAULT_HOST,
    ) {
        activeClient.set(clientFactory(host, port, secret))
    }

    fun currentClient(): HonkNativeApiClient? = activeClient.get()

    suspend fun refreshStatus(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<AtpdRuntimeStatus> {
        val result = supervisor.queryStatus(configPath)
        result.onSuccess { runtimeStatus ->
            _status.value = runtimeStatus
            _vpnBypassActive.value = runtimeStatus.vpnActive
            if (!runtimeStatus.coreRunning) {
                clearLiveTelemetry()
            } else if (runtimeStatus.apiReady && activeClient.get() != null) {
                refreshRuntime()
                refreshMode()
                refreshGroups()
            }
        }
        return result
    }

    suspend fun refreshRuntime(): Result<HonkRuntimeResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getRuntime()
        result.onSuccess { runtime ->
            _trafficStats.value = runtime.traffic
            client.getMemory().onSuccess { _memoryMetrics.value = it }
            client.getTrafficHistory().onSuccess { _trafficHistory.value = it.samples }
        }
        return result
    }

    suspend fun refreshMode(): Result<HonkRuntimeModeResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getMode()
        result.onSuccess { _modeState.value = it }
        return result
    }

    suspend fun setMode(mode: String): Result<HonkRuntimeModeResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.setMode(mode)
        result.onSuccess { updated ->
            _modeState.value = updated
            _status.update { current ->
                current.copy(
                    currentMode = updated.mode,
                    modeList = updated.modeList.ifEmpty { current.modeList },
                )
            }
        }
        return result
    }

    suspend fun refreshGroups(): Result<List<HonkGroupSummary>> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getGroups()
        result.onSuccess { _groups.value = it }
        return result
    }

    suspend fun selectGroupNode(
        groupId: String,
        node: String,
        network: String = "both",
    ): Result<HonkGroupSelectionResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.selectGroupNode(groupId = groupId, node = node, network = network)
        result.onSuccess { refreshGroups() }
        return result
    }

    suspend fun probeDelay(request: HonkProbeRequest): Result<HonkOperationAccepted> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        return client.probeDelay(request)
    }

    suspend fun refreshConnections(): Result<HonkConnectionList> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getConnections()
        result.onSuccess { _connections.value = it }
        return result
    }

    suspend fun closeConnection(id: String): Result<Unit> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.closeConnection(id)
        result.onSuccess { refreshConnections() }
        return result
    }

    suspend fun closeAllConnections(): Result<HonkBulkCloseResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.closeAllConnections()
        result.onSuccess { refreshConnections() }
        return result
    }

    suspend fun refreshDatapathDiagnostics(detail: String = "summary"): Result<HonkDatapathDiagnostics> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getDatapathDiagnostics(detail = detail)
        result.onSuccess { _datapathDiagnostics.value = it }
        return result
    }

    /**
     * Streams events, connections and logs until [stopStreaming]. Each stream reconnects with backoff
     * to whatever client is current, so streams survive core restarts and API reconfiguration.
     */
    fun startStreaming(scope: CoroutineScope) {
        val job = scope.launch {
            launch {
                collectWithReconnect({ client -> client.streamEvents() }) { frame ->
                    when (frame.event) {
                        "runtime.updated" -> {
                            refreshRuntime()
                            refreshMode()
                        }

                        "generation.changed" -> {
                            refreshRuntime()
                            refreshMode()
                            refreshGroups()
                            refreshDatapathDiagnostics()
                        }
                    }
                }
            }
            launch {
                collectWithReconnect({ client -> client.streamConnections() }) { snapshot ->
                    _connections.value = snapshot
                }
            }
            launch {
                collectWithReconnect({ client -> client.streamLogs() }) { record ->
                    appendLog(record)
                }
            }
        }
        streamingJob.getAndSet(job)?.cancel()
    }

    private suspend fun <T> collectWithReconnect(
        open: (HonkNativeApiClient) -> Flow<T>,
        onItem: suspend (T) -> Unit,
    ) {
        var backoffMillis = streamRetryInitialMillis
        while (true) {
            val client = activeClient.get()
            if (client != null) {
                runCatching {
                    open(client).collect { item ->
                        backoffMillis = streamRetryInitialMillis
                        onItem(item)
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
            delay(backoffMillis)
            backoffMillis = (backoffMillis * 2).coerceAtMost(STREAM_RETRY_MAX_MILLIS)
        }
    }

    fun stopStreaming() {
        streamingJob.getAndSet(null)?.cancel()
    }

    fun clearLiveTelemetry() {
        _modeState.value = null
        _trafficStats.value = null
        _trafficHistory.value = emptyList()
        _memoryMetrics.value = null
        _connections.value = null
        _groups.value = emptyList()
        _datapathDiagnostics.value = null
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    private fun appendLog(record: HonkLogRecord) {
        _logs.update { existing ->
            val combined = existing + record
            if (combined.size > maxLogEntries) {
                combined.subList(combined.size - maxLogEntries, combined.size)
            } else {
                combined
            }
        }
    }

    private fun requireClient(): Result<HonkNativeApiClient> {
        val client = activeClient.get()
        return if (client != null) {
            Result.success(client)
        } else {
            Result.failure(
                HonkApiError.ServiceUnavailable(
                    apiCode = "client_not_configured",
                    apiMessage = "Honk Native API client is not configured",
                ),
            )
        }
    }

    companion object {
        const val DEFAULT_MAX_LOG_ENTRIES = 512
        const val STREAM_RETRY_INITIAL_MILLIS = 500L
        const val STREAM_RETRY_MAX_MILLIS = 30_000L
    }
}
