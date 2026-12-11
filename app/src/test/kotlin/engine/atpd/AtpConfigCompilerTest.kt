// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AtpConfigCompilerTest {
    @Test
    fun compileDefaultSettingsEmitsExpectedFields() {
        val output = AtpConfigCompiler.compile(AtpConfigSettings())

        assertTrue(output.contains("CORE_TYPE=\"honk\""))
        assertTrue(output.contains("CORE_USER_GROUP=\"root:net_admin\""))
        assertTrue(output.contains("DATA_DIR=\"/data/adb/hurge/data\""))
        assertTrue(output.contains("RUN_DIR=\"/data/adb/hurge/run\""))
        assertTrue(output.contains("LOG_FILE=\"/data/adb/hurge/log/atpd.log\""))
        assertTrue(output.contains("CORE_BIN=\"/data/adb/hurge/bin/honk-core\""))
        assertTrue(output.contains("CORE_CONFIG=\"/data/adb/hurge/config/config.dae\""))
        assertTrue(output.contains("CORE_LOG_FILE=\"/data/adb/hurge/log/honk.log\""))
        assertTrue(output.contains("KSU_PROP_SYNC=0"))
        assertTrue(output.contains("API_HOST=\"127.0.0.1\""))
        assertTrue(output.contains("API_PORT=9080"))
        assertTrue(output.contains("VPN_AUTO_MODE=1"))
        assertTrue(output.contains("VPN_TARGET_MODE=\"Google VPN\""))
        assertTrue(output.contains("VPN_FALLBACK_MODE=\"Rule\""))
        assertTrue(output.contains("TCP_CONGESTION=\"auto\""))
        assertFalse(output.contains("API_SECRET="))
        assertFalse(output.contains("VPN_BYPASS_ROUTES="))
    }

    @Test
    fun compileIncludesSecretAndBypassRoutesWhenConfigured() {
        val output = AtpConfigCompiler.compile(
            AtpConfigSettings(
                apiSecret = "hurge-token-1234",
                vpnAutoMode = false,
                vpnBypassRoutes = listOf("10.0.0.0/8", "fd00::/8"),
                tcpCongestion = TcpCongestionMode.BBR3.configValue,
                ipcTcpPort = 19080,
                ipcSecret = "ipc-token-0123456789",
            ),
        )

        assertTrue(output.contains("API_SECRET=\"hurge-token-1234\""))
        assertTrue(output.contains("VPN_AUTO_MODE=0"))
        assertTrue(output.contains("VPN_BYPASS_ROUTES=\"10.0.0.0/8,fd00::/8\""))
        assertTrue(output.contains("TCP_CONGESTION=\"bbr3\""))
        assertTrue(output.contains("IPC_TCP_PORT=19080"))
        assertTrue(output.contains("IPC_SECRET=\"ipc-token-0123456789\""))
    }

    @Test
    fun compileOmitsTcpIpcWhenSecretShorterThanMinimum() {
        val output = AtpConfigCompiler.compile(
            AtpConfigSettings(
                ipcTcpPort = 19080,
                ipcSecret = "short-secret",
            ),
        )

        assertFalse(output.contains("IPC_TCP_PORT="))
        assertFalse(output.contains("IPC_SECRET="))
    }

    @Test
    fun compileRejectsControlCharactersAndShellMetacharactersInVpnTargetMode() {
        val invalidModes = listOf(
            "Google VPN\nAPI_PORT=1",
            "Google VPN;rm -rf /",
            "Google\$(id)",
            "Google`id`",
            "Google\"VPN",
            "Google'VPN",
            "Google\\VPN",
        )
        invalidModes.forEach { mode ->
            assertThrowsIllegalArgument {
                AtpConfigCompiler.compile(AtpConfigSettings(vpnTargetMode = mode))
            }
        }
    }

    @Test
    fun compileRejectsUnsafeOrInvalidVpnBypassRoutes() {
        val invalidRouteLists = listOf(
            listOf("10.0.0.0/8;id"),
            listOf("10.0.0.0/8\nVPN_AUTO_MODE=0"),
            listOf("10.0.0.0/8`whoami`"),
            listOf("not-a-cidr"),
            listOf("999.0.0.1/24"),
            listOf("10.0.0.0/33"),
        )
        invalidRouteLists.forEach { routes ->
            assertThrowsIllegalArgument {
                AtpConfigCompiler.compile(AtpConfigSettings(vpnBypassRoutes = routes))
            }
        }
    }

    @Test
    fun compileRejectsInvalidPortAndNeverLeaksApiSecretInErrorMessage() {
        assertThrowsIllegalArgument {
            AtpConfigCompiler.compile(AtpConfigSettings(apiPort = 0))
        }
        assertThrowsIllegalArgument {
            AtpConfigCompiler.compile(AtpConfigSettings(apiPort = 65536))
        }

        val secret = "super-secret-value;injected"
        try {
            AtpConfigCompiler.compile(AtpConfigSettings(apiSecret = secret))
            fail("Expected IllegalArgumentException for unsafe API_SECRET")
        } catch (error: IllegalArgumentException) {
            assertFalse(error.message.orEmpty().contains(secret))
        }
    }

    @Test
    fun compileRejectsMoreThanSixteenBypassRoutes() {
        val seventeenRoutes = (1..17).map { "10.0.$it.0/24" }
        assertThrowsIllegalArgument {
            AtpConfigCompiler.compile(AtpConfigSettings(vpnBypassRoutes = seventeenRoutes))
        }

        val maxRoutes = (1..16).map { "10.0.$it.0/24" }
        val output = AtpConfigCompiler.compile(AtpConfigSettings(vpnBypassRoutes = maxRoutes))
        assertTrue(output.contains("VPN_BYPASS_ROUTES="))
    }

    @Test
    fun compileRejectsNonIpv4ApiHost() {
        val invalidHosts = listOf(
            "",
            "localhost",
            "::1",
            "256.0.0.1",
            "01.2.3.4",
            "127.0.0",
            "127.0.0.1.5",
            "127.0.0.1;id",
        )
        invalidHosts.forEach { host ->
            assertThrowsIllegalArgument {
                AtpConfigCompiler.compile(AtpConfigSettings(apiHost = host))
            }
        }
    }

    @Test
    fun settingsToStringRedactsApiSecret() {
        val secret = "my-private-api-secret"
        val rendered = AtpConfigSettings(apiSecret = secret).toString()
        assertFalse(rendered.contains(secret))
        assertTrue(rendered.contains("<redacted>"))
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
