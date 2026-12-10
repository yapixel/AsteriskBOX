// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import app.HurgeEndpointState
import app.OutboundState
import data.toPersistedAppState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkDaeRuleImporterTest {

    @Test
    fun seedDefaultRulesLinksToSeededSelectorsAndCompilesCleanly() {
        val base = AppState(
            outbounds = listOf(
                OutboundState(1, 1, "HK 01", "socks", """{"type":"socks","server":"192.0.2.1","server_port":1080}"""),
                OutboundState(2, 1, "JP 01", "socks", """{"type":"socks","server":"192.0.2.2","server_port":1080}"""),
                OutboundState(3, 1, "US 01", "socks", """{"type":"socks","server":"192.0.2.3","server_port":1080}"""),
            ),
            endpoints = listOf(
                HurgeEndpointState(1, "Tailscale", "tailscale", """{"type":"tailscale","auth_key":"tskey-auth-test","hostname":"hurge"}"""),
            ),
        )
        val seededSelectors = HonkDaeGroupImporter.seedDefaultGroups(base).updatedSelectors
        val stateWithSelectors = base.copy(selectors = seededSelectors)

        val first = HonkDaeRuleImporter.seedDefaultRules(stateWithSelectors)
        assertTrue(first.addedCount >= 10)

        val stateWithRules = stateWithSelectors.copy(routeRules = first.updatedRules)
        val second = HonkDaeRuleImporter.seedDefaultRules(stateWithRules)
        assertEquals(0, second.addedCount)

        val compiled = HonkDaeCompiler.compile(
            state = stateWithRules.toPersistedAppState(),
            apiPort = 9080,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )
        val routingSection = compiled.daeText.substringAfter("routing {")
        assertTrue(routingSection.contains("dip(geoip:private) -> direct"))
        assertTrue(routingSection.contains("dip(100.64.0.0/10) -> Tailscale"))
        assertTrue(routingSection.contains("domain(geosite:category-ads-all) -> block"))
        assertTrue(routingSection.contains("domain(geosite:openai) -> OpenAI"))
        assertTrue(routingSection.contains("domain(geosite:anthropic) -> Claude"))
        assertTrue(routingSection.contains("domain(geosite:netflix) -> Netflix"))
        assertTrue(routingSection.contains("domain(geosite:youtube) -> Youtube"))
        assertTrue(routingSection.contains("domain(geosite:google) -> Google"))
        assertTrue(routingSection.contains("domain(geosite:telegram) -> Telegram"))
        assertTrue(routingSection.contains("domain(geosite:cn) -> direct"))
        assertTrue(routingSection.contains("dip(geoip:cn) -> direct"))
    }
}
