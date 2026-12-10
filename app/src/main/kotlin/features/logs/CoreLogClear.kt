// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.logs

import android.content.Context
import engine.atpd.AtpdRuntimePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.ShellExecOptions
import utils.shellQuote

internal suspend fun Context.clearCoreLogFile(logFile: SingBoxLogFile) {
    val errorFile = applicationContext.androidCoreLogErrorFile()
    withContext(Dispatchers.IO) {
        when (logFile) {
            SingBoxLogFile.Error -> {
                runCatching {
                    if (errorFile.exists() && !errorFile.delete()) {
                        errorFile.writeText("")
                    }
                }.onFailure { error ->
                    AndroidAppLogger.warn(LogTag, "Failed to clear error log file", error)
                }
                val rootShell = AndroidRootShellGateway()
                if (rootShell.hasRootAccess()) {
                    val atpQuoted = AtpdRuntimePaths.ATP_LOG.shellQuote()
                    val honkQuoted = AtpdRuntimePaths.HONK_LOG.shellQuote()
                    val cmd = "for f in $atpQuoted $honkQuoted; do [ -f \"\$f\" ] && : > \"\$f\" || true; done"
                    runCatching {
                        rootShell.exec(cmd, ShellExecOptions(logFailure = false))
                    }.onFailure { error ->
                        AndroidAppLogger.warn(LogTag, "Failed to clear Hurge runtime logs", error)
                    }
                }
            }
        }
    }
}

internal enum class SingBoxLogFile {
    Error,
}

private const val LogTag = "CoreLogClear"
