// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings.sheets

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.LocalAppServices
import app.LocalAppStateStore
import engine.network.NetworkDefaults
import features.singbox.activeSingBoxNodeTag
import features.singbox.buildHurgeProxiesState
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ui.feedback.AndroidToastTipNotifier

/**
 * In-memory controller for the network quality popup. Runs HTTP latency, throughput,
 * and loaded responsiveness probes over the current datapath.
 */
internal class NetworkQualityTestController {

    var showSettings by mutableStateOf(false)

    var configUrl by mutableStateOf(NETWORK_QUALITY_DEFAULT_CONFIG_URL)
    var maxRuntimeSeconds by mutableIntStateOf(NETWORK_QUALITY_DEFAULT_MAX_RUNTIME_SECONDS)
    var serial by mutableStateOf(false)
    var http3 by mutableStateOf(false)

    var outboundTag by mutableStateOf("")

    var running by mutableStateOf(false)
    var errorDialog by mutableStateOf<String?>(null)
    val report = mutableStateOf(NetworkQualityReport())

    private var job: Job? = null
    private var cancelledFlag: AtomicBoolean? = null

    fun close() {
        showSettings = false
        cancel()
    }

    fun cancel() {
        cancelledFlag?.set(true)
        cancelledFlag = null
        job?.cancel()
        job = null
        running = false
    }

    fun start(
        snackbarMessage: String,
        tipNotifier: AndroidToastTipNotifier,
        scope: CoroutineScope,
    ) {
        if (running) return
        val cancelled = AtomicBoolean(false)
        cancelledFlag = cancelled
        running = true
        report.value = NetworkQualityReport()
        errorDialog = null
        val targetConfigUrl = configUrl.trim()
        val budgetMillis = maxRuntimeSeconds.coerceIn(3, 120) * 1000L
        val runSerial = serial
        job = scope.launch {
            try {
                executeMeasurement(
                    targetUrl = targetConfigUrl,
                    budgetMillis = budgetMillis,
                    runSerial = runSerial,
                    cancelled = cancelled,
                )
                if (!cancelled.get()) {
                    tipNotifier.show(snackbarMessage)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                errorDialog = error.message?.takeIf(String::isNotBlank) ?: error.toString()
            } finally {
                running = false
                if (cancelledFlag === cancelled) {
                    cancelledFlag = null
                }
            }
        }
    }

    private suspend fun executeMeasurement(
        targetUrl: String,
        budgetMillis: Long,
        runSerial: Boolean,
        cancelled: AtomicBoolean,
    ) = withContext(Dispatchers.IO) {
        val startedAtMs = System.currentTimeMillis()
        val endpoints = resolveEndpoints(targetUrl, cancelled)
        val idleLatencyMs = measureIdleLatencyMs(endpoints.smallDownloadUrl, cancelled)
        report.value = report.value.copy(
            idleLatencyMs = idleLatencyMs,
            elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L),
        )

        val remainingMs = (budgetMillis - (System.currentTimeMillis() - startedAtMs)).coerceAtLeast(3_000L)
        if (runSerial) {
            val halfBudgetMs = (remainingMs / 2L).coerceAtLeast(2_000L)
            val dl = measureDownloadStage(endpoints.largeDownloadUrl, endpoints.smallDownloadUrl, halfBudgetMs, cancelled)
            report.value = report.value.copy(
                downloadCapacityBitsPerSecond = dl.bitsPerSecond,
                downloadRpm = dl.rpm,
                elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L),
            )
            val ul = measureUploadStage(endpoints.uploadUrl, endpoints.smallDownloadUrl, halfBudgetMs, cancelled)
            report.value = report.value.copy(
                uploadCapacityBitsPerSecond = ul.bitsPerSecond,
                uploadRpm = ul.rpm,
                elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L),
            )
        } else {
            coroutineScope {
                val dlDeferred = async {
                    measureDownloadStage(endpoints.largeDownloadUrl, endpoints.smallDownloadUrl, remainingMs, cancelled)
                }
                val ulDeferred = async {
                    endpoints.uploadUrl?.let { uploadUrl ->
                        measureUploadStage(uploadUrl, endpoints.smallDownloadUrl, remainingMs, cancelled)
                    }
                }
                val dl = dlDeferred.await()
                val ul = ulDeferred.await()
                report.value = report.value.copy(
                    downloadCapacityBitsPerSecond = dl.bitsPerSecond,
                    downloadRpm = dl.rpm,
                    uploadCapacityBitsPerSecond = ul?.bitsPerSecond ?: 0L,
                    uploadRpm = ul?.rpm ?: 0,
                    elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L),
                )
            }
        }
    }

    private fun resolveEndpoints(targetUrl: String, cancelled: AtomicBoolean): QualityEndpoints {
        validateHttpUrl(targetUrl)
        val body = runCatching { fetchSmallText(targetUrl, cancelled) }.getOrNull()
        val urlsObj = body?.let {
            runCatching {
                NqeJson.parseToJsonElement(it) as? JsonObject
            }.getOrNull()?.get("urls")?.let { el -> runCatching { el.jsonObject }.getOrNull() }
        }
        val small = urlsObj?.get("small_https_download_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val large = urlsObj?.get("large_https_download_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val upload = urlsObj?.get("https_upload_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (small != null && large != null) {
            return QualityEndpoints(small, large, upload)
        }
        return QualityEndpoints(smallDownloadUrl = targetUrl, largeDownloadUrl = targetUrl, uploadUrl = null)
    }

    private fun measureIdleLatencyMs(url: String, cancelled: AtomicBoolean): Int {
        val samples = mutableListOf<Long>()
        repeat(3) {
            if (cancelled.get()) return@repeat
            val t0 = System.nanoTime()
            probeSingleRequest(url, method = "GET")
            val rttMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            samples += rttMs
        }
        return if (samples.isEmpty()) 0 else samples.sorted()[samples.size / 2].toInt()
    }

    private suspend fun measureDownloadStage(
        largeUrl: String,
        smallUrl: String,
        durationMs: Long,
        cancelled: AtomicBoolean,
    ): StageMetrics = coroutineScope {
        val started = System.nanoTime()
        val deadline = System.currentTimeMillis() + durationMs
        val dlJob = async(Dispatchers.IO) {
            var totalBytes = 0L
            while (currentCoroutineContextIsActive(cancelled) && System.currentTimeMillis() < deadline) {
                totalBytes += streamDownloadBytes(largeUrl, deadline, cancelled)
            }
            totalBytes
        }
        val rpmJob = async(Dispatchers.IO) {
            measureLoadedRpm(smallUrl, deadline, cancelled)
        }
        val totalBytes = dlJob.await()
        val rpm = rpmJob.await()
        val elapsedSec = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.1)
        StageMetrics(bitsPerSecond = ((totalBytes * 8.0) / elapsedSec).toLong(), rpm = rpm)
    }

    private suspend fun measureUploadStage(
        uploadUrl: String?,
        smallUrl: String,
        durationMs: Long,
        cancelled: AtomicBoolean,
    ): StageMetrics = coroutineScope {
        if (uploadUrl.isNullOrBlank()) return@coroutineScope StageMetrics(0L, 0)
        val started = System.nanoTime()
        val deadline = System.currentTimeMillis() + durationMs
        val ulJob = async(Dispatchers.IO) {
            var totalBytes = 0L
            while (currentCoroutineContextIsActive(cancelled) && System.currentTimeMillis() < deadline) {
                totalBytes += streamUploadBytes(uploadUrl, deadline, cancelled)
            }
            totalBytes
        }
        val rpmJob = async(Dispatchers.IO) {
            measureLoadedRpm(smallUrl, deadline, cancelled)
        }
        val totalBytes = ulJob.await()
        val rpm = rpmJob.await()
        val elapsedSec = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.1)
        StageMetrics(bitsPerSecond = ((totalBytes * 8.0) / elapsedSec).toLong(), rpm = rpm)
    }

    private fun measureLoadedRpm(smallUrl: String, deadlineMs: Long, cancelled: AtomicBoolean): Int {
        val started = System.currentTimeMillis()
        var completed = 0
        while (!cancelled.get() && System.currentTimeMillis() < deadlineMs && completed < 120) {
            val ok = runCatching { probeSingleRequest(smallUrl, method = "GET") }.isSuccess
            if (ok) completed += 1 else break
        }
        val elapsedMin = ((System.currentTimeMillis() - started) / 60_000.0).coerceAtLeast(1.0 / 60.0)
        return (completed / elapsedMin).toInt()
    }

    private fun probeSingleRequest(url: String, method: String) {
        val conn = openHttpConnection(url, method)
        try {
            val code = conn.responseCode
            if (code !in 200..399) {
                throw IllegalStateException("HTTP $code")
            }
            drainBounded(conn.inputStream, 256 * 1024)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchSmallText(url: String, cancelled: AtomicBoolean): String {
        val conn = openHttpConnection(url, "GET")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val bytes = conn.inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (!cancelled.get()) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > 512 * 1024) break
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
            return bytes.toString(StandardCharsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun streamDownloadBytes(url: String, deadlineMs: Long, cancelled: AtomicBoolean): Long {
        val conn = openHttpConnection(url, "GET")
        try {
            if (conn.responseCode !in 200..299) return 0L
            var total = 0L
            val buf = ByteArray(32 * 1024)
            conn.inputStream.use { stream ->
                while (!cancelled.get() && System.currentTimeMillis() < deadlineMs) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                }
            }
            return total
        } finally {
            conn.disconnect()
        }
    }

    private fun streamUploadBytes(url: String, deadlineMs: Long, cancelled: AtomicBoolean): Long {
        val payloadChunk = ByteArray(16 * 1024)
        val chunkCount = 32
        val conn = openHttpConnection(url, "POST").apply {
            doOutput = true
            setFixedLengthStreamingMode(payloadChunk.size * chunkCount)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            var written = 0L
            conn.outputStream.use { out ->
                repeat(chunkCount) {
                    if (cancelled.get() || System.currentTimeMillis() >= deadlineMs) return written
                    out.write(payloadChunk)
                    written += payloadChunk.size
                }
                out.flush()
            }
            if (conn.responseCode !in 200..399) return 0L
            return written
        } finally {
            conn.disconnect()
        }
    }

    private fun openHttpConnection(rawUrl: String, method: String): HttpURLConnection {
        val uri = validateHttpUrl(rawUrl)
        return (uri.toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 8_000
            useCaches = false
            setRequestProperty("User-Agent", NetworkDefaults.PROJECT_HTTP_USER_AGENT)
        }
    }

    private fun validateHttpUrl(rawUrl: String): URI {
        val uri = URI.create(rawUrl)
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") { "Only HTTP/HTTPS URLs are supported" }
        require(!uri.host.isNullOrBlank()) { "URL host is required" }
        return uri
    }

    private fun drainBounded(stream: InputStream?, maxBytes: Int) {
        if (stream == null) return
        val buf = ByteArray(8192)
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
            }
        }
    }

    private suspend fun currentCoroutineContextIsActive(cancelled: AtomicBoolean): Boolean =
        !cancelled.get() && kotlin.coroutines.coroutineContext.isActive

    fun reconcileOutboundTag(knownTags: Set<String>) {
        if (outboundTag.isNotEmpty() && outboundTag !in knownTags) {
            outboundTag = ""
        }
    }

    private data class QualityEndpoints(
        val smallDownloadUrl: String,
        val largeDownloadUrl: String,
        val uploadUrl: String?,
    )

    private data class StageMetrics(
        val bitsPerSecond: Long,
        val rpm: Int,
    )

    private companion object {
        val NqeJson = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

@Composable
internal fun rememberNetworkQualityTestController(): NetworkQualityTestController {
    val services = LocalAppServices.current
    val stateStore = LocalAppStateStore.current
    val appState by stateStore.state.collectAsState()
    val status by services.honkRuntime.status.collectAsState()
    val liveGroups by services.honkRuntime.groups.collectAsState()
    val activeTag = remember(appState, status.coreRunning, liveGroups) {
        if (status.coreRunning) {
            activeSingBoxNodeTag(buildHurgeProxiesState(appState, liveGroups))
        } else {
            null
        }
    }

    val controller = remember { NetworkQualityTestController() }
    LaunchedEffect(activeTag, appState.proxyRunning) {
        controller.reconcileOutboundTag(listOfNotNull(activeTag).toSet())
    }
    DisposableEffect(controller) {
        onDispose { controller.cancel() }
    }
    return controller
}
