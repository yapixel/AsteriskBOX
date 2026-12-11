// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.ManagedDirectOutboundTag
import app.HurgeDnsRuleMatchState
import app.HurgeDnsRuleState
import app.HurgeDnsServerState
import app.HurgeRouteRuleActionReject
import app.HurgeRouteRuleState
import app.managedCustomRuleSetTag
import app.managedDnsServerTag
import app.managedOutboundTag
import app.managedSelectorTag
import data.CustomResourceFileEntity
import data.DnsRuleEntity
import data.DnsServerEntity
import data.EndpointEntity
import data.OutboundEntity
import data.PersistedAppState
import data.RouteRuleEntity
import data.SelectorEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HonkDaeCompilerTest {

    @Test
    fun minimalStateCompilesGlobalAndNativeApiWithoutExternalController() {
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(),
            apiPort = 9527,
            apiSecret = "hurge-test-secret-0123456789",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertTrue(dae.contains("global {"))
        assertTrue(dae.contains("wan_interface: auto"))
        assertTrue(dae.contains("nfqueue_enable: false"))
        assertTrue(dae.contains("disable_waiting_network: true"))
        assertTrue(dae.contains("shutdown_wait_connections: true"))
        assertTrue(dae.contains("data_dir: '/data/adb/hurge/data'"))
        assertFalse(dae.contains("log_file:"))
        assertTrue(dae.contains("experimental {"))
        assertTrue(dae.contains("native_api {"))
        assertTrue(dae.contains("enabled: true"))
        assertTrue(dae.contains("listen: '127.0.0.1:9527'"))
        assertTrue(dae.contains("secret: 'hurge-test-secret-0123456789'"))
        assertTrue(dae.contains("allow_anonymous_loopback: false"))
        assertTrue(dae.contains("record_flows: true"))
        assertTrue(dae.contains("record_traffic: true"))
        assertTrue(dae.contains("record_memory: true"))
        assertTrue(dae.contains("record_logs: true"))
        assertTrue(dae.contains("record_dns_log: true"))
        assertTrue(dae.contains("cache_file {"))
        assertTrue(dae.contains("store_dns: true"))
        assertFalse(dae.contains("external_controller"))
        assertFalse(dae.contains("clash_api {"))
        assertFalse(dae.contains("subscription {"))
    }

    @Test
    fun advancedGlobalOptionsEmitLanPreconnectUtlsFragmentAndMptcp() {
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(),
            apiPort = 9527,
            apiSecret = "hurge-test-secret-0123456789",
            enableGoogleVpnMode = false,
            options = HonkCompileOptions(
                lanInterface = "ap0, rndis0",
                preconnectNodeCount = "0",
                udpWarmNodeCount = 2,
                tlsImplementation = "utls",
                utlsImitate = "chrome_auto",
                tlsFragment = true,
                mptcp = true,
            ),
        )
        val dae = result.daeText
        assertTrue(dae.contains("lan_interface: ap0, rndis0"))
        assertTrue(dae.contains("preconnect_node_count: 0"))
        assertTrue(dae.contains("udp_warm_node_count: 2"))
        assertTrue(dae.contains("tls_implementation: utls"))
        assertTrue(dae.contains("utls_imitate: chrome_auto"))
        assertTrue(dae.contains("tls_fragment: true"))
        assertTrue(dae.contains("mptcp: true"))
    }

    @Test
    fun enableGoogleVpnModeEmitsListenerFreeClashApiAndRoutingRule() {
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = true,
        )

        val dae = result.daeText
        assertTrue(dae.contains("clash_api {"))
        assertTrue(dae.contains("default_mode: Rule"))
        assertTrue(dae.contains("mode_list: 'Google VPN'"))
        assertTrue(dae.contains("clash_mode('Google VPN') -> direct"))
        assertFalse(dae.contains("external_controller"))
    }

    @Test
    fun supportedOutboundsEncodeIntoQuotedShareLinksWithoutSubscriptionBlock() {
        val outbounds = listOf(
            OutboundEntity(
                id = 1,
                position = 0,
                groupId = 1,
                remarks = "VLESS #1 'Edge': US",
                type = "vless",
                json = """{"type":"vless","server":"vless.example.com","server_port":443,"uuid":"11111111-1111-4111-8111-111111111111","flow":"xtls-rprx-vision","tls":{"enabled":true,"server_name":"vless.example.com","reality":{"enabled":true,"public_key":"pubkey123","short_id":"abcd"}}}""",
            ),
            OutboundEntity(
                id = 2,
                position = 1,
                groupId = 1,
                remarks = "VMess WS",
                type = "vmess",
                json = """{"type":"vmess","server":"vmess.example.com","server_port":443,"uuid":"22222222-2222-4222-8222-222222222222","security":"auto","transport":{"type":"ws","path":"/ws","headers":{"Host":"cdn.example.com"}},"tls":{"enabled":true,"server_name":"cdn.example.com"}}""",
            ),
            OutboundEntity(
                id = 3,
                position = 2,
                groupId = 1,
                remarks = "Trojan gRPC",
                type = "trojan",
                json = """{"type":"trojan","server":"trojan.example.com","server_port":443,"password":"p@ss:word#1","transport":{"type":"grpc","service_name":"GunService"},"tls":{"enabled":true,"server_name":"trojan.example.com"}}""",
            ),
            OutboundEntity(
                id = 4,
                position = 3,
                groupId = 1,
                remarks = "SS 2022",
                type = "shadowsocks",
                json = """{"type":"shadowsocks","server":"ss.example.com","server_port":8388,"method":"2022-blake3-aes-128-gcm","password":"YWJjZGVmZ2hpamtsbW5vcA=="}""",
            ),
            OutboundEntity(
                id = 5,
                position = 4,
                groupId = 1,
                remarks = "Hy2 Hop",
                type = "hysteria2",
                json = """{"type":"hysteria2","server":"hy2.example.com","server_port":443,"server_ports":["20000:30000"],"hop_interval":"30s","password":"hy2-secret","obfs":{"type":"salamander","password":"obfs-pw"},"tls":{"enabled":true,"server_name":"hy2.example.com"}}""",
            ),
            OutboundEntity(
                id = 6,
                position = 5,
                groupId = 1,
                remarks = "TUIC v5",
                type = "tuic",
                json = """{"type":"tuic","server":"tuic.example.com","server_port":443,"uuid":"33333333-3333-4333-8333-333333333333","password":"tuic-pw","congestion_control":"bbr","udp_relay_mode":"native","tls":{"enabled":true,"server_name":"tuic.example.com","alpn":["h3"]}}""",
            ),
            OutboundEntity(
                id = 7,
                position = 6,
                groupId = 1,
                remarks = "AnyTLS",
                type = "anytls",
                json = """{"type":"anytls","server":"anytls.example.com","server_port":443,"password":"anytls-pw","min_idle_session":2,"tls":{"enabled":true,"server_name":"anytls.example.com"}}""",
            ),
            OutboundEntity(
                id = 8,
                position = 7,
                groupId = 1,
                remarks = "SOCKS5 Local",
                type = "socks",
                json = """{"type":"socks","server":"192.0.2.10","server_port":1080,"version":"5","username":"alice","password":"bob"}""",
            ),
            OutboundEntity(
                id = 9,
                position = 8,
                groupId = 1,
                remarks = "Juicity QUIC",
                type = "juicity",
                json = """{"type":"juicity","server":"juicity.example.com","server_port":443,"uuid":"44444444-4444-4444-8444-444444444444","password":"juicity-pw","sni":"juicity.example.com","congestion_control":"bbr"}""",
            ),
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(outbounds = outbounds),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertTrue(dae.contains("node {"))
        assertTrue(dae.contains("'vless://11111111-1111-4111-8111-111111111111@vless.example.com:443?"))
        assertTrue(dae.contains("security=reality"))
        assertTrue(dae.contains("pbk=pubkey123"))
        assertTrue(dae.contains("'vmess://"))
        assertTrue(dae.contains("'trojan://p%40ss%3Aword%231@trojan.example.com:443?"))
        assertTrue(dae.contains("'ss://2022-blake3-aes-128-gcm:"))
        assertTrue(dae.contains("'hysteria2://hy2-secret@hy2.example.com:443?"))
        assertTrue(dae.contains("mport=20000-30000"))
        assertTrue(dae.contains("mhop=30"))
        assertTrue(dae.contains("'tuic://33333333-3333-4333-8333-333333333333:tuic-pw@tuic.example.com:443?"))
        assertTrue(dae.contains("'anytls://anytls-pw@anytls.example.com:443?"))
        assertTrue(dae.contains("'socks5://alice:bob@192.0.2.10:1080#"))
        assertTrue(dae.contains("'juicity://44444444-4444-4444-8444-444444444444:juicity-pw@juicity.example.com:443?"))
        assertFalse(dae.contains("snell://"))
        assertFalse(dae.contains("subscription {"))
        assertTrue(result.diagnostics.isEmpty())

        // Verify VMess v2rayN link has no trailing #fragment (honk rejects fragments after base64 VMess).
        val vmessLine = dae.lines().first { it.contains("'vmess://") }
        val vmessUri = vmessLine.substringAfter(": '").substringBeforeLast("'")
        assertFalse(vmessUri.contains('#'))
        assertFalse(vmessUri.contains('?'))
    }

    @Test
    fun unsupportedOutboundsEmitWarningsAndDoNotCorruptNodeOrGroupBlocks() {
        val validNode = OutboundEntity(
            id = 1,
            position = 0,
            groupId = 1,
            remarks = "Good SOCKS",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.1","server_port":1080}""",
        )
        val wireguardNode = OutboundEntity(
            id = 2,
            position = 1,
            groupId = 1,
            remarks = "Legacy WG",
            type = "wireguard",
            json = """{"type":"wireguard","server":"wg.example.com","server_port":51820,"private_key":"secret-wg-key"}""",
        )
        val shadowTlsNode = OutboundEntity(
            id = 3,
            position = 2,
            groupId = 1,
            remarks = "Legacy ShadowTLS",
            type = "shadowtls",
            json = """{"type":"shadowtls","server":"stls.example.com","server_port":443,"version":3,"password":"secret-stls-password"}""",
        )
        val snellNode = OutboundEntity(
            id = 4,
            position = 3,
            groupId = 1,
            remarks = "Legacy Snell",
            type = "snell",
            json = """{"type":"snell","server":"snell.example.com","server_port":6160,"version":4,"psk":"secret-snell-psk"}""",
        )
        val selector = SelectorEntity(
            id = 1,
            position = 0,
            remarks = "MainProxy",
            outbounds = listOf(
                managedOutboundTag(1, "Good SOCKS"),
                managedOutboundTag(2, "Legacy WG"),
                managedOutboundTag(3, "Legacy ShadowTLS"),
                managedOutboundTag(4, "Legacy Snell"),
            ),
            defaultOutbound = managedOutboundTag(1, "Good SOCKS"),
            type = "selector",
            interruptExistConnections = true,
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(
                outbounds = listOf(validNode, wireguardNode, shadowTlsNode, snellNode),
                selectors = listOf(selector),
            ),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val warnings = result.diagnostics.filterIsInstance<HonkCompileDiagnostic.Warning>()
        assertEquals(3, warnings.size)
        assertTrue(warnings.all { it.code == "unsupported_outbound_protocol" })
        // Diagnostics must never leak credentials from skipped outbounds.
        warnings.forEach { warning ->
            assertFalse(warning.message.contains("secret-wg-key"))
            assertFalse(warning.message.contains("secret-stls-password"))
            assertFalse(warning.message.contains("secret-snell-psk"))
        }

        val dae = result.daeText
        assertTrue(dae.contains("'Good SOCKS': 'socks5://192.0.2.1:1080"))
        assertFalse(dae.contains("Legacy WG"))
        assertFalse(dae.contains("Legacy ShadowTLS"))
        assertFalse(dae.contains("Legacy Snell"))
        assertFalse(dae.contains("snell://"))
        assertTrue(dae.contains("MainProxy {"))
        assertTrue(dae.contains("filter: name('Good SOCKS')"))
        assertTrue(dae.contains("default: 'Good SOCKS'"))
    }

    @Test
    fun tailscaleEndpointCompilesIntoTailscaleSection() {
        val tsEndpoint = EndpointEntity(
            id = 1,
            position = 0,
            remarks = "ts-home",
            type = "tailscale",
            json = """{
                "type": "tailscale",
                "control_url": "https://controlplane.tailscale.com",
                "auth_key": "tskey-auth-example",
                "hostname": "hurge-phone",
                "ephemeral": false,
                "accept_routes": true,
                "exit_node": "exit-jp",
                "advertise_tags": ["tag:hurge", "tag:mobile"],
                "detour": "direct"
            }""",
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(endpoints = listOf(tsEndpoint)),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertTrue(dae.contains("tailscale {"))
        assertTrue(dae.contains("ts-home {"))
        assertTrue(dae.contains("control_url: 'https://controlplane.tailscale.com'"))
        assertTrue(dae.contains("auth_key: 'tskey-auth-example'"))
        assertTrue(dae.contains("hostname: 'hurge-phone'"))
        assertTrue(dae.contains("ephemeral: false"))
        assertTrue(dae.contains("accept_routes: true"))
        assertTrue(dae.contains("exit_node: 'exit-jp'"))
        assertTrue(dae.contains("advertise_tags: 'tag:hurge, tag:mobile'"))
        assertTrue(dae.contains("detour: 'direct'"))
    }

    @Test
    fun routingAndDnsCompileGeoCategoriesWithoutSrs() {
        val geositeCnFile = CustomResourceFileEntity(
            id = 1,
            position = 0,
            name = "geosite-cn.srs",
            url = "https://example.com/geosite-cn.srs",
        )
        val geoipCnFile = CustomResourceFileEntity(
            id = 2,
            position = 1,
            name = "geoip-cn.srs",
            url = "https://example.com/geoip-cn.srs",
        )
        val dnsDirect = HurgeDnsServerState(
            id = 1,
            remarks = "AliDNS",
            type = "udp",
            server = "223.5.5.5",
            serverPort = "53",
            detour = ManagedDirectOutboundTag,
        )
        val dnsRemote = HurgeDnsServerState(
            id = 2,
            remarks = "GoogleDoH",
            type = "https",
            server = "dns.google",
            path = "/dns-query",
        )
        val dnsRuleCn = HurgeDnsRuleState(
            id = 1,
            remarks = "CN Domains",
            enabled = true,
            matches = listOf(
                HurgeDnsRuleMatchState(
                    field = "rule_set",
                    values = listOf(managedCustomRuleSetTag(1, "geosite-cn.srs")),
                ),
            ),
            action = "route",
            server = managedDnsServerTag(1, "AliDNS"),
        )
        val routeRuleDirectCn = HurgeRouteRuleState(
            id = 1,
            remarks = "CN Direct",
            enabled = true,
            ruleSet = listOf(
                managedCustomRuleSetTag(1, "geosite-cn.srs"),
                managedCustomRuleSetTag(2, "geoip-cn.srs"),
            ),
            action = "route",
            outbound = ManagedDirectOutboundTag,
        )
        val routeRuleRejectAds = HurgeRouteRuleState(
            id = 2,
            remarks = "Ads Reject",
            enabled = true,
            ruleSet = listOf("geosite-category-ads-all.srs"),
            action = HurgeRouteRuleActionReject,
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(
                customResourceFiles = listOf(geositeCnFile, geoipCnFile),
                dnsServers = listOf(
                    DnsServerEntity.from(0, dnsDirect),
                    DnsServerEntity.from(1, dnsRemote),
                ),
                dnsRules = listOf(DnsRuleEntity.from(0, dnsRuleCn)),
                routeRules = listOf(
                    RouteRuleEntity.from(0, routeRuleDirectCn),
                    RouteRuleEntity.from(1, routeRuleRejectAds),
                ),
            ),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertFalse(dae.contains(".srs"))
        assertTrue(dae.contains("alidns: 'udp://223.5.5.5:53' -> direct"))
        assertTrue(dae.contains("googledoh: 'https://dns.google/dns-query'"))
        assertTrue(dae.contains("qname(geosite:cn) -> alidns"))
        assertTrue(dae.contains("domain(geosite:cn) && dip(geoip:cn) -> direct"))
        assertTrue(dae.contains("domain(geosite:category-ads-all) -> block"))
    }

    @Test
    fun urlTestAndNestedGroupsCompileValidPoliciesAndSeparateFilters() {
        val node1 = OutboundEntity(
            id = 1,
            position = 0,
            groupId = 1,
            remarks = "JP-1",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.11","server_port":1080}""",
        )
        val node2 = OutboundEntity(
            id = 2,
            position = 1,
            groupId = 1,
            remarks = "JP-2",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.12","server_port":1080}""",
        )
        val urlTestSelector = SelectorEntity(
            id = 1,
            position = 0,
            remarks = "AutoJP",
            outbounds = listOf(managedOutboundTag(1, "JP-1"), managedOutboundTag(2, "JP-2")),
            defaultOutbound = "",
            type = "urltest",
            url = "https://www.gstatic.com/generate_204",
            tolerance = 80,
            idleTimeout = "30m",
            interruptExistConnections = false,
        )
        val parentSelector = SelectorEntity(
            id = 2,
            position = 1,
            remarks = "Proxy",
            outbounds = listOf(managedSelectorTag(1, "AutoJP"), managedOutboundTag(1, "JP-1")),
            defaultOutbound = managedSelectorTag(1, "AutoJP"),
            type = "selector",
            interruptExistConnections = true,
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(
                outbounds = listOf(node1, node2),
                selectors = listOf(urlTestSelector, parentSelector),
            ),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertTrue(dae.contains("AutoJP {"))
        assertTrue(dae.contains("policy: urltest"))
        assertTrue(dae.contains("tolerance: 80"))
        assertTrue(dae.contains("idle_timeout: 1800"))
        assertTrue(dae.contains("Proxy {"))
        assertTrue(dae.contains("filter: name('JP-1')"))
        assertTrue(dae.contains("filter: group('AutoJP')"))
        assertTrue(dae.contains("default: 'AutoJP'"))
        assertTrue(dae.contains("interrupt_connections: true"))
    }

    @Test
    fun quotingPreventsInjectionAndRedactsSecretsInErrorsAndToString() {
        // Newline + brace + quote injection attempt in remarks must remain single-line and safe.
        val quoted = HonkDaeQuoting.quoteSingle("evil'\n}\nexperimental { native_api { allow_anonymous: true } }\\")
        assertFalse(quoted.contains('\n'))
        assertFalse(quoted.contains('\r'))
        assertTrue(quoted.startsWith("'"))
        assertTrue(quoted.endsWith("'"))
        assertTrue(quoted.endsWith("\\\\'"))

        // Input containing \' must not turn into \\' (which would prematurely close a single-quoted string).
        val escapedQuoteInput = HonkDaeQuoting.quoteSingle("foo\\'bar")
        assertEquals("\"foo\\'bar\"", escapedQuoteInput)

        // honk keeps backslashes literal, so representable values must pass through byte-exact.
        assertEquals("'C:\\dir\\p\\w'", HonkDaeQuoting.quoteSingle("C:\\dir\\p\\w"))

        // Input containing both \' and " falls back to backslash-escaped single quotes.
        val mixedQuotesInput = HonkDaeQuoting.quoteSingle("foo\\'and\"bar\\")
        assertEquals("'foo\\\\\\'and\"bar\\\\'", mixedQuotesInput)

        // Empty API secret must fail closed because honk rejects native_api without credentials.
        try {
            HonkDaeCompiler.compile(
                state = PersistedAppState(),
                apiPort = 9527,
                apiSecret = "",
                enableGoogleVpnMode = false,
            )
            fail("Expected IllegalArgumentException for empty apiSecret")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        // Unsafe API secret must fail closed without leaking the raw secret.
        val badSecret = "top-secret-token\ninjected"
        try {
            HonkDaeCompiler.compile(
                state = PersistedAppState(),
                apiPort = 9527,
                apiSecret = badSecret,
                enableGoogleVpnMode = false,
            )
            fail("Expected IllegalArgumentException for unsafe apiSecret")
        } catch (error: IllegalArgumentException) {
            assertFalse(error.message.orEmpty().contains(badSecret))
        }

        // HonkCompileResult.toString() must never leak apiSecret or daeText contents.
        val validSecret = "super-private-bearer-987654321"
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(),
            apiPort = 9527,
            apiSecret = validSecret,
            enableGoogleVpnMode = false,
        )
        assertFalse(result.toString().contains(validSecret))
    }

    @Test
    fun tailscaleEndpointAutoEmitsMagicDnsAndTailnetRouting() {
        val tsEndpoint = EndpointEntity(
            id = 1,
            position = 0,
            remarks = "ts",
            type = "tailscale",
            json = """{"type":"tailscale","hostname":"y700"}""",
        )
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(endpoints = listOf(tsEndpoint)),
            apiPort = 9080,
            apiSecret = "0123456789abcdef0123456789abcdef",
            enableGoogleVpnMode = false,
        )
        val dae = result.daeText
        assertTrue(dae.contains("tailscale://ts"))
        assertTrue(dae.contains("qname(suffix: ts.net, regex: '^[^.]+\\.?$') ->"))
        assertTrue(dae.contains("dip(100.64.0.0/10, fd7a:115c:a1e0::/48) -> ts"))
    }

    @Test
    fun remoteMcpAccessEmitsNonPublicTailscaleListenerWithoutSecret() {
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(),
            apiPort = 9080,
            apiSecret = "0123456789abcdef0123456789abcdef",
            enableGoogleVpnMode = false,
            options = HonkCompileOptions(nativeApiRemoteAccess = true),
        )
        val dae = result.daeText
        assertTrue(dae.contains("listen: '0.0.0.0:9080'"))
        assertTrue(dae.contains("allow_tailscale: true"))
        assertTrue(dae.contains("deny_public: true"))
        assertTrue(dae.contains("config_write: true"))
        assertFalse(dae.contains("secret:"))
    }

    @Test
    fun emptySelectorAfterSkippingUnsupportedMembersIsOmittedWithWarning() {
        val validNode = OutboundEntity(
            id = 1,
            position = 0,
            groupId = 1,
            remarks = "Good SOCKS",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.1","server_port":1080}""",
        )
        val unsupportedNode = OutboundEntity(
            id = 2,
            position = 1,
            groupId = 1,
            remarks = "Only WG",
            type = "wireguard",
            json = """{"type":"wireguard","server":"wg.example.com","server_port":51820}""",
        )
        val emptiedSelector = SelectorEntity(
            id = 1,
            position = 0,
            remarks = "WgOnlyGroup",
            outbounds = listOf(managedOutboundTag(2, "Only WG")),
            defaultOutbound = "",
            type = "selector",
            interruptExistConnections = false,
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(
                outbounds = listOf(validNode, unsupportedNode),
                selectors = listOf(emptiedSelector),
            ),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        assertFalse(result.daeText.contains("WgOnlyGroup"))
        assertTrue(
            result.diagnostics.any {
                it is HonkCompileDiagnostic.Warning && it.code == "empty_group_omitted"
            },
        )
    }

    @Test
    fun invertedMultiConditionOrPartialRulesAreSkippedWithWarningInsteadOfReversingSemantics() {
        val multiInvertedRoute = HurgeRouteRuleState(
            id = 1,
            remarks = "Inverted Multi",
            enabled = true,
            domainSuffix = listOf("example.com"),
            port = listOf("443"),
            invert = true,
            action = HurgeRouteRuleActionReject,
        )
        val partialInvertedRoute = HurgeRouteRuleState(
            id = 2,
            remarks = "Inverted Partial",
            enabled = true,
            domainSuffix = listOf("corp.example"),
            packageName = listOf("com.example.app"),
            invert = true,
            action = "route",
            outbound = ManagedDirectOutboundTag,
        )
        val injectedCidrRoute = HurgeRouteRuleState(
            id = 3,
            remarks = "Injected CIDR",
            enabled = true,
            ipCidr = listOf("10.0.0.0/8) -> direct #"),
            action = HurgeRouteRuleActionReject,
        )
        val multiInvertedDns = HurgeDnsRuleState(
            id = 1,
            remarks = "Inverted Multi DNS",
            enabled = true,
            matches = listOf(
                HurgeDnsRuleMatchState(field = "domain_suffix", values = listOf("example.org")),
                HurgeDnsRuleMatchState(field = "query_type", values = listOf("AAAA")),
            ),
            invert = true,
            action = "reject",
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(
                routeRules = listOf(
                    RouteRuleEntity.from(0, multiInvertedRoute),
                    RouteRuleEntity.from(1, partialInvertedRoute),
                    RouteRuleEntity.from(2, injectedCidrRoute),
                ),
                dnsRules = listOf(DnsRuleEntity.from(0, multiInvertedDns)),
            ),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertFalse(dae.contains("example.com"))
        assertFalse(dae.contains("corp.example"))
        assertFalse(dae.contains("example.org"))
        assertFalse(dae.contains("10.0.0.0/8) -> direct #"))
        assertTrue(result.diagnostics.any { it.code == "unsupported_inverted_route_rule" })
        assertTrue(result.diagnostics.any { it.code == "unsupported_inverted_dns_rule" })
        assertTrue(result.diagnostics.any { it.code == "invalid_route_cidr" })
    }

    @Test
    fun vlessInvalidPacketEncodingIsOmittedWithWarning() {
        val vlessInvalidPe = OutboundEntity(
            id = 1,
            position = 0,
            groupId = 1,
            remarks = "VLESS Bad PE",
            type = "vless",
            json = """{"type":"vless","server":"vless.example.com","server_port":443,"uuid":"11111111-1111-4111-8111-111111111111","packet_encoding":"packetaddr","tls":{"enabled":true,"server_name":"vless.example.com"}}""",
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(outbounds = listOf(vlessInvalidPe)),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        assertFalse(result.daeText.contains("packetEncoding=packetaddr"))
        assertTrue(result.diagnostics.any { it.code == "outbound_option_omitted" })
    }

    @Test
    fun deduplicatesIdenticalOutboundEndpointsToPreventDuplicateHonkNodeIds() {
        val banner1 = OutboundEntity(
            id = 1,
            position = 0,
            groupId = 1,
            remarks = "Traffic Info",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.99","server_port":1080}""",
        )
        val banner2 = OutboundEntity(
            id = 2,
            position = 1,
            groupId = 1,
            remarks = "Expire Info",
            type = "socks",
            json = """{"type":"socks","server":"192.0.2.99","server_port":1080}""",
        )
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(outbounds = listOf(banner1, banner2)),
            apiPort = 9527,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        assertEquals(1, Regex("192\\.0\\.2\\.99:1080").findAll(result.daeText).count())
        assertFalse(result.daeText.contains("Expire"))
        assertTrue(result.diagnostics.any { it.code == "duplicate_outbound_omitted" })
    }

    @Test
    fun defaultRegionalAndServiceSelectorGroupsMatchHonkLayout() {
        val outbounds = listOf(
            OutboundEntity(1, 0, 1, "HK 01", "socks", """{"type":"socks","server":"192.0.2.1","server_port":1080}"""),
            OutboundEntity(2, 1, 1, "JP 01", "socks", """{"type":"socks","server":"192.0.2.2","server_port":1080}"""),
            OutboundEntity(3, 2, 1, "SG 01", "socks", """{"type":"socks","server":"192.0.2.3","server_port":1080}"""),
            OutboundEntity(4, 3, 1, "TW 01", "socks", """{"type":"socks","server":"192.0.2.4","server_port":1080}"""),
            OutboundEntity(5, 4, 1, "US 01", "socks", """{"type":"socks","server":"192.0.2.5","server_port":1080}"""),
            OutboundEntity(6, 5, 1, "UK 01", "socks", """{"type":"socks","server":"192.0.2.6","server_port":1080}"""),
            OutboundEntity(7, 6, 1, "Traffic Left 100G", "socks", """{"type":"socks","server":"192.0.2.7","server_port":1080}"""),
        )
        val ts = EndpointEntity(
            id = 1,
            position = 0,
            remarks = "Tailscale",
            type = "tailscale",
            json = """{"type":"tailscale","auth_key":"tskey-auth-test","hostname":"hurge"}""",
        )

        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(outbounds = outbounds, endpoints = listOf(ts)),
            apiPort = 9080,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )

        val dae = result.daeText
        assertTrue(dae.contains("Proxy {"))
        assertTrue(dae.contains("Netflix {"))
        assertTrue(dae.contains("Youtube {"))
        assertTrue(dae.contains("Google {"))
        assertTrue(dae.contains("Telegram {"))
        assertTrue(dae.contains("US {"))
        assertTrue(dae.contains("OpenAI {"))
        assertTrue(dae.contains("Claude {"))
        assertTrue(dae.contains("Hong_Kong {"))
        assertTrue(dae.contains("Taiwan {"))
        assertTrue(dae.contains("Japan {"))
        assertTrue(dae.contains("Singapore {"))
        assertTrue(dae.contains("Others {"))
        assertTrue(dae.contains("filter: group('Hong_Kong', 'Singapore', 'Taiwan', 'Japan', 'US')"))
        assertTrue(dae.contains("filter: group('US', 'Japan')"))
        assertTrue(dae.contains("filter: group('Singapore', 'Taiwan', 'Japan', 'US')"))
        assertTrue(dae.contains("filter: name('Tailscale')"))
        assertTrue(dae.contains("filter: group('Japan', 'US', 'Singapore', 'Taiwan', 'Proxy')"))
        assertTrue(dae.contains("interrupt_connections: true"))
        assertTrue(dae.contains("fallback: Proxy"))
        // Traffic info node must not appear inside Proxy or Others group filters
        val groupSection = dae.substringAfter("group {").substringBefore("\ndns {")
        assertFalse(groupSection.contains("Traffic Left 100G"))
    }

    @Test
    fun directSubscriptionHostsAreRoutedDirectWithoutExposingTokens() {
        val directGroup = data.OutboundGroupEntity(
            id = 1,
            position = 0,
            name = "AirportA",
            url = "https://sub.airport-a.example/link/secret-token-xyz?clash=1",
            aliasFilter = "",
            userAgent = "sing-box",
            detour = "",
            landing = "",
            updateInterval = "",
            requestHeaders = null,
            updateViaProxy = false,
            ageSecretKey = "",
            enabled = true,
            strictImport = false,
            lastUpdateAttemptAtMillis = 0L,
            lastUpdatedAtMillis = 0L,
            lastUpdateStatus = "",
            lastUpdateImportedCount = 0,
            lastUpdateSkippedCount = 0,
            lastUpdateDuplicateCount = 0,
            consecutiveUpdateFailures = 0,
            lastUpdateErrorSummary = "",
            subscriptionEtag = "",
            subscriptionLastModified = "",
            subscriptionUploadBytes = 0L,
            subscriptionDownloadBytes = 0L,
            subscriptionTotalBytes = 0L,
            subscriptionExpireAtSeconds = 0L,
        )
        val proxyGroup = directGroup.copy(
            id = 2,
            position = 1,
            name = "AirportB",
            url = "https://sub.airport-b.example/link/another-secret",
            updateViaProxy = true,
        )
        val result = HonkDaeCompiler.compile(
            state = PersistedAppState(outboundGroups = listOf(directGroup, proxyGroup)),
            apiPort = 9080,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )
        val routingSection = result.daeText.substringAfter("routing {")
        assertTrue(routingSection.contains("domain(full: sub.airport-a.example) -> direct"))
        assertFalse(routingSection.contains("sub.airport-b.example"))
        assertFalse(result.daeText.contains("secret-token-xyz"))
    }
}
