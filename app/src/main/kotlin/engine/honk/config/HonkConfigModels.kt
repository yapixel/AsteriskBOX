// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import engine.atpd.AtpdRuntimePaths

/**
 * Diagnostics emitted while compiling visual app state into honk `.dae` configuration.
 *
 * Diagnostics must never contain raw API secrets, node passwords, UUIDs, or auth keys.
 */
sealed class HonkCompileDiagnostic {
    abstract val code: String
    abstract val message: String
    abstract val sourceTag: String?

    data class Warning(
        override val code: String,
        override val message: String,
        override val sourceTag: String? = null,
    ) : HonkCompileDiagnostic()

    data class Error(
        override val code: String,
        override val message: String,
        override val sourceTag: String? = null,
    ) : HonkCompileDiagnostic()

    data class Info(
        override val code: String,
        override val message: String,
        override val sourceTag: String? = null,
    ) : HonkCompileDiagnostic()
}

/**
 * Output of [HonkDaeCompiler.compile].
 *
 * [toString] is intentionally redacted so logging a compile result never leaks secrets or
 * credentialed node links embedded in [daeText].
 */
data class HonkCompileResult(
    val daeText: String,
    val diagnostics: List<HonkCompileDiagnostic>,
) {
    override fun toString(): String =
        "HonkCompileResult(daeLength=${daeText.length}, diagnostics=${diagnostics.size})"
}

/**
 * Optional global/runtime overrides for [HonkDaeCompiler.compile].
 */
data class HonkCompileOptions(
    val wanInterface: String = "auto",
    val lanInterface: String = "",
    val logLevel: String = "info",
    val logFile: String = "",
    val dataDir: String = AtpdRuntimePaths.DATA_DIR,
    val dialMode: String = "domain++",
    val disableWaitingNetwork: Boolean = true,
    val shutdownWaitConnections: Boolean = true,
    val preconnectNodeCount: String = "auto",
    val udpWarmNodeCount: Int = 0,
    val tlsImplementation: String = "tls",
    val utlsImitate: String = "chrome_auto",
    val tlsFragment: Boolean = false,
    val mptcp: Boolean = false,
    val bootstrapResolver: String = "223.5.5.5:53",
    val checkInterval: String = "30s",
    val checkTolerance: String = "50ms",
    val tcpCheckUrl: String = "https://www.gstatic.com/generate_204",
    val ipVersionPrefer: Int? = null,
    val defaultFallbackOutbound: String? = null,
    val nativeApiRemoteAccess: Boolean = false,
)
