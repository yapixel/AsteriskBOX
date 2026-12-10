// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.logs

import android.content.Context
import engine.atpd.AtpdRuntimePaths
import engine.honk.runtime.HonkRuntimeRepository
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.ShellExecOptions
import utils.shellQuote

internal object AndroidCoreLogRepository : AndroidHurgeLogRepository(
    logFile = { context -> context.androidSingBoxErrorLog() },
    logTag = "AndroidCoreLogRepository",
)

internal abstract class AndroidHurgeLogRepository(
    private val logFile: (Context) -> CoreLogFile,
    private val logTag: String,
) : InMemoryCoreLogRepository() {
    private val restoredPreviousLogs = AtomicBoolean(false)
    private var appContext: Context? = null
    private val rootShell = AndroidRootShellGateway()

    @Volatile
    private var honkRuntime: HonkRuntimeRepository? = null

    private val fileStore = BoundedLogFileStore(
        file = { appContext?.let(logFile)?.let { File(it.path) } },
        logTag = logTag,
        onFailure = { message, error -> AndroidAppLogger.warn(logTag, message, error) },
    )

    fun initialize(context: Context) {
        appContext = context.applicationContext
        restorePreviousLogs()
    }

    fun attachRuntime(runtime: HonkRuntimeRepository) {
        honkRuntime = runtime
    }

    fun appendPersisted(level: String, message: String, time: String) {
        super.append(level, message, time)
        fileStore.appendLine("$time [$level] $message")
    }

    override fun clear() {
        super.clear()
        fileStore.clear()
        honkRuntime?.clearLogs()
    }

    override suspend fun refresh() {
        val context = appContext ?: return
        val restoredLines = withContext(Dispatchers.IO) {
            readCombinedLines(context)
        }
        replaceRestoredLines(restoredLines)
    }

    private fun restorePreviousLogs() {
        val context = appContext ?: return
        if (!restoredPreviousLogs.compareAndSet(false, true) || entries.value.isNotEmpty()) {
            return
        }
        replaceRestoredLines(readLocalLines(context))
    }

    private fun readLocalLines(context: Context): List<RestoredCoreLogLine> {
        var order = 0L
        val file = logFile(context)
        return fileStore
            .readLastLines()
            .mapNotNull { line ->
                parseCoreLogLine(line, file.defaultLevel)?.let { parsedLine ->
                    RestoredCoreLogLine(
                        order = order++,
                        parsedLine = parsedLine,
                    )
                }
            }
            .sortedWith(
                compareBy<RestoredCoreLogLine> { it.parsedLine.time.orEmpty() }
                    .thenBy { it.order },
            )
            .takeLast(MaxEntries)
    }

    private suspend fun readCombinedLines(context: Context): List<RestoredCoreLogLine> {
        var order = 0L
        val combined = mutableListOf<RestoredCoreLogLine>()
        val file = logFile(context)
        fileStore.readLastLines().forEach { line ->
            parseCoreLogLine(line, file.defaultLevel)?.let { parsed ->
                combined += RestoredCoreLogLine(order = order++, parsedLine = parsed)
            }
        }
        tailHurgeFile(AtpdRuntimePaths.ATP_LOG, "info").forEach { line ->
            parseCoreLogLine(line, "info")?.let { parsed ->
                combined += RestoredCoreLogLine(order = order++, parsedLine = parsed)
            }
        }
        tailHurgeFile(AtpdRuntimePaths.HONK_LOG, "info").forEach { line ->
            parseCoreLogLine(line, "info")?.let { parsed ->
                combined += RestoredCoreLogLine(order = order++, parsedLine = parsed)
            }
        }
        honkRuntime?.logs?.value.orEmpty().forEach { record ->
            val time = record.ts.take(19).replace('T', ' ').ifBlank { currentLogTime() }
            val msg = if (record.target.isNotBlank()) {
                "[${record.target}] ${record.message}"
            } else {
                record.message
            }
            combined += RestoredCoreLogLine(
                order = order++,
                parsedLine = ParsedCoreLogLine(
                    time = time,
                    level = record.level,
                    message = msg,
                ),
            )
        }
        return combined
            .sortedWith(
                compareBy<RestoredCoreLogLine> { it.parsedLine.time.orEmpty() }
                    .thenBy { it.order },
            )
            .takeLast(MaxEntries)
    }

    private suspend fun tailHurgeFile(path: String, label: String): List<String> {
        if (!rootShell.hasRootAccess()) return emptyList()
        val quoted = path.shellQuote()
        val cmd = "[ -r $quoted ] && tail -n $TailLineLimit $quoted || true"
        val result = runCatching {
            rootShell.exec(cmd, ShellExecOptions(logFailure = false))
        }.getOrNull() ?: return emptyList()
        if (result.errno != 0 || result.stdout.isBlank()) return emptyList()
        return result.stdout.lineSequence()
            .filter(String::isNotBlank)
            .map { line -> if (label == "atp") line else line }
            .toList()
    }

    private fun replaceRestoredLines(restoredLines: List<RestoredCoreLogLine>) {
        replaceEntries(
            restoredLines.mapIndexed { index, restoredLine ->
                val parsedLine = restoredLine.parsedLine
                CoreLogEntry(
                    id = index + 1L,
                    time = parsedLine.time ?: currentLogTime(),
                    level = parsedLine.level,
                    message = parsedLine.message,
                )
            },
        )
    }
}

private data class RestoredCoreLogLine(
    val order: Long,
    val parsedLine: ParsedCoreLogLine,
)

private const val TailLineLimit = 200
private const val MaxEntries = CoreLogMaxEntries
