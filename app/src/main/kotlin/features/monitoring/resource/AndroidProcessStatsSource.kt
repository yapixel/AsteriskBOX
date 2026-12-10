// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.resource

import android.os.Debug
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import app.AppState
import engine.honk.runtime.HonkRuntimeRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.ShellExecOptions
import utils.shellQuote

internal enum class ProcessStatsSourceKind {
    CoreProcess,
}

internal data class ProcessStatsReading(
    val snapshot: ProcessTickSnapshot,
    val source: ProcessStatsSourceKind,
    val uptimeMillis: Long?,
    val memoryBytes: Long? = null,
)

internal class AndroidProcessStatsSource(
    private val rootAccess: AndroidRootShellGateway,
    private val honkRuntime: HonkRuntimeRepository,
) {
    suspend fun read(appState: AppState): ProcessStatsReading? = withContext(Dispatchers.IO) {
        if (!appState.proxyRunning) return@withContext null
        val status = honkRuntime.status.value
        val pid = status.corePid?.takeIf { it > 0 } ?: return@withContext null
        val command = $$"""
            pid=$${pid.toString().shellQuote()}
            [ -r "/proc/$pid/stat" ] || exit 4
            IFS= read -r cpu_line < /proc/stat || exit 5
            printf '%s\n' "$cpu_line"
            cat "/proc/$pid/stat"
        """.trimIndent()
        val result = runCatching {
            rootAccess.exec(command, ShellExecOptions(logFailure = false))
        }.getOrNull() ?: return@withContext null
        if (result.errno != 0) return@withContext null
        val lines = result.stdout.lineSequence().filter(String::isNotBlank).toList()
        if (lines.size < 2) return@withContext null
        buildReading(
            aggregateStat = lines.first(),
            processStat = lines.drop(1).joinToString("\n"),
            statusUptimeSec = status.uptimeSec,
            source = ProcessStatsSourceKind.CoreProcess,
        )
    }

    private fun buildReading(
        aggregateStat: String,
        processStat: String,
        statusUptimeSec: Long,
        source: ProcessStatsSourceKind,
    ): ProcessStatsReading? {
        val totalTicks = parseTotalCpuTicks(aggregateStat) ?: return null
        val process = parseProcessStat(processStat) ?: return null
        val processorCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val clockTicksPerSecond = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
            .getOrNull()
            ?.takeIf { ticks -> ticks > 0L }
        val snapshot = ProcessTickSnapshot(
            pid = process.pid,
            processTicks = process.processTicks,
            totalCpuTicks = totalTicks,
            processorCount = processorCount,
            startTimeTicks = process.startTimeTicks,
            ticksPerSecond = clockTicksPerSecond ?: 0L,
        )
        val uptimeMillis = clockTicksPerSecond
            ?.let { processUptimeMillis(process.startTimeTicks, it) }
            ?: statusUptimeSec.takeIf { it > 0L }?.let { it * 1_000L }
        val coreMemoryBytes = honkRuntime.status.value.memoryBytes.takeIf { it > 0L }
        val totalMemoryBytes = coreMemoryBytes?.let { it + readSelfProcessRssBytes() }
        return ProcessStatsReading(
            snapshot = snapshot,
            source = source,
            uptimeMillis = uptimeMillis,
            memoryBytes = totalMemoryBytes,
        )
    }

    private fun processUptimeMillis(startTimeTicks: Long, clockTicksPerSecond: Long): Long? {
        val startMillis = runCatching {
            Math.multiplyExact(startTimeTicks, 1_000L) / clockTicksPerSecond
        }.getOrNull() ?: return null
        return (SystemClock.elapsedRealtime() - startMillis).coerceAtLeast(0L)
    }
}

private const val SelfMemoryCacheTtlMillis = 3_000L
@Volatile
private var cachedSelfMemoryBytes: Long = 0L
@Volatile
private var cachedSelfMemoryAtElapsed: Long = 0L

internal fun readSelfProcessRssBytes(): Long {
    val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
    val cached = cachedSelfMemoryBytes
    if (cached > 0L && now > 0L && now - cachedSelfMemoryAtElapsed < SelfMemoryCacheTtlMillis) {
        return cached
    }
    val anonBytes = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.firstNotNullOfOrNull { line ->
                if (!line.startsWith("RssAnon:")) return@firstNotNullOfOrNull null
                val kib = line.removePrefix("RssAnon:").trim().split(Regex("\\s+"))
                    .firstOrNull()?.toLongOrNull()?.takeIf { it > 0L }
                    ?: return@firstNotNullOfOrNull null
                kib * 1024L
            }
        } ?: 0L
    }.getOrDefault(0L)
    val measured = if (anonBytes > 0L) {
        anonBytes
    } else {
        val pssBytes = runCatching {
            Debug.getPss().takeIf { it > 0L }?.times(1024L) ?: 0L
        }.getOrDefault(0L)
        if (pssBytes > 0L) {
            pssBytes
        } else {
            runCatching {
                val parts = File("/proc/self/statm").readText().trim().split(Regex("\\s+"))
                val rssPages = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: return@runCatching 0L
                val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE).takeIf { it > 0L } ?: 4096L
                rssPages * pageSize
            }.getOrDefault(0L)
        }
    }
    if (measured > 0L) {
        cachedSelfMemoryBytes = measured
        cachedSelfMemoryAtElapsed = now
    }
    return measured
}
