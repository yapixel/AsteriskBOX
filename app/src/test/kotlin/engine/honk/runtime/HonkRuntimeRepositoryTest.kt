// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import com.sun.net.httpserver.HttpServer
import engine.atpd.AtpdSupervisorController
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import system.RootShellGateway
import system.ShellExecOptions
import system.ShellExecResult

class HonkRuntimeRepositoryTest {

    @Test
    fun streamsReconnectWhenTheCoreDropsThemAndStopOnRequest() {
        val eventConnections = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { exchange ->
            if (exchange.requestURI.path == "/api/v1/events") eventConnections.incrementAndGet()
            // An empty stream that ends at once, as when honk restarts.
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repository = HonkRuntimeRepository(
                supervisor = AtpdSupervisorController(NoRootShell),
                initialClient = HonkNativeApiClient(port = server.address.port, secret = "s"),
                streamRetryInitialMillis = 10,
            )
            repository.startStreaming(scope)
            // A second start replaces the first stream instead of leaking it.
            repository.startStreaming(scope)

            val deadline = System.currentTimeMillis() + 5_000
            while (eventConnections.get() < 3 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue("events stream should reconnect", eventConnections.get() >= 3)

            repository.stopStreaming()
            Thread.sleep(300)
            val afterStop = eventConnections.get()
            Thread.sleep(500)
            assertEquals("no stream may keep reconnecting after stop", afterStop, eventConnections.get())
        } finally {
            scope.cancel()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private object NoRootShell : RootShellGateway {
        override suspend fun exec(command: String, options: ShellExecOptions): ShellExecResult = error("not used")

        override suspend fun execStreaming(
            command: String,
            options: ShellExecOptions,
            onStdoutLine: (String) -> Unit,
        ): ShellExecResult = error("not used")

        override suspend fun hasRootAccess(): Boolean = false
    }
}
