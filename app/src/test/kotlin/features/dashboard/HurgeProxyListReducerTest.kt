// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

import app.AppState
import app.OutboundGroupState
import app.OutboundState
import engine.honk.runtime.HonkGroupMember
import engine.honk.runtime.HonkGroupPolicy
import engine.honk.runtime.HonkGroupSelectionSummary
import engine.honk.runtime.HonkGroupSummary
import engine.honk.runtime.HonkNodeDelay
import engine.network.APP_GLOBAL_SELECTOR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HurgeProxyListReducerTest {

    @Test
    fun onlineStateUsesHonkMembersDirectlyWithoutTagDrift() {
        val appState = AppState(
            outbounds = listOf(
                OutboundState(1, 1, "🇭🇰 香港 01", "vless", "{}"),
                OutboundState(2, 1, "🇯🇵 日本 01", "trojan", "{}"),
            ),
        )
        val liveGroups = listOf(
            HonkGroupSummary(
                id = "grp-proxy",
                name = "Proxy",
                policy = HonkGroupPolicy("selector", "selector"),
                memberCount = 2,
                selection = HonkGroupSelectionSummary(tcpMemberId = "node-uuid-2"),
                members = listOf(
                    HonkGroupMember(id = "node-uuid-1", kind = "node", name = "🇭🇰 香港 01"),
                    HonkGroupMember(id = "node-uuid-2", kind = "node", name = "🇯🇵 日本 01"),
                ),
            ),
            HonkGroupSummary(
                id = "grp-netflix",
                name = "Netflix",
                policy = HonkGroupPolicy("selector", "selector"),
                memberCount = 1,
                selection = HonkGroupSelectionSummary(tcpMemberId = "grp-hk"),
                members = listOf(
                    HonkGroupMember(id = "grp-hk", kind = "group", name = "Hong_Kong"),
                ),
            ),
        )
        val delays = mapOf(
            "node-uuid-1" to HonkNodeDelay(delayMs = 42, updatedAtEpochSeconds = 1_700_000_000L),
        )

        val state = buildHurgeProxiesState(appState, liveGroups, delays)
        val proxyGroup = state.groups.first { it.name == APP_GLOBAL_SELECTOR }
        assertEquals("grp-proxy", proxyGroup.id)
        assertEquals("🇯🇵 日本 01", proxyGroup.now)
        assertEquals(listOf("🇭🇰 香港 01", "🇯🇵 日本 01"), proxyGroup.all)

        val hkNode = state.node("🇭🇰 香港 01")
        assertEquals("node-uuid-1", hkNode.runtimeId)
        assertEquals("vless", hkNode.type)
        assertEquals(42, hkNode.delay)

        val netflixGroup = state.groups.first { it.name == "Netflix" }
        assertEquals("Hong Kong", netflixGroup.now)
        assertEquals("grp-hk", state.node("Hong Kong").runtimeId)
        assertEquals("selector", state.node("Hong Kong").type)
    }

    @Test
    fun offlineStateBuildsDefaultRegionalSelectorsWhenNoCustomSelectorsExist() {
        val appState = AppState(
            outboundGroups = listOf(OutboundGroupState(id = 1, name = "Sub", enabled = true)),
            outbounds = listOf(
                OutboundState(1, 1, "HK 01", "vless", "{}"),
                OutboundState(2, 1, "US 01", "trojan", "{}"),
            ),
        )
        val offline = buildOfflineHurgeProxiesState(appState)
        val displayNames = offline.groups.map { it.displayName }
        assertTrue("Proxy" in displayNames)
        assertTrue("Hong Kong" in displayNames)
        assertTrue("US" in displayNames)
        assertTrue("Netflix" in displayNames)
    }
}
