// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package app

import app.effects.activeResumeProbeNodeId
import app.modes.RunModeEbpf
import app.modes.SingBoxModeDirect
import app.modes.SingBoxModeGlobal
import app.modes.SingBoxModeRule
import app.modes.normalizeRunMode
import data.AppPreferenceValue
import data.KeyHonkNativeApiPort
import data.KeyHonkNativeApiSecret
import data.backup.toAppBackupFile
import data.backup.toRestorePreview
import data.preferenceValues
import data.toPersistedAppState
import engine.atpd.AtpConfigCompiler
import engine.atpd.AtpdRuntimeStatus
import engine.honk.config.HonkCompileDiagnostic
import engine.honk.config.HonkDaeCompiler
import engine.honk.runtime.HonkGroupPolicy
import engine.honk.runtime.HonkGroupSelectionSummary
import engine.honk.runtime.HonkGroupSummary
import engine.honk.runtime.HonkRuntimeModeResponse
import features.about.buildAboutIdentityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStateHurgeConfigTest {

    @Test
    fun defaultsAndToStringRedactSecrets() {
        val state = AppState(
            honkNativeApiSecret = "0123456789abcdef0123456789abcdef",
            localProxyPassword = "super-secret-proxy-password",
        )

        assertEquals(9527, state.honkNativeApiPort)
        assertEquals(RunModeEbpf, state.runMode)
        assertTrue(state.atpdVpnAutoMode)
        assertEquals("Google VPN", state.atpdVpnTargetMode)
        assertEquals("Rule", state.atpdVpnFallbackMode)
        assertTrue(state.atpdVpnBypassRoutes.isEmpty())
        assertEquals("auto", state.atpdTcpCongestion)
        assertEquals("domain++", state.honkDialMode)
        assertEquals("auto", state.honkWanInterface)

        val printed = state.toString()
        assertFalse(printed.contains("0123456789abcdef"))
        assertFalse(printed.contains("super-secret-proxy-password"))
        assertTrue(printed.contains("honkNativeApiSecret=<redacted>"))
        assertTrue(printed.contains("localProxyPassword=<redacted>"))
    }

    @Test
    fun appStateMappersProduceValidAtpAndHonkConfigurations() {
        val state = AppState(
            singBoxMode = SingBoxModeGlobal,
            honkNativeApiPort = 9530,
            honkNativeApiSecret = "abcdef0123456789abcdef0123456789",
            atpdVpnAutoMode = false,
            atpdVpnTargetMode = "Google VPN",
            atpdVpnFallbackMode = "Rule",
            atpdVpnBypassRoutes = listOf("10.0.0.0/8"),
            atpdTcpCongestion = "bbr3",
            honkDialMode = "domain+",
            honkWanInterface = "wlan0",
            coreLogLevel = "warning",
            enableIpv6 = false,
        )

        assertEquals("Global", state.honkModeName())
        assertEquals(RunModeEbpf, normalizeRunMode(0))
        assertEquals(RunModeEbpf, normalizeRunMode(3))

        val atpConf = AtpConfigCompiler.compile(state.toAtpConfigSettings())
        assertTrue(atpConf.contains("API_PORT=9530"))
        assertTrue(atpConf.contains("API_SECRET=\"abcdef0123456789abcdef0123456789\""))
        assertTrue(atpConf.contains("VPN_AUTO_MODE=0"))
        assertTrue(atpConf.contains("VPN_BYPASS_ROUTES=\"10.0.0.0/8\""))
        assertTrue(atpConf.contains("TCP_CONGESTION=\"bbr3\""))

        val compiledDae = HonkDaeCompiler.compile(
            state = state.toPersistedAppState(),
            apiPort = state.honkNativeApiPort,
            apiSecret = state.honkNativeApiSecret,
            enableGoogleVpnMode = true,
            options = state.toHonkCompileOptions(),
        )
        assertTrue(
            compiledDae.diagnostics.none { it is HonkCompileDiagnostic.Error },
        )
        assertTrue(compiledDae.daeText.contains("listen: '127.0.0.1:9530'"))
        assertTrue(compiledDae.daeText.contains("wan_interface: wlan0"))
        assertTrue(compiledDae.daeText.contains("log_level: warn"))
        assertTrue(compiledDae.daeText.contains("dial_mode: domain+"))
        assertTrue(compiledDae.daeText.contains("ipversion_prefer: 4"))
    }

    @Test
    fun runtimeConfigChangedFromTracksHurgeSettingsChanges() {
        val base = AppState(honkNativeApiSecret = "abcdef0123456789abcdef0123456789")
        assertFalse(base.runtimeConfigChangedFrom(base))

        assertTrue(base.copy(honkNativeApiPort = 9531).runtimeConfigChangedFrom(base))
        assertTrue(base.copy(atpdVpnAutoMode = false).runtimeConfigChangedFrom(base))
        assertTrue(base.copy(atpdVpnBypassRoutes = listOf("100.64.0.0/10")).runtimeConfigChangedFrom(base))
        assertTrue(base.copy(atpdTcpCongestion = "bbr3").runtimeConfigChangedFrom(base))
        assertTrue(base.copy(honkDialMode = "ip").runtimeConfigChangedFrom(base))
        assertTrue(base.copy(honkWanInterface = "rmnet_data0").runtimeConfigChangedFrom(base))

        // Outbound remarks become config.dae node tags, so a rename must mark the core stale.
        val withNode = base.copy(outbounds = listOf(OutboundState(1, 0, "Tokyo", "vless", "{}")))
        val renamed = withNode.copy(outbounds = listOf(OutboundState(1, 0, "Osaka", "vless", "{}")))
        assertTrue(renamed.runtimeConfigChangedFrom(withNode))
    }

    @Test
    fun preferenceValuesAndBackupRoundtripOmitBlankOrDeviceSecrets() {
        val blankSecretState = AppState(honkNativeApiSecret = "")
        val blankPrefs = blankSecretState.preferenceValues()
        assertFalse(blankPrefs.containsKey(KeyHonkNativeApiSecret))
        assertEquals(AppPreferenceValue.IntValue(9527), blankPrefs[KeyHonkNativeApiPort])

        val fullState = AppState(
            honkNativeApiPort = 9540,
            honkNativeApiSecret = "00112233445566778899aabbccddeeff",
            atpdVpnAutoMode = false,
            atpdVpnTargetMode = "Direct",
            atpdVpnFallbackMode = "Rule",
            atpdVpnBypassRoutes = listOf("192.168.1.0/24"),
            atpdTcpCongestion = "bbr",
            honkDialMode = "domain",
            honkWanInterface = "eth0",
        )
        assertEquals(
            AppPreferenceValue.StringValue("00112233445566778899aabbccddeeff"),
            fullState.preferenceValues()[KeyHonkNativeApiSecret],
        )

        val backup = fullState.toAppBackupFile(
            createdAtMillis = 1L,
            appVersionName = "1.2.5-dev",
            appVersionCode = 1,
        )
        val restored = backup.toRestorePreview().restoredState
        assertEquals(9540, restored.honkNativeApiPort)
        assertEquals("", restored.honkNativeApiSecret)
        assertFalse(restored.atpdVpnAutoMode)
        assertEquals("Direct", restored.atpdVpnTargetMode)
        assertEquals("Rule", restored.atpdVpnFallbackMode)
        assertEquals(listOf("192.168.1.0/24"), restored.atpdVpnBypassRoutes)
        assertEquals("bbr", restored.atpdTcpCongestion)
        assertEquals("domain", restored.honkDialMode)
        assertEquals("eth0", restored.honkWanInterface)
    }

    @Test
    fun activeResumeProbeNodeIdRespectsModeAndVpnBypass() {
        val groups = listOf(
            HonkGroupSummary(
                id = "grp_proxy",
                name = "proxy",
                policy = HonkGroupPolicy(kind = "fixed", native = "fixed(0)"),
                memberCount = 2,
                selection = HonkGroupSelectionSummary(tcpMemberId = "node_jp_1"),
            ),
        )
        val activeStatus = AtpdRuntimeStatus(
            daemonRunning = true,
            coreRunning = true,
            apiReady = true,
            vpnActive = false,
            currentMode = "Rule",
        )

        assertEquals(
            "node_jp_1",
            activeResumeProbeNodeId(
                proxyRunning = true,
                singBoxMode = SingBoxModeRule,
                atpdStatus = activeStatus,
                modeState = HonkRuntimeModeResponse(mode = "Rule"),
                groups = groups,
            ),
        )
        assertNull(
            activeResumeProbeNodeId(
                proxyRunning = true,
                singBoxMode = SingBoxModeDirect,
                atpdStatus = activeStatus,
                modeState = HonkRuntimeModeResponse(mode = "Rule"),
                groups = groups,
            ),
        )
        assertNull(
            activeResumeProbeNodeId(
                proxyRunning = true,
                singBoxMode = SingBoxModeRule,
                atpdStatus = activeStatus.copy(vpnActive = true),
                modeState = HonkRuntimeModeResponse(mode = "Google VPN"),
                groups = groups,
            ),
        )
    }

    @Test
    fun aboutIdentityStateUsesHonkSummary() {
        val identity = buildAboutIdentityState(
            projectName = "Hurge",
            versionName = "1.2.5-dev",
            versionCode = 42,
            honkVersion = "android-arm64-native-api",
        )
        assertEquals("Hurge", identity.projectName)
        assertEquals("v1.2.5-dev (42)", identity.versionLabel)
        assertEquals("honk android-arm64-native-api", identity.runtimeSummary)
    }
}
