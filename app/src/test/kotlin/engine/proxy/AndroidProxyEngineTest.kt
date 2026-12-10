// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.proxy

import app.AppState
import com.sun.net.httpserver.HttpServer
import engine.atpd.AtpdPublisher
import engine.atpd.AtpdSupervisorController
import engine.honk.runtime.HonkRuntimeRepository
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import system.RootShellGateway
import system.ShellExecOptions
import system.ShellExecResult

class AndroidProxyEngineTest {

    @Test
    fun bootSyncWhileRunningDoesNotHideAtpConfChangeFromApply() = withHonk(versionStatus = 200) { port ->
        val shell = FakeAtpdShell(apiPort = port)
        val engine = engine(shell)
        val base = state(port)
        runBlocking { engine.start(ProxyEngineStartRequest(base)) }
        assertEquals(1, shell.count(" start --config"))

        val edited = base.copy(atpdVpnBypassRoutes = listOf("100.64.0.0/10"), enableRootBootScript = true)
        val publishesBeforeSync = shell.publishes
        runBlocking { engine.syncBootScript(edited).getOrThrow() }
        assertEquals("boot sync must not overwrite the running instance's configs", publishesBeforeSync, shell.publishes)
        assertEquals(1, shell.bootInstalls)

        runBlocking { engine.applyConfigurationIfRunning(ProxyEngineStartRequest(edited)) }
        assertEquals("an atp.conf change must restart atpd", 1, shell.count(" restart --config"))
    }

    @Test
    fun statusKeepsClientOnAppliedApiUntilApplyRestarts() = withHonk(versionStatus = 200) { port ->
        val shell = FakeAtpdShell(apiPort = port)
        val honkRuntime = HonkRuntimeRepository(supervisor = AtpdSupervisorController(shell, AtpdPublisher(shell)))
        val engine = engine(shell, honkRuntime)
        val base = state(port)
        runBlocking { engine.start(ProxyEngineStartRequest(base)) }

        runBlocking { engine.status(base.copy(honkNativeApiPort = port + 1, honkNativeApiSecret = OtherSecret)) }
        assertEquals(port, honkRuntime.currentClient()?.port)
    }

    @Test
    fun failedStartStopsAtpd() = withHonk(versionStatus = 503) { port ->
        val shell = FakeAtpdShell(apiPort = port, dieOnStart = true)
        val engine = engine(shell)
        val failure = runCatching { runBlocking { engine.start(ProxyEngineStartRequest(state(port))) } }
        assertTrue(failure.isFailure)
        assertEquals(1, shell.count(" stop --config"))
    }

    private fun engine(
        shell: FakeAtpdShell,
        honkRuntime: HonkRuntimeRepository =
            HonkRuntimeRepository(supervisor = AtpdSupervisorController(shell, AtpdPublisher(shell))),
    ): AndroidProxyEngine {
        val libDir = Files.createTempDirectory("hurge-libs").toFile().apply { deleteOnExit() }
        listOf("libatpd.so", "libhonk_core.so").forEach { name ->
            libDir.resolve(name).apply { writeText(name); deleteOnExit() }
        }
        val publisher = AtpdPublisher(shell)
        return AndroidProxyEngine(
            nativeLibDirProvider = { libDir.absolutePath },
            supervisor = AtpdSupervisorController(shell, publisher),
            publisher = publisher,
            honkRuntime = honkRuntime,
            defaultApiSecretProvider = { Secret },
        )
    }

    private fun state(port: Int) = AppState(honkNativeApiPort = port, honkNativeApiSecret = Secret)

    private fun withHonk(versionStatus: Int, block: (Int) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { exchange ->
            val body = if (exchange.requestURI.path == "/api/v1/version" && versionStatus == 200) {
                """{"api":{"name":"honk-native","major":1,"status":"stable"},"engine":{"name":"honk","version":"0.0.0"}}"""
            } else {
                """{"error":{"code":"unavailable","message":"test"}}"""
            }
            val status = if (exchange.requestURI.path == "/api/v1/version") versionStatus else 404
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            block(server.address.port)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun startFailsFastWhenNativeApiPortIsOccupied() = runBlocking {
        val shell = FakeAtpdShell(apiPort = 9080)
        val publisher = AtpdPublisher(shell)
        val supervisor = AtpdSupervisorController(shell, publisher)
        val runtime = HonkRuntimeRepository(supervisor)
        val engine = AndroidProxyEngine(
            nativeLibDirProvider = { "/data/app/lib/arm64" },
            supervisor = supervisor,
            publisher = publisher,
            honkRuntime = runtime,
            defaultApiSecretProvider = { Secret },
            portInUseChecker = { true },
        )

        val result = runCatching {
            engine.start(
                ProxyEngineStartRequest(
                    appState = AppState(honkNativeApiPort = 9080, honkNativeApiSecret = Secret),
                ),
            )
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("9080"))
        assertEquals(0, shell.count(" start --config"))
        assertEquals(0, shell.publishes)
    }

    /** Answers the root shell scripts issued by [AtpdPublisher] and [AtpdSupervisorController]. */
    private class FakeAtpdShell(
        private val apiPort: Int,
        private val dieOnStart: Boolean = false,
    ) : RootShellGateway {
        private val commands = mutableListOf<String>()
        private var running = false
        var publishes = 0
            private set
        var bootInstalls = 0
            private set

        fun count(fragment: String): Int = synchronized(commands) { commands.count { fragment in it } }

        override suspend fun hasRootAccess(): Boolean = true

        override suspend fun execStreaming(
            command: String,
            options: ShellExecOptions,
            onStdoutLine: (String) -> Unit,
        ): ShellExecResult = error("not used")

        override suspend fun exec(command: String, options: ShellExecOptions): ShellExecResult {
            synchronized(commands) { commands += command }
            val stdout = when {
                command == "id -u" -> "0"
                "status --json" in command -> statusJson()
                "_updated=" in command -> {
                    publishes++
                    "atpd_updated=0\nhonk_updated=0\n"
                }
                "tmp_boot" in command -> {
                    bootInstalls++
                    ""
                }
                " restart --config" in command || " start --config" in command -> {
                    running = !dieOnStart
                    ""
                }
                " stop --config" in command -> {
                    running = false
                    ""
                }
                else -> ""
            }
            return ShellExecResult(errno = 0, stdout = stdout, stderr = "")
        }

        private fun statusJson(): String = """
            {"daemon_running":$running,"core_running":$running,"core_type":"honk","api_port":$apiPort,
             "api_ready":$running,"current_mode":"Rule","mode_list":["Rule","Global","Direct"],"vpn_active":false}
        """.trimIndent()
    }

    private companion object {
        const val Secret = "abcdef0123456789abcdef0123456789"
        const val OtherSecret = "0123456789abcdef0123456789abcdef"
    }
}
