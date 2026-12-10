// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * HTTP/SSE client for the `honk` Native Observation & Control API (`/api/v1`).
 *
 * Security invariants:
 * - Strictly restricted to loopback hosts (`127.0.0.1`, `::1`, `[::1]`, `localhost`).
 * - Always attaches `Authorization: Bearer <secret>` on REST and SSE requests when a secret is set.
 * - Never exposes the bearer secret in errors, logs, or [toString].
 * - Enforces a bounded maximum response size ([maxResponseBytes], default 4 MiB) on REST reads.
 */
class HonkNativeApiClient(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    private val secret: String = "",
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxResponseBytes: Long = MAX_RESPONSE_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val normalizedHost: String

    init {
        val trimmed = host.trim()
        require(trimmed in ALLOWED_LOOPBACK_HOSTS) {
            "HonkNativeApiClient only permits loopback hosts, got: $trimmed"
        }
        require(port in 1..65535) {
            "HonkNativeApiClient port out of range: $port"
        }
        require(maxResponseBytes > 0L) {
            "maxResponseBytes must be positive"
        }
        normalizedHost = if (trimmed == "::1") "[::1]" else trimmed
    }

    private val baseUrl: String = "http://$normalizedHost:$port"

    suspend fun getVersion(): Result<HonkVersionResponse> =
        executeJson("GET", "/api/v1/version", serializer = HonkVersionResponse.serializer())

    suspend fun getCapabilities(): Result<HonkCapabilitiesResponse> =
        executeJson("GET", "/api/v1/capabilities", serializer = HonkCapabilitiesResponse.serializer())

    suspend fun validateConfig(
        daeText: String,
        mode: String = "full",
        sourceId: String = "config.dae",
    ): Result<HonkConfigValidationResponse> {
        val payload = HonkConfigValidateRequest(
            sources = listOf(HonkValidationSource(id = sourceId, content = daeText)),
            mode = mode,
        )
        return executeJson(
            method = "POST",
            path = "/api/v1/config/validate",
            requestBody = requestJson.encodeToString(HonkConfigValidateRequest.serializer(), payload),
            serializer = HonkConfigValidationResponse.serializer(),
        )
    }

    suspend fun reloadConfig(): Result<HonkOperationAccepted> =
        executeJson(
            method = "POST",
            path = "/api/v1/operations/reload",
            requestBody = null,
            serializer = HonkOperationAccepted.serializer(),
        )

    suspend fun getRuntime(detail: String = "summary"): Result<HonkRuntimeResponse> =
        executeJson(
            method = "GET",
            path = appendQuery("/api/v1/runtime", listOf("detail" to detail)),
            serializer = HonkRuntimeResponse.serializer(),
        )

    suspend fun getMemory(): Result<HonkMemoryResponse> =
        executeJson("GET", "/api/v1/runtime/memory", serializer = HonkMemoryResponse.serializer())

    suspend fun getTrafficHistory(
        windowSeconds: Int? = null,
        maxPoints: Int? = null,
    ): Result<HonkTrafficHistoryResponse> =
        executeJson(
            method = "GET",
            path = appendQuery(
                "/api/v1/runtime/traffic/history",
                buildList {
                    windowSeconds?.let { add("window_seconds" to it.toString()) }
                    maxPoints?.let { add("max_points" to it.toString()) }
                },
            ),
            serializer = HonkTrafficHistoryResponse.serializer(),
        )

    suspend fun getMemoryHistory(
        windowSeconds: Int? = null,
        maxPoints: Int? = null,
    ): Result<HonkMemoryHistoryResponse> =
        executeJson(
            method = "GET",
            path = appendQuery(
                "/api/v1/runtime/memory/history",
                buildList {
                    windowSeconds?.let { add("window_seconds" to it.toString()) }
                    maxPoints?.let { add("max_points" to it.toString()) }
                },
            ),
            serializer = HonkMemoryHistoryResponse.serializer(),
        )

    suspend fun getMode(): Result<HonkRuntimeModeResponse> =
        executeJson(
            method = "GET",
            path = "/api/v1/x-honk/runtime/mode",
            serializer = HonkRuntimeModeResponse.serializer(),
        )

    suspend fun setMode(mode: String): Result<HonkRuntimeModeResponse> {
        val body = requestJson.encodeToString(
            HonkRuntimeModePutRequest.serializer(),
            HonkRuntimeModePutRequest(mode = mode),
        )
        return executeJson(
            method = "PUT",
            path = "/api/v1/x-honk/runtime/mode",
            requestBody = body,
            serializer = HonkRuntimeModeResponse.serializer(),
        )
    }

    suspend fun getGroups(): Result<List<HonkGroupSummary>> =
        executeJson(
            method = "GET",
            path = "/api/v1/groups",
            serializer = ListSerializer(HonkGroupSummary.serializer()),
        )

    suspend fun getGroupDetail(groupId: String): Result<HonkGroupDetail> {
        val encodedId = encodePathSegment(groupId)
        return executeJson(
            method = "GET",
            path = "/api/v1/groups/$encodedId",
            serializer = HonkGroupDetail.serializer(),
        )
    }

    suspend fun getNodes(): Result<HonkNodeListResponse> =
        executeJson(
            method = "GET",
            path = "/api/v1/nodes",
            serializer = HonkNodeListResponse.serializer(),
        )

    suspend fun getOperation(operationId: String): Result<HonkOperationStatus> {
        val encodedId = encodePathSegment(operationId)
        return executeJson(
            method = "GET",
            path = "/api/v1/operations/$encodedId",
            serializer = HonkOperationStatus.serializer(),
        )
    }

    suspend fun selectGroupNode(
        groupId: String,
        node: String,
        network: String = "both",
    ): Result<HonkGroupSelectionResponse> {
        val encodedId = encodePathSegment(groupId)
        val body = requestJson.encodeToString(
            HonkGroupSelectionRequest.serializer(),
            HonkGroupSelectionRequest(memberId = node, network = network),
        )
        return executeJson(
            method = "PUT",
            path = "/api/v1/groups/$encodedId/selection",
            requestBody = body,
            serializer = HonkGroupSelectionResponse.serializer(),
        )
    }

    suspend fun probeDelay(request: HonkProbeRequest): Result<HonkOperationAccepted> {
        val body = requestJson.encodeToString(HonkProbeRequest.serializer(), request)
        return executeJson(
            method = "POST",
            path = "/api/v1/probes",
            requestBody = body,
            serializer = HonkOperationAccepted.serializer(),
        )
    }

    suspend fun probeDelay(
        targets: List<HonkProbeTarget>,
        kind: String = "http",
        transport: List<String> = listOf("tcp"),
        ipVersion: String = "any",
        warmth: String = "cold",
        timeoutMs: Long? = null,
    ): Result<List<HonkOperationAccepted>> {
        val accepted = ArrayList<HonkOperationAccepted>(targets.size)
        for (target in targets) {
            val result = probeDelay(
                HonkProbeRequest(
                    target = target,
                    kind = kind,
                    transport = transport,
                    ipVersion = ipVersion,
                    warmth = warmth,
                    timeoutMs = timeoutMs,
                ),
            )
            if (result.isFailure) {
                return Result.failure(result.exceptionOrNull()!!)
            }
            accepted.add(result.getOrThrow())
        }
        return Result.success(accepted)
    }

    suspend fun getConnections(
        type: String = "all",
        detail: String = "full",
        limit: Int? = null,
    ): Result<HonkConnectionList> =
        executeJson(
            method = "GET",
            path = appendQuery(
                "/api/v1/connections",
                buildList {
                    add("type" to type)
                    add("detail" to detail)
                    limit?.let { add("limit" to it.toString()) }
                },
            ),
            serializer = HonkConnectionList.serializer(),
        )

    suspend fun closeConnection(id: String): Result<Unit> {
        val encodedId = encodePathSegment(id)
        return executeNoContent("DELETE", "/api/v1/connections/$encodedId")
    }

    suspend fun closeAllConnections(): Result<HonkBulkCloseResponse> =
        executeJson(
            method = "DELETE",
            path = "/api/v1/connections?all=true",
            serializer = HonkBulkCloseResponse.serializer(),
        )

    suspend fun getDnsLog(
        limit: Int? = null,
        name: String? = null,
        cursor: String? = null,
    ): Result<HonkDnsLogResponse> =
        executeJson(
            method = "GET",
            path = appendQuery(
                "/api/v1/dns/log",
                buildList {
                    limit?.let { add("limit" to it.toString()) }
                    name?.takeIf { it.isNotBlank() }?.let { add("name" to it) }
                    cursor?.takeIf { it.isNotBlank() }?.let { add("cursor" to it) }
                },
            ),
            serializer = HonkDnsLogResponse.serializer(),
        )

    suspend fun flushDnsCache(): Result<HonkDnsFlushResponse> =
        executeJson(
            method = "POST",
            path = "/api/v1/dns/cache/flush",
            requestBody = null,
            serializer = HonkDnsFlushResponse.serializer(),
        )

    suspend fun traceRoute(
        input: HonkRouteTraceInput,
        resolve: String = "none",
    ): Result<HonkRouteTraceResponse> {
        val body = requestJson.encodeToString(
            HonkRouteTraceRequest.serializer(),
            HonkRouteTraceRequest(input = input, resolve = resolve),
        )
        return executeJson(
            method = "POST",
            path = "/api/v1/routing/trace",
            requestBody = body,
            serializer = HonkRouteTraceResponse.serializer(),
        )
    }

    suspend fun getDatapathDiagnostics(detail: String = "summary"): Result<HonkDatapathDiagnostics> =
        executeJson(
            method = "GET",
            path = appendQuery("/api/v1/x-honk/datapath/diagnostics", listOf("detail" to detail)),
            serializer = HonkDatapathDiagnostics.serializer(),
        )

    suspend fun getTailscaleStatus(): Result<HonkTailscaleStatusResponse> =
        executeJson(
            method = "GET",
            path = "/api/v1/x-honk/tailscale/status",
            serializer = HonkTailscaleStatusResponse.serializer(),
        )

    suspend fun setTailscaleExitNode(
        instanceName: String,
        exitNode: String?,
    ): Result<kotlinx.serialization.json.JsonObject> {
        val encodedName = encodePathSegment(instanceName)
        val body = kotlinx.serialization.json.buildJsonObject {
            put(
                "exit_node",
                exitNode?.takeIf { it.isNotBlank() }?.let { kotlinx.serialization.json.JsonPrimitive(it) }
                    ?: kotlinx.serialization.json.JsonNull,
            )
        }.toString()
        return executeJson(
            method = "PUT",
            path = "/api/v1/x-honk/tailscale/$encodedName/exit-node",
            requestBody = body,
            serializer = kotlinx.serialization.json.JsonObject.serializer(),
        )
    }

    suspend fun updateGeodata(): Result<HonkOperationAccepted> =
        executeJson(
            method = "POST",
            path = "/api/v1/geodata/update",
            requestBody = null,
            serializer = HonkOperationAccepted.serializer(),
        )

    fun streamEvents(
        kinds: List<String> = emptyList(),
        lastEventId: String? = null,
    ): Flow<HonkSseFrame> {
        val path = appendQuery(
            "/api/v1/events",
            buildList {
                if (kinds.isNotEmpty()) {
                    add("kinds" to kinds.joinToString(","))
                }
            },
        )
        return streamSse(path = path, lastEventId = lastEventId)
    }

    fun streamConnections(
        type: String = "all",
        detail: String = "full",
        intervalMs: Long? = null,
    ): Flow<HonkConnectionList> {
        val path = appendQuery(
            "/api/v1/connections/stream",
            buildList {
                add("type" to type)
                add("detail" to detail)
                intervalMs?.let { add("interval_ms" to it.toString()) }
            },
        )
        return streamSse(path = path).mapNotNull { frame ->
            if (frame.event == "connections.snapshot") {
                runCatching {
                    responseJson.decodeFromString(HonkConnectionList.serializer(), frame.data)
                }.getOrNull()
            } else {
                null
            }
        }
    }

    fun streamLogs(
        level: String? = null,
        target: String? = null,
        lastEventId: String? = null,
    ): Flow<HonkLogRecord> {
        val path = appendQuery(
            "/api/v1/logs",
            buildList {
                level?.takeIf { it.isNotBlank() }?.let { add("level" to it) }
                target?.takeIf { it.isNotBlank() }?.let { add("target" to it) }
            },
        )
        return streamSse(path = path, lastEventId = lastEventId).mapNotNull { frame ->
            if (frame.event == "log") {
                runCatching {
                    responseJson.decodeFromString(HonkLogRecord.serializer(), frame.data)
                }.getOrNull()
            } else {
                null
            }
        }
    }

    override fun toString(): String = "HonkNativeApiClient(host=$normalizedHost, port=$port)"

    private fun streamSse(
        path: String,
        lastEventId: String? = null,
    ): Flow<HonkSseFrame> = flow {
        val connection = openConnection(
            method = "GET",
            path = path,
            accept = "text/event-stream",
            readTimeout = SSE_READ_POLL_TIMEOUT_MS,
        )
        connection.setRequestProperty("Cache-Control", "no-cache")
        if (!lastEventId.isNullOrBlank()) {
            connection.setRequestProperty("Last-Event-ID", lastEventId)
        }
        coroutineScope {
            // Blocking reads ignore cancellation, so a sibling disconnects the socket to unblock them.
            val watchdog = launch {
                try {
                    awaitCancellation()
                } finally {
                    runCatching { connection.disconnect() }
                }
            }
            try {
                val status = connection.responseCode
                if (status !in 200..299) {
                    throw buildHttpError(status, connection)
                }
                val input = connection.inputStream
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    var eventName = "message"
                    var eventId: String? = null
                    val dataBuffer = StringBuilder()

                    while (currentCoroutineContext().isActive) {
                        val line = try {
                            reader.readLine()
                        } catch (_: SocketTimeoutException) {
                            continue
                        } ?: break
                        if (line.isEmpty()) {
                            if (dataBuffer.isNotEmpty()) {
                                emit(
                                    HonkSseFrame(
                                        event = eventName,
                                        data = dataBuffer.toString(),
                                        id = eventId,
                                    ),
                                )
                                dataBuffer.setLength(0)
                            }
                            eventName = "message"
                            eventId = null
                            continue
                        }
                        if (line.startsWith(":")) {
                            continue
                        }
                        val colonIndex = line.indexOf(':')
                        val field: String
                        val value: String
                        if (colonIndex == -1) {
                            field = line
                            value = ""
                        } else {
                            field = line.substring(0, colonIndex)
                            val rawValue = line.substring(colonIndex + 1)
                            value = if (rawValue.startsWith(" ")) rawValue.substring(1) else rawValue
                        }
                        when (field) {
                            "event" -> eventName = value.ifEmpty { "message" }
                            "id" -> eventId = value
                            "data" -> {
                                if (dataBuffer.isNotEmpty()) {
                                    dataBuffer.append('\n')
                                }
                                if (dataBuffer.length + value.length > MAX_SSE_EVENT_CHARS) {
                                    throw HonkApiError.ResponseTooLarge(MAX_SSE_EVENT_CHARS.toLong())
                                }
                                dataBuffer.append(value)
                            }
                        }
                    }
                    if (dataBuffer.isNotEmpty()) {
                        emit(
                            HonkSseFrame(
                                event = eventName,
                                data = dataBuffer.toString(),
                                id = eventId,
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HonkApiError) {
                throw e
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("SSE stream cancelled", e)
                }
                throw HonkApiError.NetworkError(sanitize(e.message ?: "SSE stream I/O failure"), e)
            } finally {
                watchdog.cancel()
                connection.disconnect()
            }
        }
    }.flowOn(ioDispatcher)

    private suspend fun <T> executeJson(
        method: String,
        path: String,
        requestBody: String? = null,
        serializer: KSerializer<T>,
    ): Result<T> = withContext(ioDispatcher) {
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(
                method = method,
                path = path,
                accept = "application/json",
                readTimeout = readTimeoutMs,
            )
            if (requestBody != null) {
                val bytes = requestBody.toByteArray(StandardCharsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { out ->
                    out.write(bytes)
                }
            } else if (method == "POST" || method == "PUT") {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(0)
                connection.outputStream.use { }
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                return@withContext Result.failure(buildHttpError(status, connection))
            }
            val bodyBytes = readBoundedBytes(connection.inputStream, maxResponseBytes)
            val bodyText = bodyBytes.toString(StandardCharsets.UTF_8)
            val decoded = responseJson.decodeFromString(serializer, bodyText)
            Result.success(decoded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HonkApiError) {
            Result.failure(e)
        } catch (e: SerializationException) {
            Result.failure(HonkApiError.DecodingError(sanitize(e.message ?: "Malformed JSON"), e))
        } catch (e: IOException) {
            Result.failure(HonkApiError.NetworkError(sanitize(e.message ?: "I/O failure"), e))
        } finally {
            connection?.disconnect()
        }
    }

    private suspend fun executeNoContent(
        method: String,
        path: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(
                method = method,
                path = path,
                accept = "application/json",
                readTimeout = readTimeoutMs,
            )
            val status = connection.responseCode
            if (status !in 200..299) {
                return@withContext Result.failure(buildHttpError(status, connection))
            }
            connection.inputStream?.use { readBoundedBytes(it, maxResponseBytes) }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HonkApiError) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(HonkApiError.NetworkError(sanitize(e.message ?: "I/O failure"), e))
        } finally {
            connection?.disconnect()
        }
    }

    private fun openConnection(
        method: String,
        path: String,
        accept: String,
        readTimeout: Int,
    ): HttpURLConnection {
        val url = URI.create("$baseUrl$path").toURL()
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeout
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", accept)
        if (secret.isNotEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer $secret")
        }
        return connection
    }

    private fun buildHttpError(status: Int, connection: HttpURLConnection): HonkApiError {
        val rawBody = runCatching {
            connection.errorStream?.use { stream ->
                readBoundedBytes(stream, ERROR_BODY_MAX_BYTES).toString(StandardCharsets.UTF_8)
            }
        }.getOrNull()

        val envelope = rawBody?.takeIf { it.isNotBlank() }?.let { text ->
            runCatching {
                responseJson.decodeFromString(HonkApiErrorEnvelope.serializer(), text)
            }.getOrNull()
        }

        val apiCode = envelope?.error?.code?.let(::sanitize)
        val apiMessage = envelope?.error?.message?.let(::sanitize)
        val requestId = envelope?.requestId?.let(::sanitize)

        return when (status) {
            401, 403 -> HonkApiError.Unauthorized(
                statusCode = status,
                apiCode = apiCode,
                apiMessage = apiMessage,
                requestId = requestId,
            )

            503 -> HonkApiError.ServiceUnavailable(
                statusCode = status,
                apiCode = apiCode,
                apiMessage = apiMessage,
                retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull(),
                requestId = requestId,
            )

            else -> HonkApiError.HttpError(
                statusCode = status,
                apiCode = apiCode,
                apiMessage = apiMessage,
                requestId = requestId,
            )
        }
    }

    private fun readBoundedBytes(stream: InputStream, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > limit) {
                throw HonkApiError.ResponseTooLarge(limit)
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun sanitize(text: String): String {
        if (secret.isEmpty()) return text
        return text.replace(secret, "[REDACTED]")
    }

    private fun appendQuery(path: String, params: List<Pair<String, String>>): String {
        if (params.isEmpty()) return path
        val query = params.joinToString("&") { (key, value) ->
            "${encodeQueryComponent(key)}=${encodeQueryComponent(value)}"
        }
        return "$path?$query"
    }

    private fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun encodeQueryComponent(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 9080
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_READ_TIMEOUT_MS = 10_000
        private const val SSE_READ_POLL_TIMEOUT_MS = 1_000
        const val MAX_RESPONSE_BYTES: Long = 4L * 1024L * 1024L
        private const val ERROR_BODY_MAX_BYTES: Long = 64L * 1024L
        private const val MAX_SSE_EVENT_CHARS: Int = 2 * 1024 * 1024

        private val ALLOWED_LOOPBACK_HOSTS = setOf("127.0.0.1", "::1", "[::1]", "localhost")

        internal val responseJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        internal val requestJson = Json {
            encodeDefaults = true
            explicitNulls = false
        }
    }
}
