// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import app.HurgeEndpointState
import app.OutboundState
import data.toPersistedAppState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkDaeGroupImporterTest {

    @Test
    fun seedDefaultGroupsIsIdempotentAndCompilesWithoutRustUnsupportedLookahead() {
        val initial = AppState(
            outbounds = listOf(
                OutboundState(1, 1, "HK 01", "socks", """{"type":"socks","server":"192.0.2.1","server_port":1080}"""),
                OutboundState(2, 1, "JP 01", "socks", """{"type":"socks","server":"192.0.2.2","server_port":1080}"""),
                OutboundState(3, 1, "SG 01", "socks", """{"type":"socks","server":"192.0.2.3","server_port":1080}"""),
                OutboundState(4, 1, "TW 01", "socks", """{"type":"socks","server":"192.0.2.4","server_port":1080}"""),
                OutboundState(5, 1, "US 01", "socks", """{"type":"socks","server":"192.0.2.5","server_port":1080}"""),
                OutboundState(6, 1, "UK 01", "socks", """{"type":"socks","server":"192.0.2.6","server_port":1080}"""),
                OutboundState(7, 1, "Traffic Info", "socks", """{"type":"socks","server":"192.0.2.7","server_port":1080}"""),
            ),
            endpoints = listOf(
                HurgeEndpointState(1, "Tailscale", "tailscale", """{"type":"tailscale","auth_key":"tskey-auth-test","hostname":"hurge"}"""),
            ),
        )

        val first = HonkDaeGroupImporter.seedDefaultGroups(initial)
        assertEquals(13, first.addedCount)
        assertEquals(13, first.updatedSelectors.size)

        val seededState = initial.copy(selectors = first.updatedSelectors)
        val second = HonkDaeGroupImporter.seedDefaultGroups(seededState)
        assertEquals(0, second.addedCount)
        assertEquals(13, second.updatedSelectors.size)

        val compiled = HonkDaeCompiler.compile(
            state = seededState.toPersistedAppState(),
            apiPort = 9080,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )
        val dae = compiled.daeText
        assertTrue(dae.contains("Proxy {"))
        assertTrue(dae.contains("Netflix {"))
        assertTrue(dae.contains("Claude {"))
        assertTrue(dae.contains("Hong Kong {"))
        assertTrue(dae.contains("filter: name('Tailscale')"))
        assertTrue(dae.contains("filter: group('Hong Kong', 'Singapore', 'Taiwan', 'Japan', 'US')"))
        assertFalse(dae.contains("(?!"))
        assertFalse(dae.contains("(?="))
        val groupSection = dae.substringAfter("group {").substringBefore("\ndns {")
        assertFalse(groupSection.contains("Traffic Info"))
    }

    @Test
    fun importFromDaeParsesSpacedGroupNamesSubtagFiltersAndNestedGroups() {
        val sampleDae = """
            global {
                wan_interface: auto
            }
            group {
                # Comment line
                Hong Kong {
                    filter: subtag('flowercloud', 'ruaue') && name(regex: 'HK|香港')
                    policy: selector
                    interrupt_connections: true
                }
                Japan {
                    filter: subtag('flowercloud') && name(regex: 'JP|日本')
                    policy: selector
                    interrupt_connections: true
                }
                Netflix {
                    filter: group('Hong Kong', 'Japan')
                    policy: selector
                }
            }
            routing {
                fallback: Netflix
            }
        """.trimIndent()

        val result = HonkDaeGroupImporter.importFromDae(sampleDae, AppState())
        assertEquals(3, result.addedCount)
        val hk = result.updatedSelectors.first { it.remarks == "Hong Kong" }
        val jp = result.updatedSelectors.first { it.remarks == "Japan" }
        val netflix = result.updatedSelectors.first { it.remarks == "Netflix" }
        assertEquals("HK|香港", hk.nodeNameRegex)
        assertTrue(hk.interruptExistConnections)
        assertEquals(listOf(hk.tag, jp.tag), netflix.outbounds)
    }
}
