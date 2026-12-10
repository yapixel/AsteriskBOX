// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Typed errors returned by [HonkNativeApiClient].
 *
 * Security invariant: bearer secrets are never stored in or formatted into any [HonkApiError]
 * message or [toString] representation.
 */
sealed class HonkApiError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class Unauthorized(
        val statusCode: Int,
        val apiCode: String? = null,
        val apiMessage: String? = null,
        val requestId: String? = null,
    ) : HonkApiError(
        buildErrorMessage("Authentication failed", statusCode, apiCode, apiMessage),
    )

    class ServiceUnavailable(
        val statusCode: Int = 503,
        val apiCode: String? = null,
        val apiMessage: String? = null,
        val retryAfterSeconds: Int? = null,
        val requestId: String? = null,
    ) : HonkApiError(
        buildErrorMessage("Service unavailable", statusCode, apiCode, apiMessage),
    )

    class HttpError(
        val statusCode: Int,
        val apiCode: String? = null,
        val apiMessage: String? = null,
        val requestId: String? = null,
    ) : HonkApiError(
        buildErrorMessage("HTTP request failed", statusCode, apiCode, apiMessage),
    )

    class ResponseTooLarge(
        val limitBytes: Long,
    ) : HonkApiError("Response body exceeded $limitBytes bytes limit")

    class NetworkError(
        val detail: String,
        cause: Throwable? = null,
    ) : HonkApiError("Network error: $detail", cause)

    class DecodingError(
        val detail: String,
        cause: Throwable? = null,
    ) : HonkApiError("Response decoding error: $detail", cause)

    companion object {
        private fun buildErrorMessage(
            prefix: String,
            statusCode: Int,
            apiCode: String?,
            apiMessage: String?,
        ): String = buildString {
            append(prefix)
            append(" (HTTP ")
            append(statusCode)
            append(')')
            if (!apiCode.isNullOrBlank()) {
                append(" [")
                append(apiCode)
                append(']')
            }
            if (!apiMessage.isNullOrBlank()) {
                append(": ")
                append(apiMessage)
            }
        }
    }
}

@Serializable
data class HonkApiErrorEnvelope(
    val error: HonkApiErrorBody? = null,
    @SerialName("request_id")
    val requestId: String? = null,
)

@Serializable
data class HonkApiErrorBody(
    val code: String? = null,
    val message: String? = null,
    val details: JsonElement? = null,
)

@Serializable
data class HonkVersionResponse(
    val api: HonkApiInfo,
    val engine: HonkEngineInfo,
    val build: HonkBuildInfo? = null,
)

@Serializable
data class HonkApiInfo(
    val name: String,
    val major: Int,
    val status: String,
)

@Serializable
data class HonkEngineInfo(
    val name: String,
    val version: String,
)

@Serializable
data class HonkBuildInfo(
    val revision: String? = null,
    val target: String? = null,
    @SerialName("built_at")
    val builtAt: String? = null,
)

@Serializable
data class HonkCapabilitiesResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    val profiles: List<String> = emptyList(),
    val limits: JsonObject? = null,
    val resources: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class HonkValidationSource(
    val id: String? = null,
    val path: String? = null,
    val content: String,
)

@Serializable
data class HonkConfigValidateRequest(
    val sources: List<HonkValidationSource>,
    val mode: String = "full",
)

@Serializable
data class HonkConfigValidationResponse(
    val valid: Boolean = false,
    val diagnostics: List<HonkConfigDiagnostic> = emptyList(),
)

@Serializable
data class HonkConfigDiagnostic(
    val level: String = "error",
    @SerialName("source_id")
    val sourceId: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val code: String? = null,
    val message: String = "",
)

@Serializable
data class HonkOperationAccepted(
    @SerialName("operation_id")
    val operationId: String,
    val kind: String,
    val status: String,
    val href: String,
)

@Serializable
data class HonkOperationStatus(
    val id: String = "",
    val status: String = "",
    val kind: String = "",
)

@Serializable
data class HonkNodeHealthSample(
    val transport: String = "",
    val state: String = "",
    @SerialName("latency_ms")
    val latencyMs: Double? = null,
    @SerialName("observed_at")
    val observedAt: String? = null,
    val error: String? = null,
)

@Serializable
data class HonkNodeSummary(
    val id: String,
    val name: String = "",
    val protocol: String = "",
    val health: List<HonkNodeHealthSample> = emptyList(),
)

@Serializable
data class HonkNodeListResponse(
    @SerialName("observed_at")
    val observedAt: String? = null,
    val nodes: List<HonkNodeSummary> = emptyList(),
)

data class HonkNodeDelay(
    val delayMs: Int,
    val updatedAtEpochSeconds: Long,
)

@Serializable
data class HonkRuntimeResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    @SerialName("instance_id")
    val instanceId: String = "",
    val lifecycle: HonkLifecycle,
    val generation: HonkGeneration,
    val datapath: HonkDatapathSummary,
    val traffic: HonkTrafficSummary,
    val process: HonkProcessSummary = HonkProcessSummary(),
    @SerialName("last_reload")
    val lastReload: JsonElement? = null,
    val degradations: List<HonkDegradation> = emptyList(),
)

@Serializable
data class HonkLifecycle(
    val state: String,
    @SerialName("started_at")
    val startedAt: String? = null,
    @SerialName("uptime_seconds")
    val uptimeSeconds: String? = null,
) {
    val uptimeSecondsLong: Long
        get() = uptimeSeconds?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkGeneration(
    @SerialName("active_id")
    val activeId: String = "",
    @SerialName("config_revision")
    val configRevision: String? = null,
    val state: String = "",
    @SerialName("activated_at")
    val activatedAt: String? = null,
)

@Serializable
data class HonkDatapathSummary(
    val kind: String = "",
    val state: String = "",
    val visibility: String = "",
    val ebpf: HonkEbpfSummary? = null,
)

@Serializable
data class HonkEbpfSummary(
    val backend: String = "",
    val programs: String = "",
    val hooks: String = "",
    val routing: HonkRoutingSummary? = null,
    val health: String = "",
    @SerialName("last_error")
    val lastError: String? = null,
    @SerialName("checked_at")
    val checkedAt: String = "",
)

@Serializable
data class HonkRoutingSummary(
    val state: String = "",
    @SerialName("generation_id")
    val generationId: String? = null,
    val epoch: String? = null,
)

@Serializable
data class HonkProcessSummary(
    val pid: Int? = null,
    @SerialName("cpu_percent")
    val cpuPercent: Double? = null,
)

@Serializable
data class HonkDegradation(
    val code: String = "",
    val message: String = "",
    val details: JsonElement? = null,
    val component: String = "",
    val since: String = "",
)

@Serializable
data class HonkTrafficSummary(
    val scope: String = "visible",
    @SerialName("observed_by")
    val observedBy: String = "userspace",
    @SerialName("counter_since")
    val counterSince: String? = null,
    @SerialName("sampled_at")
    val sampledAt: String? = null,
    val connections: HonkTrafficConnections = HonkTrafficConnections(),
    val bytes: HonkTrafficBytes = HonkTrafficBytes(),
    val rates: HonkTrafficRates? = null,
)

@Serializable
data class HonkTrafficConnections(
    val tcp: Long? = null,
    val udp: Long? = null,
    val total: Long? = null,
)

@Serializable
data class HonkTrafficBytes(
    val upload: String? = null,
    val download: String? = null,
) {
    val uploadLong: Long
        get() = upload?.toLongOrNull() ?: 0L

    val downloadLong: Long
        get() = download?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkTrafficRates(
    @SerialName("window_seconds")
    val windowSeconds: Double = 1.0,
    @SerialName("upload_bytes_per_second")
    val uploadBytesPerSecond: String? = null,
    @SerialName("download_bytes_per_second")
    val downloadBytesPerSecond: String? = null,
) {
    val uploadBytesPerSecondLong: Long
        get() = uploadBytesPerSecond?.toLongOrNull() ?: 0L

    val downloadBytesPerSecondLong: Long
        get() = downloadBytesPerSecond?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkMemoryResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    val process: HonkProcessMemory = HonkProcessMemory(),
    val cgroup: HonkCgroupMemory? = null,
    val kernel: HonkKernelMemory? = null,
)

@Serializable
data class HonkProcessMemory(
    @SerialName("rss_bytes")
    val rssBytes: String? = null,
) {
    val rssBytesLong: Long
        get() = rssBytes?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkCgroupMemory(
    val scope: String = "",
    @SerialName("current_bytes")
    val currentBytes: String? = null,
    @SerialName("limit_bytes")
    val limitBytes: String? = null,
    val events: HonkCgroupMemoryEvents? = null,
) {
    val currentBytesLong: Long
        get() = currentBytes?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkCgroupMemoryEvents(
    val high: String? = null,
    val oom: String? = null,
    @SerialName("oom_kill")
    val oomKill: String? = null,
)

@Serializable
data class HonkKernelMemory(
    @SerialName("ebpf_bytes")
    val ebpfBytes: String? = null,
    @SerialName("sampled_at")
    val sampledAt: String? = null,
) {
    val ebpfBytesLong: Long
        get() = ebpfBytes?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkTrafficHistoryResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    @SerialName("window_seconds")
    val windowSeconds: Long = 0L,
    @SerialName("sampled_every_seconds")
    val sampledEverySeconds: Int = 1,
    val samples: List<HonkTrafficPoint> = emptyList(),
)

@Serializable
data class HonkTrafficPoint(
    @SerialName("sampled_at")
    val sampledAt: String = "",
    @SerialName("upload_bytes_per_second")
    val uploadBytesPerSecond: String? = null,
    @SerialName("download_bytes_per_second")
    val downloadBytesPerSecond: String? = null,
    val connections: Long? = null,
) {
    val uploadBytesPerSecondLong: Long
        get() = uploadBytesPerSecond?.toLongOrNull() ?: 0L

    val downloadBytesPerSecondLong: Long
        get() = downloadBytesPerSecond?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkMemoryHistoryResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    @SerialName("window_seconds")
    val windowSeconds: Long = 0L,
    @SerialName("sampled_every_seconds")
    val sampledEverySeconds: Int = 1,
    val samples: List<HonkMemoryPoint> = emptyList(),
)

@Serializable
data class HonkMemoryPoint(
    @SerialName("sampled_at")
    val sampledAt: String = "",
    @SerialName("rss_bytes")
    val rssBytes: String? = null,
    @SerialName("cgroup_current_bytes")
    val cgroupCurrentBytes: String? = null,
    @SerialName("kernel_ebpf_bytes")
    val kernelEbpfBytes: String? = null,
) {
    val rssBytesLong: Long
        get() = rssBytes?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkRuntimeModeResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    val mode: String = "",
    @SerialName("mode_list")
    val modeList: List<String> = emptyList(),
)

@Serializable
data class HonkRuntimeModePutRequest(
    val mode: String,
)

@Serializable
data class HonkGroupMember(
    val id: String,
    val kind: String = "",
    val name: String = "",
)

@Serializable
data class HonkGroupDetail(
    val id: String,
    val name: String = "",
    val members: List<HonkGroupMember> = emptyList(),
)

@Serializable
data class HonkGroupSummary(
    val id: String,
    val name: String,
    val icon: String? = null,
    @SerialName("config_revision")
    val configRevision: String? = null,
    val policy: HonkGroupPolicy,
    @SerialName("member_count")
    val memberCount: Int = 0,
    val selection: HonkGroupSelectionSummary? = null,
    val members: List<HonkGroupMember> = emptyList(),
)

@Serializable
data class HonkGroupPolicy(
    val kind: String,
    val native: String,
)

@Serializable
data class HonkGroupSelectionSummary(
    @SerialName("tcp_member_id")
    val tcpMemberId: String? = null,
    @SerialName("udp_member_id")
    val udpMemberId: String? = null,
)

@Serializable
data class HonkGroupSelectionRequest(
    @SerialName("member_id")
    val memberId: String,
    val network: String = "both",
)

@Serializable
data class HonkGroupSelectionResponse(
    @SerialName("group_id")
    val groupId: String,
    @SerialName("member_id")
    val memberId: String,
    val network: String,
    val source: String = "",
    @SerialName("selection_revision")
    val selectionRevision: String = "",
    @SerialName("connections_interrupted")
    val connectionsInterrupted: Boolean = false,
)

@Serializable
data class HonkProbeTarget(
    val type: String,
    @SerialName("node_id")
    val nodeId: String? = null,
    @SerialName("group_id")
    val groupId: String? = null,
) {
    companion object {
        fun node(nodeId: String): HonkProbeTarget = HonkProbeTarget(type = "node", nodeId = nodeId)
        fun group(groupId: String): HonkProbeTarget = HonkProbeTarget(type = "group", groupId = groupId)
    }
}

@Serializable
data class HonkProbeRequest(
    val target: HonkProbeTarget,
    val kind: String = "http",
    val transport: List<String> = listOf("tcp"),
    @SerialName("ip_version")
    val ipVersion: String = "any",
    val warmth: String = "cold",
    val members: JsonElement? = null,
    @SerialName("timeout_ms")
    val timeoutMs: Long? = null,
)

@Serializable
data class HonkConnectionList(
    @SerialName("observed_at")
    val observedAt: String = "",
    @SerialName("instance_id")
    val instanceId: String = "",
    val visibility: String = "",
    val truncated: Boolean = false,
    val tcp: List<HonkConnection> = emptyList(),
    val udp: List<HonkConnection> = emptyList(),
    @SerialName("total_tcp")
    val totalTcp: Long = 0L,
    @SerialName("total_udp")
    val totalUdp: Long = 0L,
)

@Serializable
data class HonkConnection(
    val id: String,
    @SerialName("flow_id")
    val flowId: String? = null,
    val pname: String? = null,
    @SerialName("process_path")
    val processPath: String? = null,
    val uid: Long? = null,
    val state: String = "active",
    val src: String? = null,
    val dst: String? = null,
    val domain: String? = null,
    val outbound: String? = null,
    val chain: List<String> = emptyList(),
    @SerialName("chain_source")
    val chainSource: String = "unknown",
    @SerialName("rule_id")
    val ruleId: String? = null,
    @SerialName("rule_expression")
    val ruleExpression: String? = null,
    @SerialName("rule_source")
    val ruleSource: String? = null,
    val ingress: String? = null,
    @SerialName("domain_source")
    val domainSource: String? = null,
    @SerialName("started_at")
    val startedAt: String? = null,
    @SerialName("observed_by")
    val observedBy: String = "userspace",
    @SerialName("upload_bytes")
    val uploadBytes: String? = null,
    @SerialName("download_bytes")
    val downloadBytes: String? = null,
    @SerialName("upload_bytes_per_second")
    val uploadBytesPerSecond: String? = null,
    @SerialName("download_bytes_per_second")
    val downloadBytesPerSecond: String? = null,
) {
    val uploadBytesLong: Long
        get() = uploadBytes?.toLongOrNull() ?: 0L

    val downloadBytesLong: Long
        get() = downloadBytes?.toLongOrNull() ?: 0L
}

@Serializable
data class HonkBulkCloseResponse(
    val closed: Long = 0L,
    val skipped: Long = 0L,
)

@Serializable
data class HonkDnsLogResponse(
    @SerialName("observed_at")
    val observedAt: String = "",
    val total: Int = 0,
    @SerialName("next_cursor")
    val nextCursor: String? = null,
    val records: List<HonkDnsLogRecord> = emptyList(),
)

@Serializable
data class HonkDnsLogRecord(
    val id: String = "",
    @SerialName("observed_at")
    val observedAt: String = "",
    val src: String? = null,
    val question: HonkDnsQuestion? = null,
    val status: String = "",
    val cached: Boolean = false,
    val upstream: String? = null,
    val route: JsonElement? = null,
    @SerialName("elapsed_ms")
    val elapsedMs: Long = 0L,
    val answers: List<JsonElement> = emptyList(),
)

@Serializable
data class HonkDnsQuestion(
    val name: String = "",
    @SerialName("type")
    val rtype: String = "",
    @SerialName("class")
    val rclass: String? = null,
)

@Serializable
data class HonkDnsFlushResponse(
    val matched: Long = 0L,
    val deleted: Long = 0L,
)

@Serializable
data class HonkRouteTraceInput(
    val network: String = "tcp",
    val domain: String? = null,
    @SerialName("dst_ip")
    val dstIp: String? = null,
    @SerialName("dst_port")
    val dstPort: Int = 443,
    @SerialName("src_ip")
    val srcIp: String? = null,
    @SerialName("src_port")
    val srcPort: Int? = null,
    val pname: String? = null,
    val dscp: Int? = null,
)

@Serializable
data class HonkRouteTraceRequest(
    val input: HonkRouteTraceInput,
    val resolve: String = "none",
)

@Serializable
data class HonkRouteTraceResponse(
    val mode: String = "",
    @SerialName("instance_id")
    val instanceId: String = "",
    @SerialName("generation_id")
    val generationId: String = "",
    @SerialName("observed_at")
    val observedAt: String = "",
    val evaluations: List<HonkRouteEvaluation> = emptyList(),
    val dns: List<JsonElement> = emptyList(),
)

@Serializable
data class HonkRouteEvaluation(
    @SerialName("dst_ip")
    val dstIp: String? = null,
    val decision: String = "",
    val outbound: String? = null,
    @SerialName("missing_inputs")
    val missingInputs: List<String> = emptyList(),
    val rules: List<JsonElement> = emptyList(),
)

@Serializable
data class HonkDatapathDiagnostics(
    @SerialName("schema_version")
    val schemaVersion: Int = 0,
    @SerialName("observed_at")
    val observedAt: String = "",
    @SerialName("instance_id")
    val instanceId: String = "",
    val detail: String = "summary",
    val kind: String = "",
    val state: String = "",
    @SerialName("routing_generation_id")
    val routingGenerationId: String? = null,
    @SerialName("admission_enabled")
    val admissionEnabled: Boolean? = null,
    @SerialName("admission_pressure")
    val admissionPressure: Boolean? = null,
    @SerialName("retire_active")
    val retireActive: Boolean? = null,
    val flags: JsonObject? = null,
    val tc: JsonObject? = null,
    val policy: JsonObject? = null,
    val platform: JsonObject? = null,
    @SerialName("udp_trace")
    val udpTrace: JsonObject? = null,
    val janitor: JsonObject? = null,
    @SerialName("map_health")
    val mapHealth: JsonObject? = null,
    @SerialName("backend_selections")
    val backendSelections: List<JsonObject> = emptyList(),
    val degradations: List<HonkDegradation> = emptyList(),
    val counters: JsonObject? = null,
    val maps: List<JsonObject> = emptyList(),
    val programs: List<JsonObject>? = null,
    val errors: List<JsonObject> = emptyList(),
)

@Serializable
data class HonkTailscaleStatusResponse(
    val instances: List<JsonObject> = emptyList(),
)

data class HonkSseFrame(
    val event: String,
    val data: String,
    val id: String? = null,
)

@Serializable
data class HonkLogRecord(
    val ts: String = "",
    val level: String = "info",
    val target: String = "",
    val message: String = "",
    val fields: JsonObject? = null,
)
