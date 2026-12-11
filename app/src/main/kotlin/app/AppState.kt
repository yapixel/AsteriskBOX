// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import app.modes.ColorModeSystem
import app.modes.LanguageModeSystem
import app.modes.MainSwitchLocationNavigationBar
import app.modes.NavigationBarStyleClassic
import app.modes.NetworkActivityStyleDotted
import app.modes.OutboundListLayoutAuto
import app.modes.OutboundListSortDefault
import app.modes.ProxyAppListModeGlobal
import app.modes.RunModeEbpf
import app.modes.HurgeModeRule
import app.modes.HurgeProxyGroupLayoutTabs
import app.modes.HurgeProxyLayoutAuto
import app.modes.HurgeProxySortDefault
import features.resources.ResourceFileSourceDefault
import features.settings.DefaultConnectionTestConcurrent
import features.settings.DefaultConnectionTestIgnoreHandshakeTime
import features.settings.DefaultConnectionTestTimeoutMillis
import features.settings.DefaultConnectionTestUnifiedDelay
import features.settings.DefaultConnectionTestUrl
import features.settings.servicecontrol.ServiceControlSettings
import features.dns.withIpv4FakeIpSettings

data class AppState(
    val colorMode: Int = ColorModeSystem,
    val languageMode: Int = LanguageModeSystem,
    val seedIndex: Int = 0,
    val networkActivityStyle: Int = NetworkActivityStyleDotted,
    val hideRecentTasks: Boolean = false,
    val allowScreenshots: Boolean = true,
    val hideLauncherIcon: Boolean = false,
    val autoHideNavigationBar: Boolean = false,
    val navigationBarStyle: Int = NavigationBarStyleClassic,
    val mainSwitchLocation: Int = MainSwitchLocationNavigationBar,

    val outboundGroups: List<OutboundGroupState> = emptyList(),
    val nextOutboundGroupId: Int = 1,
    val outbounds: List<OutboundState> = emptyList(),
    val nextOutboundId: Int = 1,
    val outboundListLayout: Int = OutboundListLayoutAuto,
    val outboundListSort: Int = OutboundListSortDefault,
    val endpoints: List<HurgeEndpointState> = emptyList(),
    val nextEndpointId: Int = 1,
    val selectors: List<HurgeSelectorState> = emptyList(),
    val nextSelectorId: Int = 1,
    val selectorSelections: Map<String, String> = emptyMap(),
    val routeAutoDetectInterface: Boolean = true,
    val routeOverrideAndroidVpn: Boolean = false,
    val routeDefaultNetworkStrategy: String = "",
    val routeDefaultNetworkTypes: List<String> = emptyList(),
    val routeDefaultFallbackNetworkTypes: List<String> = emptyList(),
    val routeDefaultFallbackDelay: String = "",
    val routeFindProcess: Boolean = true,
    val routeFinal: String = "",
    val routeRules: List<HurgeRouteRuleState> = DefaultHurgeRouteRules,
    val nextRouteRuleId: Int =
        (DefaultHurgeRouteRules.maxOfOrNull(HurgeRouteRuleState::id) ?: 0) + 1,
    val runMode: Int = RunModeEbpf,
    val hurgeMode: Int = HurgeModeRule,
    val hurgeProxyLayout: Int = HurgeProxyLayoutAuto,
    val hurgeProxyGroupLayout: Int = HurgeProxyGroupLayoutTabs,
    val hurgeProxySort: Int = HurgeProxySortDefault,
    val honkNativeApiPort: Int = DefaultHonkNativeApiPort,
    val honkNativeApiSecret: String = "",
    val honkNativeApiRemoteAccess: Boolean = false,
    val atpdVpnAutoMode: Boolean = true,
    val atpdVpnTargetMode: String = DefaultAtpdVpnTargetMode,
    val atpdVpnFallbackMode: String = DefaultAtpdVpnFallbackMode,
    val atpdVpnBypassRoutes: List<String> = emptyList(),
    val atpdTcpCongestion: String = DefaultAtpdTcpCongestion,
    val honkDialMode: String = DefaultHonkDialMode,
    val honkWanInterface: String = DefaultHonkWanInterface,
    val honkLanInterface: String = "",
    val honkDisableWaitingNetwork: Boolean = true,
    val honkShutdownWaitConnections: Boolean = true,
    val honkPreconnectNodeCount: String = "auto",
    val honkTlsImplementation: String = "tls",
    val honkUtlsImitate: String = "chrome_auto",
    val honkTlsFragment: Boolean = false,
    val honkMptcp: Boolean = false,
    val enableLocalDns: Boolean = true,

    val localProxyPort: String = "10810",
    val enableDynamicLocalProxyPort: Boolean = false,
    val localProxyListenAllInterfaces: Boolean = false,
    val localProxyUsername: String = "",
    val localProxyPassword: String = "",

    val proxyRunning: Boolean = false,

    /**
     * The running core was started from a configuration that no longer matches the
     * persisted outbound data, so the service must be restarted to apply it.
     *
     * This models the same gap META closes with its pending-restart profile: group,
     * outbound and subscription edits are committed to the store immediately, but a
     * live sing-box instance keeps the configuration it was launched with. It is
     * intentionally runtime-only (like [proxyRunning]) because a freshly launched core
     * always compiles the current state, which settles the marker on its own.
     */
    val pendingConfigRestart: Boolean = false,

    /** Protocols the core also implements that run through their plugin instead. */
    val pluginProtocols: List<String> = emptyList(),
    val coreLogLevel: String = DefaultHurgeLogLevel,
    val enableBroadcastControl: Boolean = false,
    val enableResourceAutoUpdate: Boolean = false,
    val enableResourceCoreAutoUpdate: Boolean = false,
    val resourceAutoUpdateInterval: String = "24",
    val enableAppAutoUpdateCheck: Boolean = true,
    val resourceFileSource: Int = ResourceFileSourceDefault,
    val customResourceFileGeositeGoogleUrl: String = "",
    val customResourceFileGeositeCnUrl: String = "",
    val customResourceFileGeoipCnUrl: String = "",
    val customResourceFileDirectCidrIpv4Url: String = "",
    val customResourceFileDirectCidrIpv6Url: String = "",
    val customResourceFiles: List<CustomResourceFileState> = emptyList(),
    val bundledRuleSetsInitialized: Boolean = false,
    val nextCustomResourceFileId: Int = 1,
    val enableSniffer: Boolean = true,
    val snifferProtocols: List<String> = DefaultHurgeSnifferProtocols,
    val snifferTimeout: String = DefaultHurgeSnifferTimeout,

    val enableIpv6: Boolean = true,
    val enableIpv6Prefer: Boolean = false,

    val dnsFinal: String = DefaultHurgeDnsFinal,
    val routeDefaultDomainResolver: String = DefaultHurgeRouteDefaultDomainResolver,
    val dnsCacheCapacity: String = DefaultHurgeDnsCacheCapacity,
    val dnsOptimisticCache: Boolean = false,
    val dnsDisableCache: Boolean = false,
    val dnsDisableExpire: Boolean = false,
    val dnsTimeout: String = DefaultHurgeDnsTimeout,
    val enableFakeIp: Boolean = false,
    val dnsFakeIpRange: String = engine.network.DefaultFakeIpIpv4Pool,
    val storeFakeIp: Boolean = true,
    val storeDns: Boolean = false,
    val dnsServers: List<HurgeDnsServerState> = DefaultHurgeDnsServers,
    val nextDnsServerId: Int =
        (DefaultHurgeDnsServers.maxOfOrNull(HurgeDnsServerState::id) ?: 0) + 1,
    val dnsRules: List<HurgeDnsRuleState> = DefaultHurgeDnsRules,
    val nextDnsRuleId: Int =
        (DefaultHurgeDnsRules.maxOfOrNull(HurgeDnsRuleState::id) ?: 0) + 1,

    val enableRootBootScript: Boolean = false,

    val serviceControl: ServiceControlSettings = ServiceControlSettings(),

    val externalInterfaces: List<String> = emptyList(),
    val ignoredInterfaces: List<String> = emptyList(),
    val privateAddressCidrs: List<String> = emptyList(),

    // Global connection-test settings used by the delay test.
    val connectionTestUrl: String = DefaultConnectionTestUrl,
    val connectionTestConcurrent: Int = DefaultConnectionTestConcurrent,
    val connectionTestTimeoutMillis: Int = DefaultConnectionTestTimeoutMillis,
    val connectionTestUnifiedDelay: Boolean = DefaultConnectionTestUnifiedDelay,
    val connectionTestIgnoreHandshakeTime: Boolean = DefaultConnectionTestIgnoreHandshakeTime,

    val proxyAppListMode: Int = ProxyAppListModeGlobal,
    val proxyAppListSelectedApps: List<String> = emptyList(),
) {
    override fun toString(): String {
        val redactedApiSecret = if (honkNativeApiSecret.isEmpty()) "<empty>" else "<redacted>"
        val redactedProxyPass = if (localProxyPassword.isEmpty()) "<empty>" else "<redacted>"
        return "AppState(" +
            "proxyRunning=$proxyRunning, " +
            "hurgeMode=$hurgeMode, " +
            "honkNativeApiPort=$honkNativeApiPort, " +
            "honkNativeApiSecret=$redactedApiSecret, " +
            "localProxyPassword=$redactedProxyPass, " +
            "atpdVpnAutoMode=$atpdVpnAutoMode, " +
            "atpdVpnTargetMode=$atpdVpnTargetMode, " +
            "atpdVpnFallbackMode=$atpdVpnFallbackMode, " +
            "atpdTcpCongestion=$atpdTcpCongestion, " +
            "honkDialMode=$honkDialMode, " +
            "honkWanInterface=$honkWanInterface" +
            ")"
    }
}

val AppState.effectiveLocalDnsEnabled: Boolean
    get() = enableLocalDns

/**
 * Whether [previous] and this state disagree on any field that feeds the compiled
 * outbound section of `config.dae`: the outbound list itself, and each
 * group's identity, name, enablement, detour and landing.
 *
 * Subscription bookkeeping (URL, HWID, user agent, update interval, last-update
 * counters) is deliberately excluded: editing it never changes the running core.
 */
internal fun AppState.outboundConfigChangedFrom(previous: AppState): Boolean {
    if (outboundGroups.size != previous.outboundGroups.size) return true
    // honk compiles outbound remarks and group names into config.dae, so renames are config changes.
    if (outbounds != previous.outbounds) return true
    return outboundGroups.zip(previous.outboundGroups).any { (current, prior) ->
        current.id != prior.id ||
            current.name != prior.name ||
            current.enabled != prior.enabled ||
            current.exposeSelector != prior.exposeSelector ||
            current.detour != prior.detour ||
            current.landing != prior.landing
    }
}

internal fun AppState.runtimeConfigChangedFrom(previous: AppState): Boolean {
    if (outboundConfigChangedFrom(previous)) return true
    if (endpoints != previous.endpoints) return true
    return selectors != previous.selectors ||
        routeFinal != previous.routeFinal ||
        routeDefaultDomainResolver != previous.routeDefaultDomainResolver ||
        routeAutoDetectInterface != previous.routeAutoDetectInterface ||
        routeOverrideAndroidVpn != previous.routeOverrideAndroidVpn ||
        routeDefaultNetworkStrategy != previous.routeDefaultNetworkStrategy ||
        routeDefaultNetworkTypes != previous.routeDefaultNetworkTypes ||
        routeDefaultFallbackNetworkTypes != previous.routeDefaultFallbackNetworkTypes ||
        routeDefaultFallbackDelay != previous.routeDefaultFallbackDelay ||
        routeFindProcess != previous.routeFindProcess ||
        routeRules != previous.routeRules ||
        dnsFinal != previous.dnsFinal ||
        dnsCacheCapacity != previous.dnsCacheCapacity ||
        dnsOptimisticCache != previous.dnsOptimisticCache ||
        dnsDisableCache != previous.dnsDisableCache ||
        dnsDisableExpire != previous.dnsDisableExpire ||
        dnsTimeout != previous.dnsTimeout ||
        enableFakeIp != previous.enableFakeIp ||
        dnsFakeIpRange != previous.dnsFakeIpRange ||
        storeFakeIp != previous.storeFakeIp ||
        storeDns != previous.storeDns ||
        connectionTestUnifiedDelay != previous.connectionTestUnifiedDelay ||
        honkNativeApiPort != previous.honkNativeApiPort ||
        honkNativeApiSecret != previous.honkNativeApiSecret ||
        honkNativeApiRemoteAccess != previous.honkNativeApiRemoteAccess ||
        atpdVpnAutoMode != previous.atpdVpnAutoMode ||
        atpdVpnTargetMode != previous.atpdVpnTargetMode ||
        atpdVpnFallbackMode != previous.atpdVpnFallbackMode ||
        atpdVpnBypassRoutes != previous.atpdVpnBypassRoutes ||
        atpdTcpCongestion != previous.atpdTcpCongestion ||
        honkDialMode != previous.honkDialMode ||
        honkWanInterface != previous.honkWanInterface ||
        honkLanInterface != previous.honkLanInterface ||
        honkDisableWaitingNetwork != previous.honkDisableWaitingNetwork ||
        honkShutdownWaitConnections != previous.honkShutdownWaitConnections ||
        honkPreconnectNodeCount != previous.honkPreconnectNodeCount ||
        honkTlsImplementation != previous.honkTlsImplementation ||
        honkUtlsImitate != previous.honkUtlsImitate ||
        honkTlsFragment != previous.honkTlsFragment ||
        honkMptcp != previous.honkMptcp ||
        coreLogLevel != previous.coreLogLevel ||
        enableIpv6 != previous.enableIpv6 ||
        enableIpv6Prefer != previous.enableIpv6Prefer ||
        connectionTestUrl != previous.connectionTestUrl ||
        dnsServers != previous.dnsServers ||
        dnsRules != previous.dnsRules
}

/** Marks the running core as stale after an outbound-side edit. */
internal fun AppState.withConfigRestartPendingFrom(previous: AppState): AppState {
    if (pendingConfigRestart || !proxyRunning) return this
    if (!outboundConfigChangedFrom(previous)) return this
    return copy(pendingConfigRestart = true)
}

/**
 * Settles [pendingConfigRestart] across state transitions: clears it when the core stops or
 * restarts (since a launch always compiles current state), honors an explicit clear, and sets
 * it whenever a runtime-affecting config field changes while the core stays running.
 */
internal fun AppState.withSettledConfigRestart(previous: AppState): AppState {
    if (!proxyRunning || proxyRunning != previous.proxyRunning) {
        return if (pendingConfigRestart) copy(pendingConfigRestart = false) else this
    }
    if (previous.pendingConfigRestart && !pendingConfigRestart) return this
    if (pendingConfigRestart) return this
    return if (runtimeConfigChangedFrom(previous)) copy(pendingConfigRestart = true) else this
}

val AppState.rootIpv6DataPathEnabled: Boolean
    get() = enableIpv6 || effectiveLocalDnsEnabled

val AppState.effectiveFakeIpEnabled: Boolean
    get() = effectiveLocalDnsEnabled && enableFakeIp

val AppState.requiresGlobalProxyAppMode: Boolean
    get() = false

internal fun AppState.withCompatibleProxyAppListMode(): AppState =
    withIpv4FakeIpSettings()
