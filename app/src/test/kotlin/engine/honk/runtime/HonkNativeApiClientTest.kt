// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.runtime

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HonkNativeApiClientTest {

    @Test
    fun rejectsNonLoopbackHost() {
        try {
            HonkNativeApiClient(host = "192.168.1.10", port = 9527, secret = "s")
            fail("Expected IllegalArgumentException for non-loopback host")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("loopback"))
        }
    }

    @Test
    fun runtimeModeGetAndPutSendBearerAuthAndParseResponse() = withServer { server, port ->
        val seenGetAuth = AtomicReference<String?>()
        val seenPutAuth = AtomicReference<String?>()
        val seenPutBody = AtomicReference<String?>()

        server.createContext("/api/v1/x-honk/runtime/mode") { exchange ->
            when (exchange.requestMethod) {
                "GET" -> {
                    seenGetAuth.set(exchange.requestHeaders.getFirst("Authorization"))
                    respondJson(
                        exchange,
                        200,
                        """{"observed_at":"2026-12-10T04:00:00Z","mode":"Rule","mode_list":["Rule","Global","Direct","Google VPN"]}""",
                    )
                }

                "PUT" -> {
                    seenPutAuth.set(exchange.requestHeaders.getFirst("Authorization"))
                    seenPutBody.set(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
                    respondJson(
                        exchange,
                        200,
                        """{"observed_at":"2026-12-10T04:00:05Z","mode":"Google VPN","mode_list":["Rule","Global","Direct","Google VPN"]}""",
                    )
                }

                else -> respondJson(exchange, 405, """{"error":{"code":"method_not_allowed","message":"Method not allowed"}}""")
            }
        }

        val secret = "hurge-super-secret-token-42"
        val client = HonkNativeApiClient(port = port, secret = secret)

        runBlocking {
            val getResult = client.getMode().getOrThrow()
            assertEquals("Rule", getResult.mode)
            assertEquals(listOf("Rule", "Global", "Direct", "Google VPN"), getResult.modeList)
            assertEquals("Bearer $secret", seenGetAuth.get())

            val putResult = client.setMode("Google VPN").getOrThrow()
            assertEquals("Google VPN", putResult.mode)
            assertEquals("Bearer $secret", seenPutAuth.get())
            assertEquals("""{"mode":"Google VPN"}""", seenPutBody.get())
        }
    }

    @Test
    fun groupsListAndSelectionWorkWithExactHonkSchema() = withServer { server, port ->
        val seenSelectionBody = AtomicReference<String?>()
        val seenSelectionAuth = AtomicReference<String?>()

        server.createContext("/api/v1/groups") { exchange ->
            val path = exchange.requestURI.path
            when {
                exchange.requestMethod == "GET" && path == "/api/v1/groups" -> {
                    respondJson(
                        exchange,
                        200,
                        """
                        [
                          {
                            "id": "grp-1",
                            "name": "proxy",
                            "icon": null,
                            "config_revision": "rev-1",
                            "policy": {"kind": "selector", "native": "selector"},
                            "member_count": 2,
                            "selection": {"tcp_member_id": "node-a", "udp_member_id": "node-a"}
                          }
                        ]
                        """.trimIndent(),
                    )
                }

                exchange.requestMethod == "PUT" && path == "/api/v1/groups/grp-1/selection" -> {
                    seenSelectionAuth.set(exchange.requestHeaders.getFirst("Authorization"))
                    seenSelectionBody.set(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
                    respondJson(
                        exchange,
                        200,
                        """
                        {
                          "group_id": "grp-1",
                          "member_id": "node-b",
                          "network": "both",
                          "source": "runtime",
                          "selection_revision": "inst-1:selection:3",
                          "connections_interrupted": true
                        }
                        """.trimIndent(),
                    )
                }

                else -> respondJson(exchange, 404, """{"error":{"code":"resource_not_found","message":"Not found"}}""")
            }
        }

        val secret = "token-groups-test"
        val client = HonkNativeApiClient(port = port, secret = secret)

        runBlocking {
            val groups = client.getGroups().getOrThrow()
            assertEquals(1, groups.size)
            assertEquals("grp-1", groups[0].id)
            assertEquals("proxy", groups[0].name)
            assertEquals("selector", groups[0].policy.kind)
            assertEquals("node-a", groups[0].selection?.tcpMemberId)

            val selected = client.selectGroupNode("grp-1", "node-b").getOrThrow()
            assertEquals("grp-1", selected.groupId)
            assertEquals("node-b", selected.memberId)
            assertEquals("both", selected.network)
            assertTrue(selected.connectionsInterrupted)
            assertEquals("Bearer $secret", seenSelectionAuth.get())
            assertEquals("""{"member_id":"node-b","network":"both"}""", seenSelectionBody.get())
        }
    }

    @Test
    fun probesAndConnectionsEndpointsMatchHonkWireContract() = withServer { server, port ->
        val seenProbeBody = AtomicReference<String?>()
        val seenDeleteAllQuery = AtomicReference<String?>()

        server.createContext("/api/v1/probes") { exchange ->
            seenProbeBody.set(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            respondJson(
                exchange,
                202,
                """{"operation_id":"op-123","kind":"probe","status":"queued","href":"/api/v1/operations/op-123"}""",
            )
        }

        server.createContext("/api/v1/connections") { exchange ->
            val path = exchange.requestURI.path
            when {
                exchange.requestMethod == "GET" && path == "/api/v1/connections" -> {
                    respondJson(
                        exchange,
                        200,
                        """
                        {
                          "observed_at": "2026-12-10T04:01:00Z",
                          "instance_id": "inst-1",
                          "visibility": "partial",
                          "truncated": false,
                          "tcp": [
                            {
                              "id": "conn-1",
                              "pname": "com.android.chrome",
                              "state": "active",
                              "src": "127.0.0.1:41234",
                              "dst": "1.1.1.1:443",
                              "domain": "example.com",
                              "outbound": "proxy",
                              "chain": ["proxy", "node-a"],
                              "chain_source": "runtime",
                              "observed_by": "userspace",
                              "upload_bytes": "1024",
                              "download_bytes": "4096"
                            }
                          ],
                          "udp": [],
                          "total_tcp": 1,
                          "total_udp": 0
                        }
                        """.trimIndent(),
                    )
                }

                exchange.requestMethod == "DELETE" && path == "/api/v1/connections/conn-1" -> {
                    exchange.sendResponseHeaders(204, -1)
                    exchange.close()
                }

                exchange.requestMethod == "DELETE" && path == "/api/v1/connections" -> {
                    seenDeleteAllQuery.set(exchange.requestURI.rawQuery)
                    respondJson(exchange, 200, """{"closed":3,"skipped":1}""")
                }

                else -> respondJson(exchange, 404, """{"error":{"code":"resource_not_found","message":"Not found"}}""")
            }
        }

        val client = HonkNativeApiClient(port = port, secret = "probe-conn-secret")

        runBlocking {
            val probeOp = client.probeDelay(
                HonkProbeRequest(
                    target = HonkProbeTarget.node("node-uuid-1"),
                    kind = "http",
                    transport = listOf("tcp"),
                    ipVersion = "any",
                    warmth = "cold",
                ),
            ).getOrThrow()
            assertEquals("op-123", probeOp.operationId)
            assertEquals("probe", probeOp.kind)
            assertFalse(seenProbeBody.get().orEmpty().contains("group_id"))
            assertFalse(seenProbeBody.get().orEmpty().contains("timeout_ms"))

            val connections = client.getConnections().getOrThrow()
            assertEquals(1L, connections.totalTcp)
            assertEquals("conn-1", connections.tcp[0].id)
            assertEquals(1024L, connections.tcp[0].uploadBytesLong)
            assertEquals(4096L, connections.tcp[0].downloadBytesLong)

            assertTrue(client.closeConnection("conn-1").isSuccess)

            val bulkClose = client.closeAllConnections().getOrThrow()
            assertEquals("all=true", seenDeleteAllQuery.get())
            assertEquals(3L, bulkClose.closed)
            assertEquals(1L, bulkClose.skipped)
        }
    }

    @Test
    fun sseEventsStreamSendsBearerAuthAndParsesFrames() = withServer { server, port ->
        val seenAuth = AtomicReference<String?>()
        val seenAccept = AtomicReference<String?>()

        server.createContext("/api/v1/events") { exchange ->
            seenAuth.set(exchange.requestHeaders.getFirst("Authorization"))
            seenAccept.set(exchange.requestHeaders.getFirst("Accept"))
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                val payload = buildString {
                    append(": keepalive\n\n")
                    append("id: evt-1\n")
                    append("event: stream.ready\n")
                    append("data: {\"instance_id\":\"inst-1\"}\n\n")
                    append("id: evt-2\n")
                    append("event: runtime.updated\n")
                    append("data: {\"line\":1}\n")
                    append("data: {\"line\":2}\n\n")
                }
                out.write(payload.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        }

        val secret = "sse-secret-99"
        val client = HonkNativeApiClient(port = port, secret = secret)

        runBlocking {
            val frames = client.streamEvents().take(2).toList()
            assertEquals("Bearer $secret", seenAuth.get())
            assertEquals("text/event-stream", seenAccept.get())

            assertEquals(2, frames.size)
            assertEquals("stream.ready", frames[0].event)
            assertEquals("evt-1", frames[0].id)
            assertEquals("""{"instance_id":"inst-1"}""", frames[0].data)

            assertEquals("runtime.updated", frames[1].event)
            assertEquals("evt-2", frames[1].id)
            assertEquals("{\"line\":1}\n{\"line\":2}", frames[1].data)
        }
    }

    @Test
    fun maps401And503ToTypedErrorsWithoutLeakingSecret() = withServer { server, port ->
        val secret = "ultra-sensitive-bearer-secret-xyz"

        server.createContext("/api/v1/version") { exchange ->
            respondJson(
                exchange,
                401,
                """{"error":{"code":"authentication_required","message":"Bad token $secret"},"request_id":"req-401"}""",
            )
        }
        server.createContext("/api/v1/x-honk/runtime/mode") { exchange ->
            exchange.responseHeaders.add("Retry-After", "3")
            respondJson(
                exchange,
                503,
                """{"error":{"code":"temporarily_unavailable","message":"Engine starting"},"request_id":"req-503"}""",
            )
        }

        val client = HonkNativeApiClient(port = port, secret = secret)
        assertFalse(client.toString().contains(secret))

        runBlocking {
            val err401 = client.getVersion().exceptionOrNull()
            assertTrue(err401 is HonkApiError.Unauthorized)
            val unauthorized = err401 as HonkApiError.Unauthorized
            assertEquals(401, unauthorized.statusCode)
            assertEquals("authentication_required", unauthorized.apiCode)
            assertEquals("req-401", unauthorized.requestId)
            assertFalse(unauthorized.message.orEmpty().contains(secret))
            assertFalse(unauthorized.toString().contains(secret))

            val err503 = client.getMode().exceptionOrNull()
            assertTrue(err503 is HonkApiError.ServiceUnavailable)
            val unavailable = err503 as HonkApiError.ServiceUnavailable
            assertEquals(503, unavailable.statusCode)
            assertEquals(3, unavailable.retryAfterSeconds)
            assertEquals("temporarily_unavailable", unavailable.apiCode)
            assertFalse(unavailable.message.orEmpty().contains(secret))
        }
    }

    @Test
    fun enforcesMaxResponseBytesLimit() = withServer { server, port ->
        server.createContext("/api/v1/version") { exchange ->
            val oversized = "x".repeat(4096)
            respondJson(exchange, 200, """{"padding":"$oversized"}""")
        }

        val client = HonkNativeApiClient(
            port = port,
            secret = "cap-secret",
            maxResponseBytes = 512L,
        )

        runBlocking {
            val err = client.getVersion().exceptionOrNull()
            assertTrue(err is HonkApiError.ResponseTooLarge)
            assertEquals(512L, (err as HonkApiError.ResponseTooLarge).limitBytes)
        }
    }

    @Test
    fun repositoryRefreshesStateFlowsFromApiClient() = withServer { server, port ->
        server.createContext("/api/v1/x-honk/runtime/mode") { exchange ->
            respondJson(
                exchange,
                200,
                """{"observed_at":"2026-12-10T04:05:00Z","mode":"Global","mode_list":["Rule","Global","Direct"]}""",
            )
        }
        server.createContext("/api/v1/groups") { exchange ->
            respondJson(
                exchange,
                200,
                """[{"id":"g1","name":"proxy","policy":{"kind":"selector","native":"selector"},"member_count":1}]""",
            )
        }

        val client = HonkNativeApiClient(port = port, secret = "repo-secret")
        val repository = HonkRuntimeRepository(initialClient = client)

        runBlocking {
            assertTrue(repository.setMode("Global").isSuccess)
            assertNotNull(repository.modeState.value)
            assertEquals("Global", repository.modeState.value?.mode)

            assertTrue(repository.refreshGroups().isSuccess)
            assertEquals(1, repository.groups.value.size)
            assertEquals("proxy", repository.groups.value[0].name)
        }
    }

    @Test
    fun probeDelayPollsOperationAndRefreshesNodeDelays() = withServer { server, port ->
        val opPolls = AtomicInteger(0)
        val seenProbeBody = AtomicReference<String?>()

        server.createContext("/api/v1/groups") { exchange ->
            val path = exchange.requestURI.path
            when {
                exchange.requestMethod == "GET" && path == "/api/v1/groups" -> {
                    respondJson(
                        exchange,
                        200,
                        """[{"id":"grp-1","name":"proxy","policy":{"kind":"selector","native":"selector"},"member_count":2}]""",
                    )
                }

                exchange.requestMethod == "GET" && path == "/api/v1/groups/grp-1" -> {
                    respondJson(
                        exchange,
                        200,
                        """{"id":"grp-1","name":"proxy","members":[{"id":"uuid-hk","kind":"node","name":"hk-01"},{"id":"uuid-jp","kind":"node","name":"jp-01"}]}""",
                    )
                }

                else -> respondJson(exchange, 404, """{"error":{"code":"resource_not_found","message":"Not found"}}""")
            }
        }
        server.createContext("/api/v1/probes") { exchange ->
            seenProbeBody.set(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            respondJson(
                exchange,
                202,
                """{"operation_id":"op-probe-1","kind":"probe","status":"queued","href":"/api/v1/operations/op-probe-1"}""",
            )
        }
        server.createContext("/api/v1/operations/op-probe-1") { exchange ->
            val status = if (opPolls.incrementAndGet() == 1) "running" else "succeeded"
            respondJson(
                exchange,
                200,
                """{"id":"op-probe-1","kind":"probe","status":"$status"}""",
            )
        }
        server.createContext("/api/v1/nodes") { exchange ->
            respondJson(
                exchange,
                200,
                """
                {
                  "observed_at": "2026-12-10T04:10:00Z",
                  "nodes": [
                    {
                      "id": "uuid-hk",
                      "name": "hk-01",
                      "protocol": "vless",
                      "health": [
                        {"transport":"tcp","state":"healthy","latency_ms":42.6,"observed_at":"2026-12-10T04:10:00Z","error":null}
                      ]
                    },
                    {
                      "id": "uuid-jp",
                      "name": "jp-01",
                      "protocol": "vless",
                      "health": [
                        {"transport":"tcp","state":"unhealthy","latency_ms":null,"observed_at":"2026-12-10T04:10:00Z","error":"timeout"}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            )
        }

        val client = HonkNativeApiClient(port = port, secret = "delay-secret")
        val repository = HonkRuntimeRepository(initialClient = client)

        runBlocking {
            assertTrue(repository.refreshGroups().isSuccess)
            val accepted = repository.probeDelay(
                HonkProbeRequest(target = HonkProbeTarget.node("hk-01")),
            ).getOrThrow()
            assertEquals("op-probe-1", accepted.operationId)
            assertTrue(seenProbeBody.get().orEmpty().contains(""""node_id":"uuid-hk""""))
            assertTrue(opPolls.get() >= 2)

            val delays = repository.nodeDelays.value
            assertEquals(43, delays["uuid-hk"]?.delayMs)
            assertEquals(43, delays["hk-01"]?.delayMs)
            assertEquals(-1, delays["uuid-jp"]?.delayMs)
            assertEquals(-1, delays["jp-01"]?.delayMs)
        }
    }

    @Test
    fun cancellingSseCollectionUnblocksPendingRead() = withServer { server, port ->
        val release = CountDownLatch(1)
        server.createContext("/api/v1/events") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.flush()
            // Stay silent so the client blocks in a read with no timeout.
            release.await(10, TimeUnit.SECONDS)
            runCatching { exchange.close() }
        }
        val client = HonkNativeApiClient(port = port, secret = "s")
        try {
            runBlocking {
                val job = launch(Dispatchers.Default) { client.streamEvents().collect { } }
                delay(300)
                job.cancel()
                withTimeout(3_000) { job.join() }
            }
        } finally {
            release.countDown()
        }
    }

    private fun withServer(block: (HttpServer, Int) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.start()
        try {
            block(server, server.address.port)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun respondJson(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
