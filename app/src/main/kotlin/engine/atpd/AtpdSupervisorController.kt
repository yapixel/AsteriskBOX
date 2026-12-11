// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import system.AndroidRootShellGateway
import system.RootShellGateway
import system.ShellExecOptions
import utils.shellQuote

class AtpdSupervisorController(
    private val rootShell: RootShellGateway = AndroidRootShellGateway(),
    private val publisher: AtpdPublisher = AtpdPublisher(rootShell),
) {
    suspend fun checkRootAccess(): Boolean = publisher.checkRootAccess()

    suspend fun checkConfig(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "check",
            command = buildSingleCommand("check", configPath),
        )

    suspend fun start(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "start",
            command = buildCheckedCommand("start", configPath),
        )

    suspend fun stop(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> = runCatching {
        val result = rootShell.exec(
            command = buildSingleCommand("stop", configPath),
            options = ShellExecOptions(logFailure = false),
        )
        // Exit code 2 means no PID file (daemon is already stopped).
        check(result.errno == 0 || result.errno == 2) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "atpd stop failed (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }
    }

    suspend fun reload(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> {
        if (configPath == AtpdRuntimePaths.ATP_CONF) {
            val udsResult = sendUdsCommand(AtpdRuntimePaths.ATPD_SOCKET, "reload\n")
            if (udsResult.isSuccess) {
                return Result.success(Unit)
            }
        }
        return execAtpdCommand(
            action = "reload",
            command = buildSingleCommand("reload", configPath),
        )
    }

    suspend fun restart(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "restart",
            command = buildCheckedCommand("restart", configPath),
        )

    suspend fun queryStatus(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<AtpdRuntimeStatus> {
        if (configPath == AtpdRuntimePaths.ATP_CONF) {
            val udsResult = queryStatusViaUds(AtpdRuntimePaths.ATPD_SOCKET)
            if (udsResult.isSuccess) {
                return udsResult
            }
        }
        val command = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine(
                "${AtpdRuntimePaths.ATPD_BIN.shellQuote()} status --json " +
                    "--config ${configPath.shellQuote()}",
            )
            appendLine(")")
        }.trimEnd()

        val result = runCatching {
            rootShell.exec(
                command = command,
                options = ShellExecOptions(logFailure = false),
            )
        }.getOrElse { error ->
            return Result.failure(
                IllegalStateException(
                    "atpd status execution failed: ${AtpdSecretRedactor.redact(error.message.orEmpty())}",
                    error,
                ),
            )
        }

        if (result.stdout.isNotBlank()) {
            val parsed = AtpdStatusParser.parseJson(result.stdout)
            if (parsed.isSuccess) {
                return parsed
            }
            if (result.errno == 0) {
                return parsed
            }
        }

        val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
        return Result.failure(
            IllegalStateException(
                "atpd status failed (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else "",
            ),
        )
    }

    suspend fun installBootScript(): Result<Unit> = publisher.installBootScript()

    suspend fun removeBootScript(): Result<Unit> = publisher.removeBootScript()

    private suspend fun sendUdsCommand(socketPath: String, command: String): Result<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                android.net.LocalSocket().use { socket ->
                    socket.connect(
                        android.net.LocalSocketAddress(
                            socketPath,
                            android.net.LocalSocketAddress.Namespace.FILESYSTEM,
                        ),
                    )
                    socket.soTimeout = UDS_TIMEOUT_MILLIS
                    socket.outputStream.write(command.toByteArray(Charsets.UTF_8))
                    socket.outputStream.flush()
                    socket.shutdownOutput()
                    val input = socket.inputStream
                    val buffer = ByteArray(4096)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (total < UDS_MAX_RESPONSE_BYTES) {
                        val read = input.read(buffer, 0, minOf(buffer.size, UDS_MAX_RESPONSE_BYTES - total))
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    val payload = out.toString(Charsets.UTF_8.name())
                    check(payload.isNotBlank()) { "Empty atpd UDS response" }
                    payload
                }
            }
        }

    private suspend fun queryStatusViaUds(socketPath: String): Result<AtpdRuntimeStatus> =
        sendUdsCommand(socketPath, "status-json\n").mapCatching { payload ->
            AtpdStatusParser.parseJson(payload).getOrThrow()
        }

    companion object {
        private const val UDS_TIMEOUT_MILLIS = 1_000
        private const val UDS_MAX_RESPONSE_BYTES = 64 * 1024
    }

    private suspend fun execAtpdCommand(action: String, command: String): Result<Unit> = runCatching {
        val result = rootShell.exec(
            command = command,
            options = ShellExecOptions(logFailure = false),
        )
        check(result.errno == 0) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "atpd $action failed (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }
    }

    private fun buildSingleCommand(subcommand: String, configPath: String): String = buildString {
        appendLine("(")
        appendLine("set -eu")
        appendLine(
            "${AtpdRuntimePaths.ATPD_BIN.shellQuote()} $subcommand " +
                "--config ${configPath.shellQuote()}",
        )
        appendLine(")")
    }.trimEnd()

    private fun buildCheckedCommand(subcommand: String, configPath: String): String = buildString {
        appendLine("(")
        appendLine("set -eu")
        appendLine(
            "${AtpdRuntimePaths.ATPD_BIN.shellQuote()} check " +
                "--config ${configPath.shellQuote()}",
        )
        appendLine(
            "${AtpdRuntimePaths.ATPD_BIN.shellQuote()} $subcommand " +
                "--config ${configPath.shellQuote()}",
        )
        appendLine(")")
    }.trimEnd()
}
