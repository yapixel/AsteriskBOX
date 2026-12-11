// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import engine.atpd.AtpdRuntimePaths
import engine.atpd.AtpdRuntimeStatus
import engine.atpd.AtpdSupervisorController
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    private val _nodeDelays = MutableStateFlow<Map<String, HonkNodeDelay>>(emptyMap())
    val nodeDelays: StateFlow<Map<String, HonkNodeDelay>> = _nodeDelays.asStateFlow()

    private val _vpnBypassActive = MutableStateFlow(false)
    val vpnBypassActive: StateFlow<Boolean> = _vpnBypassActive.asStateFlow()

    private val _datapathDiagnostics = MutableStateFlow<HonkDatapathDiagnostics?>(null)
    val datapathDiagnostics: StateFlow<HonkDatapathDiagnostics?> = _datapathDiagnostics.asStateFlow()

    private val _tailscaleStatus = MutableStateFlow<HonkTailscaleStatusResponse?>(null)
    val tailscaleStatus: StateFlow<HonkTailscaleStatusResponse?> = _tailscaleStatus.asStateFlow()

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
            applyStatus(runtimeStatus)
        }
        return result
    }

    suspend fun applyStatus(runtimeStatus: AtpdRuntimeStatus) {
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
        val cachedById = _groups.value.associateBy { it.id }
        val enriched = result.map { summaries ->
            coroutineScope {
                summaries.map { summary ->
                    async {
                        if (summary.members.isNotEmpty() || summary.memberCount <= 0) {
                            summary
                        } else {
                            val cached = cachedById[summary.id]
                            if (
                                cached != null &&
                                cached.members.isNotEmpty() &&
                                cached.memberCount == summary.memberCount &&
                                cached.configRevision == summary.configRevision
                            ) {
                                summary.copy(members = cached.members)
                            } else {
                                val members = client.getGroupDetail(summary.id).getOrNull()?.members.orEmpty()
                                if (members.isNotEmpty()) summary.copy(members = members) else summary
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        enriched.onSuccess {
            _groups.value = it
        }
        return enriched
    }

    suspend fun refreshNodes(): Result<HonkNodeListResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getNodes()
        result.onSuccess { response ->
            val fallbackEpochSeconds = parseEpochSeconds(response.observedAt)
                ?: (System.currentTimeMillis() / 1_000L)
            val delays = LinkedHashMap<String, HonkNodeDelay>(response.nodes.size * 2)
            for (node in response.nodes) {
                val delay = extractNodeDelay(node, fallbackEpochSeconds) ?: continue
                if (node.id.isNotBlank()) {
                    delays[node.id] = delay
                }
                if (node.name.isNotBlank()) {
                    delays.putIfAbsent(node.name, delay)
                }
            }
            _nodeDelays.value = delays
        }
        return result
    }

    suspend fun selectGroupNode(
        groupId: String,
        node: String,
        network: String = "both",
    ): Result<HonkGroupSelectionResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val resolvedMemberId = resolveMemberId(groupId = groupId, candidate = node)
        val result = client.selectGroupNode(groupId = groupId, node = resolvedMemberId, network = network)
        result.onSuccess { response ->
            val selectedId = response.memberId.ifBlank { resolvedMemberId }
            val normalizedNetwork = response.network.ifBlank { network }.trim().lowercase(Locale.ROOT)
            val targetGroupId = response.groupId.ifBlank { groupId }
            var patched = false
            _groups.update { current ->
                current.map { group ->
                    if (group.id == targetGroupId || group.id == groupId || group.name == groupId) {
                        patched = true
                        val existing = group.selection
                        group.copy(
                            selection = HonkGroupSelectionSummary(
                                tcpMemberId = if (normalizedNetwork != "udp") selectedId else existing?.tcpMemberId,
                                udpMemberId = if (normalizedNetwork != "tcp") selectedId else existing?.udpMemberId,
                            ),
                        )
                    } else {
                        group
                    }
                }
            }
            if (!patched) {
                refreshGroups()
            }
        }
        return result
    }

    private fun resolveMemberId(groupId: String, candidate: String): String {
        val group = _groups.value.firstOrNull { it.id == groupId || it.name == groupId }
            ?: return candidate
        val members = group.members
        if (members.isEmpty()) return candidate
        if (members.any { it.id == candidate }) return candidate
        members.firstOrNull { it.name == candidate }?.let { return it.id }
        val trimmed = candidate.trim()
        members.firstOrNull { it.name.trim() == trimmed }?.let { return it.id }
        return candidate
    }

    private fun resolveNodeId(candidate: String): String {
        val members = _groups.value.asSequence().flatMap { it.members.asSequence() }
        if (members.any { it.id == candidate }) return candidate
        members.firstOrNull { it.name == candidate }?.let { return it.id }
        val trimmed = candidate.trim()
        members.firstOrNull { it.name.trim() == trimmed }?.let { return it.id }
        return candidate
    }

    private fun resolveGroupId(candidate: String): String {
        val groups = _groups.value
        if (groups.any { it.id == candidate }) return candidate
        groups.firstOrNull { it.name == candidate }?.let { return it.id }
        val trimmed = candidate.trim()
        groups.firstOrNull { it.name.trim() == trimmed }?.let { return it.id }
        return candidate
    }

    suspend fun probeDelay(request: HonkProbeRequest): Result<HonkOperationAccepted> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val resolvedTarget = when (request.target.type) {
            "node" -> request.target.nodeId?.let { nodeId ->
                request.target.copy(nodeId = resolveNodeId(nodeId))
            } ?: request.target

            "group" -> request.target.groupId?.let { groupId ->
                request.target.copy(groupId = resolveGroupId(groupId))
            } ?: request.target

            else -> request.target
        }
        val resolvedRequest = if (resolvedTarget == request.target) {
            request
        } else {
            request.copy(target = resolvedTarget)
        }
        val result = client.probeDelay(resolvedRequest)
        result.onSuccess { accepted ->
            if (accepted.operationId.isNotBlank()) {
                awaitOperationTerminal(client, accepted.operationId)
                refreshNodes()
            }
        }
        return result
    }

    suspend fun reloadConfigAndAwait(): Result<Unit> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val accepted = client.reloadConfig().getOrElse { return Result.failure(it) }
        if (accepted.operationId.isBlank()) {
            return Result.success(Unit)
        }
        repeat(PROBE_OPERATION_POLL_MAX_ATTEMPTS) {
            val op = client.getOperation(accepted.operationId).getOrElse {
                return Result.success(Unit)
            }
            val normalizedStatus = op.status.trim().lowercase(Locale.ROOT)
            if (normalizedStatus.isNotEmpty() && normalizedStatus !in NON_TERMINAL_OPERATION_STATUSES) {
                return if (normalizedStatus in FAILED_OPERATION_STATUSES) {
                    Result.failure(
                        IllegalStateException("honk config reload failed (status=${op.status})"),
                    )
                } else {
                    Result.success(Unit)
                }
            }
            delay(PROBE_OPERATION_POLL_INTERVAL_MILLIS)
        }
        return Result.failure(IllegalStateException("Timed out waiting for honk config reload"))
    }

    private suspend fun awaitOperationTerminal(
        client: HonkNativeApiClient,
        operationId: String,
    ) {
        repeat(PROBE_OPERATION_POLL_MAX_ATTEMPTS) {
            val op = client.getOperation(operationId).getOrElse { return }
            val normalizedStatus = op.status.trim().lowercase(Locale.ROOT)
            if (normalizedStatus.isNotEmpty() && normalizedStatus !in NON_TERMINAL_OPERATION_STATUSES) {
                return
            }
            delay(PROBE_OPERATION_POLL_INTERVAL_MILLIS)
        }
    }

    private fun extractNodeDelay(
        node: HonkNodeSummary,
        fallbackEpochSeconds: Long,
    ): HonkNodeDelay? {
        if (node.health.isEmpty()) return null
        val healthy = node.health
            .filter { sample ->
                sample.latencyMs != null &&
                    sample.error.isNullOrBlank() &&
                    !sample.state.equals("unhealthy", ignoreCase = true) &&
                    !sample.state.equals("error", ignoreCase = true) &&
                    !sample.state.equals("failed", ignoreCase = true)
            }
            .maxByOrNull { parseEpochSeconds(it.observedAt) ?: 0L }
        if (healthy != null) {
            val latency = healthy.latencyMs?.takeIf { it.isFinite() } ?: return null
            val delayMs = latency.roundToInt().coerceAtLeast(1)
            val updatedAt = parseEpochSeconds(healthy.observedAt) ?: fallbackEpochSeconds
            return HonkNodeDelay(delayMs = delayMs, updatedAtEpochSeconds = updatedAt)
        }
        val latestFailure = node.health
            .filter { sample ->
                !sample.error.isNullOrBlank() ||
                    sample.state.equals("unhealthy", ignoreCase = true) ||
                    sample.state.equals("error", ignoreCase = true) ||
                    sample.state.equals("failed", ignoreCase = true)
            }
            .maxByOrNull { parseEpochSeconds(it.observedAt) ?: 0L }
            ?: return null
        val updatedAt = parseEpochSeconds(latestFailure.observedAt) ?: fallbackEpochSeconds
        return HonkNodeDelay(delayMs = -1, updatedAtEpochSeconds = updatedAt)
    }

    private fun parseEpochSeconds(isoTimestamp: String?): Long? {
        val text = isoTimestamp?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(text).epochSecond }.getOrNull()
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

    suspend fun refreshTailscaleStatus(): Result<HonkTailscaleStatusResponse> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.getTailscaleStatus()
        result.onSuccess { _tailscaleStatus.value = it }
        return result
    }

    suspend fun setTailscaleExitNode(
        instanceName: String,
        exitNode: String?,
    ): Result<kotlinx.serialization.json.JsonObject> {
        val client = requireClient().getOrElse { return Result.failure(it) }
        val result = client.setTailscaleExitNode(instanceName, exitNode)
        result.onSuccess { refreshTailscaleStatus() }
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
        _nodeDelays.value = emptyMap()
        _datapathDiagnostics.value = null
        _tailscaleStatus.value = null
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
        private const val PROBE_OPERATION_POLL_INTERVAL_MILLIS = 350L
        private const val PROBE_OPERATION_POLL_MAX_ATTEMPTS = 25
        private val NON_TERMINAL_OPERATION_STATUSES = setOf("pending", "running", "queued")
        private val FAILED_OPERATION_STATUSES = setOf("failed", "error", "canceled", "cancelled")
    }
}
