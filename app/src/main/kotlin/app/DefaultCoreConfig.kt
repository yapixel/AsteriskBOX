// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import engine.network.APP_DIRECT_OUTBOUND
import engine.network.APP_GLOBAL_SELECTOR
import features.resources.BundledRuleSet

internal const val DefaultHurgeLogLevel = "info"

internal val HurgeLogLevels = listOf(
    "trace",
    "debug",
    "info",
    "warn",
    "error",
)

val DefaultHurgeDnsFinal = managedDnsServerTag(2, "proxy")
val DefaultHurgeRouteDefaultDomainResolver = managedDnsServerTag(1, "direct")
const val DefaultHurgeDnsCacheCapacity = ""
const val DefaultHurgeDnsTimeout = "10s"

val DefaultHurgeDnsServers = listOf(
    HurgeDnsServerState(
        id = 1,
        remarks = "direct",
        type = "local",
    ),
    HurgeDnsServerState(
        id = 2,
        remarks = "proxy",
        type = "tls",
        server = "8.8.8.8",
        detour = APP_GLOBAL_SELECTOR,
    ),
)

val DefaultHurgeDnsRules = listOf(
    HurgeDnsRuleState(
        id = 2,
        remarks = "google",
        matches = listOf(
            HurgeDnsRuleMatchState(
                field = "rule_set",
                values = listOf(managedBundledRuleSetTag(BundledRuleSet.GeositeGoogle)),
            ),
        ),
        server = managedDnsServerTag(2, "proxy"),
    ),
    HurgeDnsRuleState(
        id = 3,
        remarks = "china_site",
        matches = listOf(
            HurgeDnsRuleMatchState(
                field = "rule_set",
                values = listOf(managedBundledRuleSetTag(BundledRuleSet.GeositeCn)),
            ),
        ),
        server = managedDnsServerTag(1, "direct"),
    ),
)

val DefaultHurgeRouteRules = listOf(
    HurgeRouteRuleState(
        id = 1,
        remarks = "private_ip",
        ipIsPrivate = true,
        outbound = APP_DIRECT_OUTBOUND,
    ),
    HurgeRouteRuleState(
        id = 2,
        remarks = "block_udp_443",
        network = listOf("udp"),
        port = listOf("443"),
        action = HurgeRouteRuleActionReject,
    ),
    HurgeRouteRuleState(
        id = 3,
        remarks = "google",
        ruleSet = listOf(managedBundledRuleSetTag(BundledRuleSet.GeositeGoogle)),
        outbound = APP_GLOBAL_SELECTOR,
    ),
    HurgeRouteRuleState(
        id = 4,
        remarks = "china_ip_site",
        ruleSet = listOf(
            managedBundledRuleSetTag(BundledRuleSet.GeositeCn),
            managedBundledRuleSetTag(BundledRuleSet.GeoipCn),
        ),
        outbound = APP_DIRECT_OUTBOUND,
    ),
)

val HurgeSnifferProtocols = listOf(
    "http",
    "tls",
    "quic",
    "stun",
    "dns",
    "bittorrent",
    "dtls",
    "ssh",
    "rdp",
    "ntp",
)
val DefaultHurgeSnifferProtocols = listOf("http", "tls", "quic", "stun", "dns", "bittorrent", "dtls", "ssh", "rdp", "ntp")
const val DefaultHurgeSnifferTimeout = "300ms"
