// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtpdStatusParserTest {
    @Test
    fun parseJsonParsesActiveGoogleVpnPayload() {
        val raw = """
            {
              "daemon_running": true,
              "daemon_pid": 1001,
              "core_type": "honk",
              "core_running": true,
              "core_pid": 2002,
              "uptime_sec": 321,
              "api_engine": "honk-native",
              "api_port": 9527,
              "api_ready": true,
              "version": "honk 0.2.0",
              "current_mode": "Google VPN",
              "mode_list": ["Rule", "Global", "Direct", "Google VPN"],
              "vpn_active": true,
              "vpn_interface": "ipsec0",
              "vpn_type": "Google VPN",
              "tcp_congestion": "bbr",
              "uplink_total": 1024,
              "downlink_total": 4096,
              "connections": 7,
              "memory_bytes": 16777216
            }
        """.trimIndent()

        val result = AtpdStatusParser.parseJson(raw)
        assertTrue(result.isSuccess)

        val status = result.getOrThrow()
        assertTrue(status.daemonRunning)
        assertEquals(1001, status.daemonPid)
        assertEquals("honk", status.coreType)
        assertTrue(status.coreRunning)
        assertEquals(2002, status.corePid)
        assertEquals(321L, status.uptimeSec)
        assertEquals("honk-native", status.apiEngine)
        assertEquals(9527, status.apiPort)
        assertTrue(status.apiReady)
        assertEquals("honk 0.2.0", status.version)
        assertEquals("Google VPN", status.currentMode)
        assertEquals(listOf("Rule", "Global", "Direct", "Google VPN"), status.modeList)
        assertTrue(status.vpnActive)
        assertEquals("ipsec0", status.vpnInterface)
        assertEquals("Google VPN", status.vpnType)
        assertEquals("bbr", status.tcpCongestion)
        assertEquals(1024L, status.uplinkTotal)
        assertEquals(4096L, status.downlinkTotal)
        assertEquals(7, status.connections)
        assertEquals(16777216L, status.memoryBytes)
    }

    @Test
    fun parseJsonHandlesStoppedDaemonWithNullOptionalFields() {
        val raw = """
            {
              "daemon_running": false,
              "daemon_pid": null,
              "core_type": "honk",
              "core_running": false,
              "core_pid": null,
              "api_ready": false,
              "version": null,
              "current_mode": null,
              "vpn_active": false,
              "vpn_interface": null,
              "vpn_type": null,
              "tcp_congestion": null
            }
        """.trimIndent()

        val result = AtpdStatusParser.parseJson(raw)
        assertTrue(result.isSuccess)

        val status = result.getOrThrow()
        assertFalse(status.daemonRunning)
        assertNull(status.daemonPid)
        assertFalse(status.coreRunning)
        assertNull(status.corePid)
        assertFalse(status.apiReady)
        assertNull(status.version)
        assertNull(status.currentMode)
        assertFalse(status.vpnActive)
        assertNull(status.vpnInterface)
        assertNull(status.vpnType)
        assertNull(status.tcpCongestion)
    }

    @Test
    fun parseJsonReturnsFailureOnEmptyMalformedOrOfflineOutputWithoutThrowing() {
        val invalidPayloads = listOf(
            "",
            "   \n  ",
            "atpd: daemon is not running",
            "{invalid json",
            "null",
            "[]",
            "{}",
            "{\"core_running\": true}",
        )

        invalidPayloads.forEach { payload ->
            val result = AtpdStatusParser.parseJson(payload)
            assertTrue("Expected failure for payload: '$payload'", result.isFailure)
        }
    }
}
