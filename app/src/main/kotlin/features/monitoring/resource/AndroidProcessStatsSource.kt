// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.resource

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import app.AppState
import engine.atpd.AtpdRuntimePaths
import engine.honk.runtime.HonkRuntimeRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.ShellExecOptions
import utils.shellQuote

internal enum class ProcessStatsSourceKind {
    CoreProcess,
    SupervisorProcess,
}

internal data class ProcessStatsReading(
    val snapshot: ProcessTickSnapshot,
    val source: ProcessStatsSourceKind,
    val uptimeMillis: Long?,
    val memoryBytes: Long? = null,
)

internal data class AppProcessStatsReading(
    val pids: List<Int>,
    val processKeys: List<Pair<Int, Long>>,
    val snapshot: ProcessTickSnapshot,
    val uptimeMillis: Long?,
    val memoryBytes: Long?,
    val ticksFromProcStat: Boolean,
)

internal data class ProcessStatsBundle(
    val core: ProcessStatsReading? = null,
    val supervisor: ProcessStatsReading? = null,
    val supervisorPid: Int? = null,
    val app: AppProcessStatsReading? = null,
)

private data class RootProcessStatsSnapshot(
    val totalCpuTicks: Long? = null,
    val core: ProcessStatsReading? = null,
    val supervisor: ProcessStatsReading? = null,
    val supervisorPid: Int? = null,
)

internal class AndroidProcessStatsSource(
    private val rootAccess: AndroidRootShellGateway,
    private val honkRuntime: HonkRuntimeRepository,
) {
    suspend fun read(appState: AppState): ProcessStatsBundle = withContext(Dispatchers.IO) {
        val rootSnapshot = readRootProcesses(sampleCore = appState.proxyRunning)
        ProcessStatsBundle(
            core = rootSnapshot.core,
            supervisor = rootSnapshot.supervisor,
            supervisorPid = rootSnapshot.supervisorPid,
            app = readAppProcess(rootTotalCpuTicks = rootSnapshot.totalCpuTicks),
        )
    }

    private suspend fun readRootProcesses(sampleCore: Boolean): RootProcessStatsSnapshot {
        val status = honkRuntime.status.value
        val corePid = if (sampleCore) status.corePid?.takeIf { it > 0 } else null
        val atpdPidFile = "${AtpdRuntimePaths.RUN_DIR}/atpd.pid"
        val command = buildString {
            appendLine("IFS= read -r cpu_line < /proc/stat || exit 5")
            appendLine("printf '==CPU==\\n%s\\n' \"\$cpu_line\"")
            if (corePid != null) {
                appendLine("cp=${corePid.toString().shellQuote()}")
                appendLine("if [ -r \"/proc/\$cp/stat\" ]; then")
                appendLine("  printf '==CORE_STAT==\\n'")
                appendLine("  cat \"/proc/\$cp/stat\" 2>/dev/null")
                appendLine("  printf '\\n'")
                appendLine("fi")
                appendLine("if [ -r \"/proc/\$cp/statm\" ]; then")
                appendLine("  printf '==CORE_STATM==\\n'")
                appendLine("  cat \"/proc/\$cp/statm\" 2>/dev/null")
                appendLine("  printf '\\n'")
                appendLine("fi")
            }
            appendLine("ap_file=${atpdPidFile.shellQuote()}")
            appendLine("if [ -r \"\$ap_file\" ]; then")
            appendLine("  IFS= read -r ap < \"\$ap_file\" 2>/dev/null || ap=''")
            appendLine("  case \"\$ap\" in")
            appendLine("    ''|*[!0-9]*) ap='' ;;")
            appendLine("  esac")
            appendLine("  if [ -n \"\$ap\" ] && [ -r \"/proc/\$ap/stat\" ]; then")
            appendLine("    printf '==ATPD_PID==\\n%s\\n' \"\$ap\"")
            appendLine("    printf '==ATPD_STAT==\\n'")
            appendLine("    cat \"/proc/\$ap/stat\" 2>/dev/null")
            appendLine("    printf '\\n'")
            appendLine("    if [ -r \"/proc/\$ap/statm\" ]; then")
            appendLine("      printf '==ATPD_STATM==\\n'")
            appendLine("      cat \"/proc/\$ap/statm\" 2>/dev/null")
            appendLine("      printf '\\n'")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("fi")
        }
        val result = runCatching {
            rootAccess.exec(command, ShellExecOptions(logFailure = false))
        }.getOrNull() ?: return RootProcessStatsSnapshot()
        if (result.errno != 0) return RootProcessStatsSnapshot()
        val sections = parseSections(result.stdout)
        val totalTicks = sections["CPU"]?.let(::parseTotalCpuTicks) ?: return RootProcessStatsSnapshot()
        val pageSize = pageSizeBytes()
        val coreReading = sections["CORE_STAT"]?.let { statText ->
            buildReading(
                totalTicks = totalTicks,
                processStat = statText,
                processStatm = sections["CORE_STATM"],
                pageSizeBytes = pageSize,
                statusUptimeSec = status.uptimeSec,
                source = ProcessStatsSourceKind.CoreProcess,
                fallbackMemoryBytes = status.memoryBytes.takeIf { it > 0L },
            )
        }
        val atpdPid = sections["ATPD_PID"]?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        val supervisorReading = sections["ATPD_STAT"]?.let { statText ->
            buildReading(
                totalTicks = totalTicks,
                processStat = statText,
                processStatm = sections["ATPD_STATM"],
                pageSizeBytes = pageSize,
                statusUptimeSec = 0L,
                source = ProcessStatsSourceKind.SupervisorProcess,
                fallbackMemoryBytes = null,
            )
        }
        return RootProcessStatsSnapshot(
            totalCpuTicks = totalTicks,
            core = coreReading,
            supervisor = supervisorReading,
            supervisorPid = atpdPid,
        )
    }

    private fun readAppProcess(rootTotalCpuTicks: Long?): AppProcessStatsReading? {
        val statText = readProcFile("/proc/self/stat") ?: return null
        val statmText = readProcFile("/proc/self/statm")
        val stat = parseProcessStat(statText) ?: return null
        val pageSize = pageSizeBytes()
        val rssBytes = if (statmText != null && pageSize != null) {
            parseProcessResidentMemoryBytes(statmText, pageSize)
        } else {
            null
        } ?: readSelfProcessRssBytes().takeIf { it > 0L }
        val processorCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val clockTicksPerSecond = clockTicksPerSecond()
        val directTotalCpuTicks = rootTotalCpuTicks ?: readProcFile("/proc/stat")?.let(::parseTotalCpuTicks)
        val ticksFromProcStat = directTotalCpuTicks != null
        val totalCpuTicks = directTotalCpuTicks ?: run {
            val tps = clockTicksPerSecond ?: return null
            runCatching {
                Math.multiplyExact(
                    Math.multiplyExact(SystemClock.elapsedRealtime(), processorCount.toLong()),
                    tps,
                ) / 1_000L
            }.getOrNull() ?: return null
        }
        val pid = stat.pid.takeIf { it > 0 } ?: Process.myPid()
        val uptimeMillis = clockTicksPerSecond?.let { processUptimeMillis(stat.startTimeTicks, it) }
        return AppProcessStatsReading(
            pids = listOf(pid),
            processKeys = listOf(pid to stat.startTimeTicks),
            snapshot = ProcessTickSnapshot(
                pid = pid,
                processTicks = stat.processTicks,
                totalCpuTicks = totalCpuTicks,
                processorCount = processorCount,
                startTimeTicks = stat.startTimeTicks,
                ticksPerSecond = clockTicksPerSecond ?: 0L,
            ),
            uptimeMillis = uptimeMillis,
            memoryBytes = rssBytes,
            ticksFromProcStat = ticksFromProcStat,
        )
    }

    private fun parseSections(stdout: String): Map<String, String> {
        val sections = HashMap<String, StringBuilder>(6)
        var currentKey: String? = null
        for (line in stdout.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("==") && trimmed.endsWith("==") && trimmed.length > 4) {
                currentKey = trimmed.substring(2, trimmed.length - 2)
            } else if (trimmed.isNotEmpty() && currentKey != null) {
                val builder = sections.getOrPut(currentKey) { StringBuilder() }
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(line)
            }
        }
        return sections.mapValues { it.value.toString() }
    }

    private fun readProcFile(path: String): String? = runCatching {
        File(path).readText()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun clockTicksPerSecond(): Long? = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
        .getOrNull()
        ?.takeIf { ticks -> ticks > 0L }

    private fun pageSizeBytes(): Long? = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }
        .getOrNull()
        ?.takeIf { size -> size > 0L }

    private fun buildReading(
        totalTicks: Long,
        processStat: String,
        processStatm: String?,
        pageSizeBytes: Long?,
        statusUptimeSec: Long,
        source: ProcessStatsSourceKind,
        fallbackMemoryBytes: Long?,
    ): ProcessStatsReading? {
        val process = parseProcessStat(processStat) ?: return null
        val processorCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val clockTicksPerSecond = clockTicksPerSecond()
        val memoryBytes = if (processStatm != null && pageSizeBytes != null) {
            parseProcessResidentMemoryBytes(processStatm, pageSizeBytes)
        } else {
            null
        } ?: fallbackMemoryBytes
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
        return ProcessStatsReading(
            snapshot = snapshot,
            source = source,
            uptimeMillis = uptimeMillis,
            memoryBytes = memoryBytes,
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
