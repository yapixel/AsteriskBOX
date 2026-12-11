// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import system.AndroidRootShellGateway
import system.RootShellGateway
import system.ShellExecOptions
import utils.shellQuote
import java.io.File
import java.security.MessageDigest

data class AtpdPublishRequest(
    val nativeLibDir: String,
    val atpConfContent: String,
    val honkConfContent: String,
    val installBootScript: Boolean? = null,
    val resourceDir: String? = null,
) {
    override fun toString(): String {
        return "AtpdPublishRequest(" +
            "nativeLibDir=$nativeLibDir, " +
            "atpConfContent=<redacted:${atpConfContent.length}B>, " +
            "honkConfContent=<redacted:${honkConfContent.length}B>, " +
            "installBootScript=$installBootScript" +
            ")"
    }
}

data class AtpdPublishResult(
    val atpdUpdated: Boolean,
    val honkUpdated: Boolean,
)

class AtpdPublisher(
    private val rootShell: RootShellGateway = AndroidRootShellGateway(),
) {
    suspend fun checkRootAccess(): Boolean {
        if (!rootShell.hasRootAccess()) {
            return false
        }
        val result = rootShell.exec(
            command = "id -u",
            options = ShellExecOptions(logFailure = false),
        )
        return result.errno == 0 && result.stdout.trim() == "0"
    }

    suspend fun publish(request: AtpdPublishRequest): Result<AtpdPublishResult> = runCatching {
        require(request.nativeLibDir.isNotBlank()) {
            "nativeLibDir must not be blank"
        }
        val atpdSource = File(request.nativeLibDir, AtpdRuntimePaths.ATPD_LIB_NAME)
        val honkSource = File(request.nativeLibDir, AtpdRuntimePaths.HONK_LIB_NAME)
        require(atpdSource.isFile && atpdSource.canRead()) {
            "Missing or unreadable ${AtpdRuntimePaths.ATPD_LIB_NAME} in nativeLibDir"
        }
        require(honkSource.isFile && honkSource.canRead()) {
            "Missing or unreadable ${AtpdRuntimePaths.HONK_LIB_NAME} in nativeLibDir"
        }

        val atpdSha = computeSha256Hex(atpdSource)
        val honkSha = computeSha256Hex(honkSource)
        val script = buildPublishScript(
            atpdSourcePath = atpdSource.absolutePath,
            atpdExpectedSha = atpdSha,
            honkSourcePath = honkSource.absolutePath,
            honkExpectedSha = honkSha,
            atpConfContent = request.atpConfContent,
            honkConfContent = request.honkConfContent,
            resourceDir = request.resourceDir,
        )

        val result = rootShell.exec(
            command = script,
            options = ShellExecOptions(logFailure = false),
        )
        check(result.errno == 0) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "atpd publication failed (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }

        when (request.installBootScript) {
            true -> installBootScript().getOrThrow()
            false -> removeBootScript().getOrThrow()
            null -> Unit
        }

        val lines = result.stdout.lineSequence().map(String::trim).toList()
        AtpdPublishResult(
            atpdUpdated = "atpd_updated=1" in lines,
            honkUpdated = "honk_updated=1" in lines,
        )
    }

    suspend fun installBootScript(): Result<Unit> = runCatching {
        val bootScriptContent = buildBootScriptContent()
        val script = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine("umask 022")
            appendLine("tmp_boot=''")
            appendLine("trap '[ -n \"\$tmp_boot\" ] && rm -f -- \"\$tmp_boot\" 2>/dev/null || true' EXIT")
            appendLine("mkdir -p ${AtpdRuntimePaths.BOOT_SCRIPT_DIR.shellQuote()}")
            appendLine("tmp_boot=${"${AtpdRuntimePaths.BOOT_SCRIPT}.tmp.".shellQuote()}\$\$")
            appendLine("printf '%s' ${bootScriptContent.shellQuote()} > \"\$tmp_boot\"")
            appendLine("chmod 0755 \"\$tmp_boot\"")
            appendLine("mv -f \"\$tmp_boot\" ${AtpdRuntimePaths.BOOT_SCRIPT.shellQuote()}")
            appendLine("tmp_boot=''")
            appendLine(")")
        }.trimEnd()

        val result = rootShell.exec(
            command = script,
            options = ShellExecOptions(logFailure = false),
        )
        check(result.errno == 0) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "Failed to install Hurge boot script (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }
    }

    suspend fun removeBootScript(): Result<Unit> = runCatching {
        val script = buildString {
            appendLine("(")
            appendLine("set -eu")
            appendLine("rm -f ${AtpdRuntimePaths.BOOT_SCRIPT.shellQuote()}")
            appendLine(")")
        }.trimEnd()

        val result = rootShell.exec(
            command = script,
            options = ShellExecOptions(logFailure = false),
        )
        check(result.errno == 0) {
            val detail = AtpdSecretRedactor.redact(result.stderr.ifBlank { result.stdout }).trim()
            "Failed to remove Hurge boot script (exit=${result.errno})" + if (detail.isNotEmpty()) ": $detail" else ""
        }
    }

    internal fun buildPublishScript(
        atpdSourcePath: String,
        atpdExpectedSha: String,
        honkSourcePath: String,
        honkExpectedSha: String,
        atpConfContent: String,
        honkConfContent: String,
        resourceDir: String? = null,
    ): String = buildString {
        appendLine("(")
        appendLine("set -eu")
        appendLine("umask 077")
        appendLine("tmp_atpd=''")
        appendLine("tmp_honk=''")
        appendLine("tmp_atp_conf=''")
        appendLine("tmp_honk_conf=''")
        appendLine(
            "trap 'for f in \"\$tmp_atpd\" \"\$tmp_honk\" \"\$tmp_atp_conf\" \"\$tmp_honk_conf\"; do " +
                "[ -n \"\$f\" ] && rm -f -- \"\$f\" 2>/dev/null || true; done' EXIT",
        )
        appendLine(
            "mkdir -p ${AtpdRuntimePaths.ROOT_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.BIN_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.CONFIG_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.DATA_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.LOG_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.RUN_DIR.shellQuote()}",
        )
        appendLine(
            "chmod 0755 ${AtpdRuntimePaths.ROOT_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.BIN_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.CONFIG_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.DATA_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.LOG_DIR.shellQuote()} " +
                "${AtpdRuntimePaths.RUN_DIR.shellQuote()}",
        )

        appendBinaryPublish(
            varPrefix = "atpd",
            tempVar = "tmp_atpd",
            sourcePath = atpdSourcePath,
            targetPath = AtpdRuntimePaths.ATPD_BIN,
            expectedSha = atpdExpectedSha,
        )
        appendBinaryPublish(
            varPrefix = "honk",
            tempVar = "tmp_honk",
            sourcePath = honkSourcePath,
            targetPath = AtpdRuntimePaths.HONK_BIN,
            expectedSha = honkExpectedSha,
        )

        appendAtomicConfigWrite(
            tempVar = "tmp_atp_conf",
            targetPath = AtpdRuntimePaths.ATP_CONF,
            content = atpConfContent,
        )
        appendAtomicConfigWrite(
            tempVar = "tmp_honk_conf",
            targetPath = AtpdRuntimePaths.HONK_CONF,
            content = honkConfContent,
        )
        if (!resourceDir.isNullOrBlank()) {
            for (assetName in listOf("geosite.dat", "geoip.dat")) {
                val srcFile = File(resourceDir, assetName)
                if (srcFile.isFile && srcFile.canRead()) {
                    val srcPath = srcFile.absolutePath.shellQuote()
                    val dstDataPath = "${AtpdRuntimePaths.DATA_DIR}/$assetName".shellQuote()
                    val tmpAsset = "${AtpdRuntimePaths.DATA_DIR}/.$assetName.tmp".shellQuote()
                    appendLine("cp -f $srcPath $tmpAsset")
                    appendLine("chmod 0644 $tmpAsset")
                    appendLine("mv -f $tmpAsset $dstDataPath")
                }
            }
        }
        // Clean up legacy root-level files from pre-FHS Hurge layouts.
        appendLine(
            "rm -f " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/atpd".shellQuote()} " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/atp.conf".shellQuote()} " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/config.dae".shellQuote()} " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/honk.log".shellQuote()} " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/geosite.dat".shellQuote()} " +
                "${"${AtpdRuntimePaths.ROOT_DIR}/geoip.dat".shellQuote()} " +
                "${"${AtpdRuntimePaths.RUN_DIR}/atp.log".shellQuote()} " +
                "2>/dev/null || true",
        )

        appendLine("printf 'atpd_updated=%s\\nhonk_updated=%s\\n' \"\$atpd_updated\" \"\$honk_updated\"")
        appendLine(")")
    }.trimEnd()

    private fun StringBuilder.appendBinaryPublish(
        varPrefix: String,
        tempVar: String,
        sourcePath: String,
        targetPath: String,
        expectedSha: String,
    ) {
        val quotedTarget = targetPath.shellQuote()
        val quotedSource = sourcePath.shellQuote()
        appendLine("${varPrefix}_updated=0")
        appendLine("current_${varPrefix}_sha=''")
        appendLine("if [ -x $quotedTarget ] && [ ! -L $quotedTarget ]; then")
        appendLine("  current_${varPrefix}_sha=\"\$(sha256sum $quotedTarget 2>/dev/null | cut -d' ' -f1 || true)\"")
        appendLine("fi")
        appendLine("if [ \"\$current_${varPrefix}_sha\" != ${expectedSha.shellQuote()} ]; then")
        appendLine("  $tempVar=${"$targetPath.tmp.".shellQuote()}\$\$")
        appendLine("  cp -f $quotedSource \"\$$tempVar\"")
        appendLine("  chmod 0755 \"\$$tempVar\"")
        appendLine("  mv -f \"\$$tempVar\" $quotedTarget")
        appendLine("  $tempVar=''")
        appendLine("  ${varPrefix}_updated=1")
        appendLine("fi")
    }

    private fun StringBuilder.appendAtomicConfigWrite(
        tempVar: String,
        targetPath: String,
        content: String,
    ) {
        val quotedTarget = targetPath.shellQuote()
        appendLine("$tempVar=${"$targetPath.tmp.".shellQuote()}\$\$")
        appendLine("printf '%s' ${content.shellQuote()} > \"\$$tempVar\"")
        appendLine("chmod 0600 \"\$$tempVar\"")
        appendLine("mv -f \"\$$tempVar\" $quotedTarget")
        appendLine("$tempVar=''")
    }

    internal fun buildBootScriptContent(): String = """
        #!/system/bin/sh
        # Generated by Hurge. Executed by Magisk/KernelSU service.d at boot.
        (
          until [ "$(getprop sys.boot_completed)" = "1" ]; do
            sleep 1
          done
          ext_alive() {
            for pf in /data/adb/atp/run/atpd.pid /data/adb/atp/run/honk.pid /data/adb/atp/run/sing-box.pid; do
              [ -r "${'$'}pf" ] || continue
              pid="$(cat "${'$'}pf" 2>/dev/null || true)"
              case "${'$'}pid" in ''|*[!0-9]*) continue ;; esac
              kill -0 "${'$'}pid" 2>/dev/null && return 0
            done
            return 1
          }
          if ext_alive; then
            if [ -x /data/adb/atp/atpd_service.sh ]; then
              /data/adb/atp/atpd_service.sh stop || true
            elif [ -x /data/adb/atp/atpd ]; then
              /data/adb/atp/atpd -c /data/adb/atp/atp.conf stop || true
            fi
            i=0
            while ext_alive && [ "${'$'}i" -lt 25 ]; do
              sleep 0.2
              i=$((i + 1))
            done
          fi
          if [ -x ${AtpdRuntimePaths.ATPD_BIN.shellQuote()} ] && [ -f ${AtpdRuntimePaths.ATP_CONF.shellQuote()} ]; then
            ${AtpdRuntimePaths.ATPD_BIN.shellQuote()} start --config ${AtpdRuntimePaths.ATP_CONF.shellQuote()}
          fi
        ) &
    """.trimIndent() + "\n"

    private suspend fun computeSha256Hex(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHexString()
    }
}

internal object AtpdSecretRedactor {
    private val secretPatterns = listOf(
        Regex("(?i)(API_SECRET|CLASH_SECRET|IPC_SECRET)\\s*=\\s*\"?[^\"\\r\\n]*\"?"),
        Regex("(?i)(secret\\s*:\\s*)['\"]?[^'\"\\r\\n,}]+['\"]?"),
        Regex("(?i)(Bearer\\s+)\\S+"),
        Regex("(?i)(auth\\s+)\\S+"),
    )

    fun redact(text: String): String {
        var sanitized = text
        secretPatterns.forEach { regex ->
            sanitized = regex.replace(sanitized) { match ->
                val prefix = match.groupValues.getOrNull(1).orEmpty()
                if (prefix.endsWith(":") || prefix.endsWith(" ")) {
                    "$prefix<redacted>"
                } else {
                    "$prefix=<redacted>"
                }
            }
        }
        return sanitized
    }
}
