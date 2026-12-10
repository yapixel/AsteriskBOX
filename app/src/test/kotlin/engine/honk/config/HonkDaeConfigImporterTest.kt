// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import data.toPersistedAppState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkDaeConfigImporterTest {

    @Test
    fun importsCompleteHonkDaeConfigAndRoundTripsCleanly() = runBlocking {
        val sampleDae = """
            global {
                wan_interface: auto
                dial_mode: domain
            }
            subscription {
                flowercloud: 'https://sub-a.example/link' {
                    interval: 2h
                    route: direct
                }
                ruaue: 'https://sub-b.example/link' {
                    interval: 2h
                    route: Proxy
                }
            }
            node {
                'HK 01': 'socks5://192.0.2.1:1080#HK%2001'
                'JP 01': 'socks5://192.0.2.2:1080#JP%2001'
            }
            tailscale {
                Tailscale {
                    control_url: 'https://headscale.example'
                    auth_key: 'tskey-auth-test'
                    hostname: 'y700'
                    ephemeral: false
                    accept_routes: true
                    exit_node: '100.72.78.122'
                    detour: 'direct'
                }
            }
            dns {
                upstream {
                    ali: 'udp://223.5.5.5:53' -> direct
                    google: 'https://dns.google/dns-query' -> Proxy
                    ts-dns: 'tailscale://Tailscale'
                }
                routing {
                    request {
                        fallback: google
                    }
                }
            }
            group {
                Proxy {
                    filter: subtag('flowercloud', 'ruaue') && name(regex: 'HK|JP') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Hong Kong {
                    filter: subtag('flowercloud', 'ruaue') && name(regex: 'HK')
                    policy: selector
                    interrupt_connections: true
                }
                Claude {
                    filter: name('Tailscale')
                    filter: group('Hong Kong', 'Proxy')
                    policy: selector
                }
            }
            routing {
                dip(100.64.0.0/10) -> Tailscale
                domain(geosite: cn) -> direct
                dip(geoip: private) -> direct(must)
                fallback: Proxy
            }
        """.trimIndent()

        val result = HonkDaeConfigImporter.importFullConfig(sampleDae, AppState())
        assertEquals(2, result.subscriptionsAdded)
        assertEquals(2, result.nodesAdded)
        assertEquals(1, result.endpointsAdded)
        assertEquals(3, result.dnsServersAdded)
        assertEquals(3, result.groupsAdded)
        assertEquals(3, result.rulesAdded)

        val imported = result.updatedState
        assertEquals("domain", imported.honkDialMode)
        val flower = imported.outboundGroups.first { it.name == "flowercloud" }
        val ruaue = imported.outboundGroups.first { it.name == "ruaue" }
        assertFalse(flower.updateViaProxy)
        assertEquals("2h", flower.updateInterval)
        assertTrue(ruaue.updateViaProxy)

        val compiled = HonkDaeCompiler.compile(
            state = imported.toPersistedAppState(),
            apiPort = 9080,
            apiSecret = "secret-token-12345678",
            enableGoogleVpnMode = false,
        )
        assertTrue(compiled.daeText.contains("tailscale {"))
        assertTrue(compiled.daeText.contains("hostname: 'y700'"))
        assertTrue(compiled.daeText.contains("domain(full: sub-a.example) -> direct"))
        assertFalse(compiled.daeText.contains("sub-b.example"))
        assertTrue(compiled.daeText.contains("domain(geosite:cn) -> direct"))
        assertTrue(compiled.daeText.contains("dip(100.64.0.0/10) -> Tailscale"))
    }

    @Test
    fun outboundImportPipelineRejectsDaeConfigInsteadOfParsingUrlsAsHttpProxies() = runBlocking {
        val dae = """
            global {
                tcp_check_url: 'http://cp.cloudflare.com'
            }
            subscription {
                sub1: 'https://sub.example.com/api/v1'
            }
        """.trimIndent()
        assertTrue(HonkDaeConfigImporter.looksLikeDaeConfig(dae))
        assertFalse(HonkDaeConfigImporter.looksLikeDaeConfig("https://user:pass@proxy.example.com:443"))

        val failure = runCatching {
            features.outbound.OutboundImportPipeline.parseOutcome(dae)
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message?.contains("config.dae") == true)
    }

    @Test
    fun routingImporterPreservesParenthesesInsideQuotedDomainRegex() = runBlocking {
        val dae = """
            routing {
                domain(regex: '^(alt[1-8]-)?mtalk\.google\.com$') -> direct
                domain(regex: '^(a|b)\.example\.org$') && dport(443) -> block
            }
        """.trimIndent()
        val imported = HonkDaeRuleImporter.importFromDae(dae, AppState(routeRules = emptyList()))
        assertEquals(2, imported.addedCount)
        assertEquals(
            listOf("""^(alt[1-8]-)?mtalk\.google\.com$"""),
            imported.updatedRules[0].domainRegex,
        )
        assertEquals(
            listOf("""^(a|b)\.example\.org$"""),
            imported.updatedRules[1].domainRegex,
        )
        assertEquals(listOf("443"), imported.updatedRules[1].port)
    }

    @Test
    fun compilerSkipsMalformedPersistedRegexAndGroupImporterPreservesParentheses() = runBlocking {
        val dirtyState = AppState(
            routeRules = listOf(
                app.HurgeRouteRuleState(
                    id = 1,
                    remarks = "broken",
                    domainRegex = listOf("^(alt[1-8]-"),
                    outbound = app.ManagedDirectOutboundTag,
                ),
            ),
        )
        val compiledDirty = HonkDaeCompiler.compile(
            state = dirtyState.toPersistedAppState(),
            apiPort = 9080,
            apiSecret = "secret",
            enableGoogleVpnMode = false,
        )
        assertFalse(compiledDirty.daeText.contains("^(alt[1-8]-"))
        assertTrue(compiledDirty.diagnostics.any { it.code == "invalid_route_regex" })

        val daeWithParens = """
            group {
                'HK (IEPL)' {
                    filter: name(regex: '^(HK|Hong Kong)\s*\(IEPL\)') && !name(regex: '(Expire|Traffic)')
                    policy: selector
                }
            }
            routing {
                domain(regex: '^(alt[1-8]-)?mtalk\.google\.com$') -> direct
                fallback: 'HK (IEPL)'
            }
        """.trimIndent()
        val imported = HonkDaeConfigImporter.importFullConfig(daeWithParens, dirtyState)
        assertEquals(1, imported.groupsAdded)
        assertEquals(1, imported.rulesAdded)
        // Broken persisted rule was pruned during re-import.
        assertEquals(1, imported.updatedState.routeRules.size)
        assertEquals(
            listOf("""^(alt[1-8]-)?mtalk\.google\.com$"""),
            imported.updatedState.routeRules.single().domainRegex,
        )

        val compiledClean = HonkDaeCompiler.compile(
            state = imported.updatedState.toPersistedAppState(),
            apiPort = 9080,
            apiSecret = "secret",
            enableGoogleVpnMode = false,
        )
        assertTrue(compiledClean.diagnostics.none { it is HonkCompileDiagnostic.Error })
        assertTrue(compiledClean.daeText.contains("""regex: '^(alt[1-8]-)?mtalk\.google\.com$'"""))
    }
}
