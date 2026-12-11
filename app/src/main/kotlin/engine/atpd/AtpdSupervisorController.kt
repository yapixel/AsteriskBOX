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
    @Volatile
    private var ipcEndpoint: Pair<Int, String>? = null

    fun configureIpc(port: Int, secret: String) {
        val trimmed = secret.trim()
        ipcEndpoint = if (port in 1..65535 && trimmed.isNotEmpty()) {
            port to trimmed
        } else {
            null
        }
    }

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
        if (configPath == AtpdRuntimePaths.ATP_CONF && stopViaDirectIpc()) {
            return@runCatching
        }
        val legacyBin = "${AtpdRuntimePaths.ROOT_DIR}/atpd"
        val legacyConf = "${AtpdRuntimePaths.ROOT_DIR}/atp.conf"
        val command = if (configPath == AtpdRuntimePaths.ATP_CONF) {
            buildString {
                appendLine("(")
                appendLine("set -eu")
                appendLine("if [ -x ${AtpdRuntimePaths.ATPD_BIN.shellQuote()} ]; then")
                appendLine(
                    "  ${AtpdRuntimePaths.ATPD_BIN.shellQuote()} stop " +
                        "--config ${configPath.shellQuote()}",
                )
                appendLine("elif [ -x ${legacyBin.shellQuote()} ]; then")
                appendLine(
                    "  ${legacyBin.shellQuote()} stop " +
                        "--config ${legacyConf.shellQuote()}",
                )
                appendLine("else")
                appendLine("  exit 2")
                appendLine("fi")
                appendLine(")")
            }.trimEnd()
        } else {
            buildSingleCommand("stop", configPath)
        }
        val result = rootShell.exec(
            command = command,
            options = ShellExecOptions(logFailure = false),
        )
        // Exit code 2 means no PID file (daemon is already stopped).
        check(result.errno == 0 || result.errno == 2) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "atpd stop failed (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }
    }

    suspend fun stopLegacyIfPresent(): Result<Unit> = runCatching {
        val legacyBin = "${AtpdRuntimePaths.ROOT_DIR}/atpd"
        val legacyConf = "${AtpdRuntimePaths.ROOT_DIR}/atp.conf"
        val command = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine(
                "if [ ! -x ${AtpdRuntimePaths.ATPD_BIN.shellQuote()} ] && " +
                    "[ -x ${legacyBin.shellQuote()} ]; then",
            )
            appendLine(
                "  ${legacyBin.shellQuote()} stop " +
                    "--config ${legacyConf.shellQuote()} || true",
            )
            appendLine("fi")
            appendLine(")")
        }.trimEnd()
        rootShell.exec(
            command = command,
            options = ShellExecOptions(logFailure = false),
        )
        Unit
    }

    suspend fun stopExternalAtpIfPresent(): Result<Unit> = runCatching {
        val extRoot = "/data/adb/atp"
        val extSvc = "$extRoot/atpd_service.sh"
        val extBin = "$extRoot/atpd"
        val extConf = "$extRoot/atp.conf"
        val extRunDir = "$extRoot/run"
        val command = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine("ext_alive() {")
            appendLine(
                "  for pf in ${"$extRunDir/atpd.pid".shellQuote()} " +
                    "${"$extRunDir/honk.pid".shellQuote()} " +
                    "${"$extRunDir/sing-box.pid".shellQuote()}; do",
            )
            appendLine("    [ -r \"\$pf\" ] || continue")
            appendLine("    pid=\"\$(cat \"\$pf\" 2>/dev/null || true)\"")
            appendLine("    case \"\$pid\" in")
            appendLine("      ''|*[!0-9]*) continue ;;")
            appendLine("    esac")
            appendLine("    if kill -0 \"\$pid\" 2>/dev/null; then")
            appendLine("      return 0")
            appendLine("    fi")
            appendLine("  done")
            appendLine("  return 1")
            appendLine("}")
            appendLine("if ext_alive; then")
            appendLine("  if [ -x ${extSvc.shellQuote()} ]; then")
            appendLine("    ${extSvc.shellQuote()} stop || true")
            appendLine("  elif [ -x ${extBin.shellQuote()} ]; then")
            appendLine("    ${extBin.shellQuote()} -c ${extConf.shellQuote()} stop || true")
            appendLine("  fi")
            appendLine("  i=0")
            appendLine("  while ext_alive && [ \"\$i\" -lt 25 ]; do")
            appendLine("    sleep 0.2")
            appendLine("    i=\$((i + 1))")
            appendLine("  done")
            appendLine("  if ext_alive; then")
            appendLine("    echo 'External /data/adb/atp instance did not stop within 5s' >&2")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("fi")
            appendLine(")")
        }.trimEnd()
        val result = rootShell.exec(
            command = command,
            options = ShellExecOptions(logFailure = false),
        )
        check(result.errno == 0) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            detail.ifEmpty { "Failed to stop external /data/adb/atp instance (exit=${result.errno})" }
        }
    }

    suspend fun reload(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> {
        if (configPath == AtpdRuntimePaths.ATP_CONF) {
            val ipcResult = sendDirectIpcCommand("reload")
            if (ipcResult.isSuccess) {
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
            val ipcResult = queryStatusViaDirectIpc()
            if (ipcResult.isSuccess) {
                return ipcResult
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

    suspend fun readRecentLogTail(maxLines: Int = 8): String? {
        val safeLines = maxLines.coerceIn(1, 32)
        val command = "tail -n $safeLines ${AtpdRuntimePaths.ATP_LOG.shellQuote()} 2>/dev/null || true"
        val result = runCatching {
            rootShell.exec(
                command = command,
                options = ShellExecOptions(logFailure = false),
            )
        }.getOrNull() ?: return null
        val text = AtpdSecretRedactor.redact(result.stdout).trim()
        return text.takeIf(String::isNotEmpty)
    }

    private suspend fun stopViaDirectIpc(): Boolean {
        if (sendDirectIpcCommand("stop").isFailure) {
            return false
        }
        val deadline = System.nanoTime() + IPC_STOP_WAIT_NANOS
        while (System.nanoTime() < deadline) {
            kotlinx.coroutines.delay(IPC_STOP_POLL_MILLIS)
            if (sendDirectIpcCommand("ping").isFailure) {
                return true
            }
        }
        return false
    }

    private suspend fun sendDirectIpcCommand(command: String): Result<String> {
        val endpoint = ipcEndpoint
        if (endpoint != null) {
            val tcpResult = sendTcpIpcCommand(endpoint.first, endpoint.second, command)
            if (tcpResult.isSuccess) {
                return tcpResult
            }
        }
        return sendUdsCommand(AtpdRuntimePaths.ATPD_SOCKET, "$command\n")
    }

    private suspend fun sendTcpIpcCommand(
        port: Int,
        secret: String,
        command: String,
    ): Result<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            java.net.Socket().use { socket ->
                socket.connect(
                    java.net.InetSocketAddress("127.0.0.1", port),
                    IPC_TCP_CONNECT_TIMEOUT_MILLIS,
                )
                socket.soTimeout = UDS_TIMEOUT_MILLIS
                socket.tcpNoDelay = true
                val wire = "auth $secret $command\n"
                socket.getOutputStream().write(wire.toByteArray(Charsets.UTF_8))
                socket.getOutputStream().flush()
                val input = socket.getInputStream()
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
                check(payload.isNotBlank()) { "Empty atpd TCP IPC response" }
                check(!payload.startsWith("ERROR:")) {
                    AtpdSecretRedactor.redact(payload.trim())
                }
                payload
            }
        }
    }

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
                    check(!payload.startsWith("ERROR:")) {
                        AtpdSecretRedactor.redact(payload.trim())
                    }
                    payload
                }
            }
        }

    private suspend fun queryStatusViaDirectIpc(): Result<AtpdRuntimeStatus> =
        sendDirectIpcCommand("status-json").mapCatching { payload ->
            AtpdStatusParser.parseJson(payload).getOrThrow()
        }

    companion object {
        private const val IPC_TCP_CONNECT_TIMEOUT_MILLIS = 300
        private const val UDS_TIMEOUT_MILLIS = 1_000
        private const val UDS_MAX_RESPONSE_BYTES = 64 * 1024
        private const val IPC_STOP_POLL_MILLIS = 100L
        private const val IPC_STOP_WAIT_NANOS = 2_500_000_000L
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
