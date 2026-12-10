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

    suspend fun stop(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "stop",
            command = buildSingleCommand("stop", configPath),
        )

    suspend fun reload(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "reload",
            command = buildSingleCommand("reload", configPath),
        )

    suspend fun restart(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<Unit> =
        execAtpdCommand(
            action = "restart",
            command = buildCheckedCommand("restart", configPath),
        )

    suspend fun queryStatus(configPath: String = AtpdRuntimePaths.ATP_CONF): Result<AtpdRuntimeStatus> {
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
