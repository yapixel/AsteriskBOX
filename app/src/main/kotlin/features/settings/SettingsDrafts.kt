// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import app.AppState
import app.SingBoxDnsServerState

internal data class DnsSettingsDraft(
    val enableLocalDns: Boolean = true,
    val dnsFinal: String = "",
    val routeDefaultDomainResolver: String = "",
    val dnsCacheCapacity: String = "",
    val dnsOptimisticCache: Boolean = false,
    val dnsDisableCache: Boolean = false,
    val dnsDisableExpire: Boolean = false,
    val dnsTimeout: String = "",
    val enableFakeIp: Boolean = false,
    val dnsFakeIpRange: String = engine.network.DefaultFakeIpIpv4Pool,
    val storeFakeIp: Boolean = true,
    val storeDns: Boolean = false,
    val dnsServers: List<SingBoxDnsServerState> = emptyList(),
    val nextDnsServerId: Int = 1,
    val dnsServerTagReplacements: Map<String, String> = emptyMap(),
    val dnsPreferredByTagReplacements: Map<String, String> = emptyMap(),
)

internal fun AppState.toDnsSettingsDraft(): DnsSettingsDraft {
    return DnsSettingsDraft(
        enableLocalDns = enableLocalDns,
        dnsFinal = dnsFinal,
        routeDefaultDomainResolver = routeDefaultDomainResolver,
        dnsCacheCapacity = dnsCacheCapacity,
        dnsOptimisticCache = dnsOptimisticCache,
        dnsDisableCache = dnsDisableCache,
        dnsDisableExpire = dnsDisableExpire,
        dnsTimeout = dnsTimeout,
        enableFakeIp = enableFakeIp,
        dnsFakeIpRange = dnsFakeIpRange,
        storeFakeIp = storeFakeIp,
        storeDns = storeDns,
        dnsServers = dnsServers,
        nextDnsServerId = nextDnsServerId,
    )
}

