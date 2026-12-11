// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.AppState
import app.DefaultAtpdVpnFallbackMode
import app.DefaultAtpdVpnTargetMode
import app.DefaultHonkWanInterface
import app.modes.normalizeMainSwitchLocation
import app.modes.normalizeNavigationBarStyle
import app.modes.normalizeNetworkActivityStyle
import app.modes.normalizeRunMode
import app.normalizeAtpdTcpCongestion
import app.normalizeHonkDialMode
import features.settings.servicecontrol.ServiceControlKeyguard
import features.settings.servicecontrol.ServiceControlSchedule
import features.settings.servicecontrol.ServiceControlSettings
import features.settings.servicecontrol.ServiceControlWifi
import features.settings.servicecontrol.ServiceControlWifiRule
import features.settings.servicecontrol.normalizeServiceControlSettings
import features.settings.withNormalizedConnectionTestSettings
import java.security.SecureRandom
import java.util.UUID

internal class AppSettingsPreferences(
    private val preferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE),
    )

    @SuppressLint("UseKtx")
    fun getOrCreateSubscriptionHwid(): String {
        synchronized(SubscriptionHwidLock) {
            preferences.getString(KeySubscriptionHwid, null)
                ?.trim()
                ?.takeIf(String::isNotEmpty)
                ?.let { return it }

            val generated = UUID.randomUUID().toString()
            check(preferences.edit().putString(KeySubscriptionHwid, generated).commit()) {
                "Failed to persist subscription HWID"
            }
            return generated
        }
    }

    @SuppressLint("UseKtx")
    fun getOrCreateHonkNativeApiSecret(): String {
        synchronized(HonkApiSecretLock) {
            preferences.getString(KeyHonkNativeApiSecret, null)
                ?.trim()
                ?.lowercase()
                ?.takeIf(HonkApiSecretRegex::matches)
                ?.let { return it }

            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            val generated = bytes.toHexString()
            check(preferences.edit().putString(KeyHonkNativeApiSecret, generated).commit()) {
                "Failed to persist honk Native API secret"
            }
            return generated
        }
    }

    fun loadHiddenOutboundGroupSelectorIds(): Set<Int> =
        preferences.getStringList(KeyHiddenOutboundGroupSelectorIds, emptyList())
            .mapNotNull(String::toIntOrNull)
            .toSet()

    fun load(): AppState {
        val defaults = AppState()
        val apiSecret = getOrCreateHonkNativeApiSecret()
        return defaults.copy(
            colorMode = preferences.getInt(KeyColorMode, defaults.colorMode),
            networkActivityStyle = normalizeNetworkActivityStyle(
                preferences.getInt(KeyNetworkActivityStyle, defaults.networkActivityStyle),
            ),
            languageMode = preferences.getInt(KeyLanguageMode, defaults.languageMode),
            seedIndex = preferences.getInt(KeySeedIndex, defaults.seedIndex),
            hideRecentTasks = preferences.getBoolean(KeyHideRecentTasks, defaults.hideRecentTasks),
            allowScreenshots = preferences.getBoolean(KeyAllowScreenshots, defaults.allowScreenshots),
            hideLauncherIcon = preferences.getBoolean(KeyHideLauncherIcon, defaults.hideLauncherIcon),
            autoHideNavigationBar = preferences.getBoolean(
                KeyAutoHideNavigationBar,
                defaults.autoHideNavigationBar,
            ),
            navigationBarStyle = normalizeNavigationBarStyle(
                preferences.getInt(KeyNavigationBarStyle, defaults.navigationBarStyle),
            ),
            mainSwitchLocation = normalizeMainSwitchLocation(
                preferences.getInt(KeyMainSwitchLocation, defaults.mainSwitchLocation),
            ),
            outboundListLayout = preferences.getInt(
                KeyOutboundListLayout,
                defaults.outboundListLayout,
            ),
            outboundListSort = preferences.getInt(KeyOutboundListSort, defaults.outboundListSort),
            selectorSelections = preferences.getStringMap(
                KeySelectorSelections,
                defaults.selectorSelections,
            ),
            routeAutoDetectInterface = preferences.getBoolean(
                KeyRouteAutoDetectInterface,
                defaults.routeAutoDetectInterface,
            ),
            routeOverrideAndroidVpn = preferences.getBoolean(
                KeyRouteOverrideAndroidVpn,
                defaults.routeOverrideAndroidVpn,
            ),
            routeDefaultNetworkStrategy = preferences.getString(
                KeyRouteDefaultNetworkStrategy,
                defaults.routeDefaultNetworkStrategy,
            ) ?: defaults.routeDefaultNetworkStrategy,
            routeDefaultNetworkTypes = preferences.getStringList(
                KeyRouteDefaultNetworkTypes,
                defaults.routeDefaultNetworkTypes,
            ),
            routeDefaultFallbackNetworkTypes = preferences.getStringList(
                KeyRouteDefaultFallbackNetworkTypes,
                defaults.routeDefaultFallbackNetworkTypes,
            ),
            routeDefaultFallbackDelay = preferences.getString(
                KeyRouteDefaultFallbackDelay,
                defaults.routeDefaultFallbackDelay,
            ) ?: defaults.routeDefaultFallbackDelay,
            routeFindProcess = preferences.getBoolean(
                KeyRouteFindProcess,
                defaults.routeFindProcess,
            ),
            routeFinal = preferences.getString(KeyRouteFinal, defaults.routeFinal)
                ?: defaults.routeFinal,
            runMode = normalizeRunMode(preferences.getInt(KeyRunMode, defaults.runMode)),
            hurgeMode = preferences.getInt(KeyHurgeMode, defaults.hurgeMode),
            hurgeProxyLayout = preferences.getInt(
                KeyHurgeProxyLayout,
                defaults.hurgeProxyLayout,
            ),
            hurgeProxyGroupLayout = preferences.getInt(
                KeyHurgeProxyGroupLayout,
                defaults.hurgeProxyGroupLayout,
            ),
            hurgeProxySort = preferences.getInt(
                KeyHurgeProxySort,
                defaults.hurgeProxySort,
            ),
            honkNativeApiPort = preferences.getInt(
                KeyHonkNativeApiPort,
                defaults.honkNativeApiPort,
            ).takeIf { it in 1..65535 } ?: defaults.honkNativeApiPort,
            honkNativeApiSecret = apiSecret,
            honkNativeApiRemoteAccess = preferences.getBoolean(
                KeyHonkNativeApiRemoteAccess,
                defaults.honkNativeApiRemoteAccess,
            ),
            atpdVpnAutoMode = preferences.getBoolean(
                KeyAtpdVpnAutoMode,
                defaults.atpdVpnAutoMode,
            ),
            atpdVpnTargetMode = (preferences.getString(
                KeyAtpdVpnTargetMode,
                defaults.atpdVpnTargetMode,
            ) ?: defaults.atpdVpnTargetMode).trim().ifEmpty { DefaultAtpdVpnTargetMode },
            atpdVpnFallbackMode = (preferences.getString(
                KeyAtpdVpnFallbackMode,
                defaults.atpdVpnFallbackMode,
            ) ?: defaults.atpdVpnFallbackMode).trim().ifEmpty { DefaultAtpdVpnFallbackMode },
            atpdVpnBypassRoutes = preferences.getStringList(
                KeyAtpdVpnBypassRoutes,
                defaults.atpdVpnBypassRoutes,
            ),
            atpdTcpCongestion = normalizeAtpdTcpCongestion(
                preferences.getString(KeyAtpdTcpCongestion, defaults.atpdTcpCongestion)
                    ?: defaults.atpdTcpCongestion,
            ),
            honkDialMode = normalizeHonkDialMode(
                preferences.getString(KeyHonkDialMode, defaults.honkDialMode)
                    ?: defaults.honkDialMode,
            ),
            honkWanInterface = (preferences.getString(
                KeyHonkWanInterface,
                defaults.honkWanInterface,
            ) ?: defaults.honkWanInterface).trim().ifEmpty { DefaultHonkWanInterface },
            honkLanInterface = (preferences.getString(
                KeyHonkLanInterface,
                defaults.honkLanInterface,
            ) ?: defaults.honkLanInterface).trim(),
            honkDisableWaitingNetwork = preferences.getBoolean(
                KeyHonkDisableWaitingNetwork,
                defaults.honkDisableWaitingNetwork,
            ),
            honkShutdownWaitConnections = preferences.getBoolean(
                KeyHonkShutdownWaitConnections,
                defaults.honkShutdownWaitConnections,
            ),
            honkPreconnectNodeCount = (preferences.getString(
                KeyHonkPreconnectNodeCount,
                defaults.honkPreconnectNodeCount,
            ) ?: defaults.honkPreconnectNodeCount).trim().ifEmpty { "auto" },
            honkTlsImplementation = (preferences.getString(
                KeyHonkTlsImplementation,
                defaults.honkTlsImplementation,
            ) ?: defaults.honkTlsImplementation).trim().ifEmpty { "tls" },
            honkUtlsImitate = (preferences.getString(
                KeyHonkUtlsImitate,
                defaults.honkUtlsImitate,
            ) ?: defaults.honkUtlsImitate).trim().ifEmpty { "chrome_auto" },
            honkTlsFragment = preferences.getBoolean(
                KeyHonkTlsFragment,
                defaults.honkTlsFragment,
            ),
            honkMptcp = preferences.getBoolean(
                KeyHonkMptcp,
                defaults.honkMptcp,
            ),
            enableLocalDns = preferences.getBoolean(KeyEnableLocalDns, defaults.enableLocalDns),
            localProxyPort = preferences.getString(KeyLocalProxyPort, defaults.localProxyPort)
                ?: defaults.localProxyPort,
            enableDynamicLocalProxyPort = preferences.getBoolean(
                KeyEnableDynamicLocalProxyPort,
                defaults.enableDynamicLocalProxyPort,
            ),
            localProxyListenAllInterfaces = preferences.getBoolean(
                KeyLocalProxyListenAllInterfaces,
                defaults.localProxyListenAllInterfaces,
            ),
            localProxyUsername = preferences.getString(
                KeyLocalProxyUsername,
                defaults.localProxyUsername,
            ) ?: defaults.localProxyUsername,
            localProxyPassword = preferences.getString(
                KeyLocalProxyPassword,
                defaults.localProxyPassword,
            ) ?: defaults.localProxyPassword,
            pluginProtocols = preferences.getStringList(KeyPluginProtocols, defaults.pluginProtocols),
            coreLogLevel = preferences.getString(KeyCoreLogLevel, defaults.coreLogLevel)
                ?: defaults.coreLogLevel,
            enableBroadcastControl = preferences.getBoolean(
                KeyEnableBroadcastControl,
                defaults.enableBroadcastControl,
            ),
            enableResourceAutoUpdate = preferences.getBoolean(
                KeyEnableResourceAutoUpdate,
                defaults.enableResourceAutoUpdate,
            ),
            enableResourceCoreAutoUpdate = preferences.getBoolean(
                KeyEnableResourceCoreAutoUpdate,
                defaults.enableResourceCoreAutoUpdate,
            ),
            resourceAutoUpdateInterval = preferences.getString(
                KeyResourceAutoUpdateInterval,
                defaults.resourceAutoUpdateInterval,
            ) ?: defaults.resourceAutoUpdateInterval,
            enableAppAutoUpdateCheck = preferences.getBoolean(
                KeyEnableAppAutoUpdateCheck,
                defaults.enableAppAutoUpdateCheck,
            ),
            resourceFileSource = preferences.getInt(
                KeyResourceFileSource,
                defaults.resourceFileSource,
            ),
            customResourceFileGeositeGoogleUrl = preferences.getString(
                KeyCustomResourceFileGeositeGoogleUrl,
                defaults.customResourceFileGeositeGoogleUrl,
            ) ?: defaults.customResourceFileGeositeGoogleUrl,
            customResourceFileGeositeCnUrl = preferences.getString(
                KeyCustomResourceFileGeositeCnUrl,
                defaults.customResourceFileGeositeCnUrl,
            ) ?: defaults.customResourceFileGeositeCnUrl,
            customResourceFileGeoipCnUrl = preferences.getString(
                KeyCustomResourceFileGeoipCnUrl,
                defaults.customResourceFileGeoipCnUrl,
            ) ?: defaults.customResourceFileGeoipCnUrl,
            customResourceFileDirectCidrIpv4Url = preferences.getString(
                KeyCustomResourceFileDirectCidrIpv4Url,
                defaults.customResourceFileDirectCidrIpv4Url,
            ) ?: defaults.customResourceFileDirectCidrIpv4Url,
            customResourceFileDirectCidrIpv6Url = preferences.getString(
                KeyCustomResourceFileDirectCidrIpv6Url,
                defaults.customResourceFileDirectCidrIpv6Url,
            ) ?: defaults.customResourceFileDirectCidrIpv6Url,
            enableSniffer = preferences.getBoolean(KeyEnableSniffer, defaults.enableSniffer),
            snifferProtocols = preferences.getStringList(
                KeySnifferProtocols,
                defaults.snifferProtocols,
            ),
            snifferTimeout = preferences.getString(KeySnifferTimeout, defaults.snifferTimeout)
                ?: defaults.snifferTimeout,
            enableIpv6 = preferences.getBoolean(KeyEnableIpv6, defaults.enableIpv6),
            enableIpv6Prefer = preferences.getBoolean(
                KeyEnableIpv6Prefer,
                defaults.enableIpv6Prefer,
            ),
            dnsFinal = preferences.getString(KeyDnsFinal, defaults.dnsFinal) ?: defaults.dnsFinal,
            routeDefaultDomainResolver = preferences.getString(
                KeyRouteDefaultDomainResolver,
                defaults.routeDefaultDomainResolver,
            ) ?: defaults.routeDefaultDomainResolver,
            dnsCacheCapacity = preferences.getString(
                KeyDnsCacheCapacity,
                defaults.dnsCacheCapacity,
            ) ?: defaults.dnsCacheCapacity,
            dnsOptimisticCache = preferences.getBoolean(
                KeyDnsOptimisticCache,
                defaults.dnsOptimisticCache,
            ),
            dnsDisableCache = preferences.getBoolean(
                KeyDnsDisableCache,
                defaults.dnsDisableCache,
            ),
            dnsDisableExpire = preferences.getBoolean(
                KeyDnsDisableExpire,
                defaults.dnsDisableExpire,
            ),
            dnsTimeout = preferences.getString(KeyDnsTimeout, defaults.dnsTimeout)
                ?: defaults.dnsTimeout,
            enableFakeIp = preferences.getBoolean(KeyEnableFakeIp, defaults.enableFakeIp),
            dnsFakeIpRange = preferences.getString(KeyDnsFakeIpRange, defaults.dnsFakeIpRange)
                ?: defaults.dnsFakeIpRange,
            storeFakeIp = preferences.getBoolean(KeyStoreFakeIp, defaults.storeFakeIp),
            storeDns = preferences.getBoolean(KeyStoreDns, defaults.storeDns),
            enableRootBootScript = preferences.getBoolean(
                KeyEnableRootBootScript,
                defaults.enableRootBootScript,
            ),
            serviceControl = preferences.getServiceControl(defaults.serviceControl),
            externalInterfaces = preferences.getStringList(
                KeyExternalInterfaces,
                defaults.externalInterfaces,
            ),
            ignoredInterfaces = preferences.getStringList(
                KeyIgnoredInterfaces,
                defaults.ignoredInterfaces,
            ),
            privateAddressCidrs = preferences.getStringList(
                KeyPrivateAddressCidrs,
                defaults.privateAddressCidrs,
            ),
            proxyAppListMode = preferences.getInt(
                KeyProxyAppListMode,
                defaults.proxyAppListMode,
            ),
            connectionTestUrl = preferences.getString(
                KeyConnectionTestUrl,
                defaults.connectionTestUrl,
            ) ?: defaults.connectionTestUrl,
            connectionTestConcurrent = preferences.getInt(
                KeyConnectionTestConcurrent,
                defaults.connectionTestConcurrent,
            ),
            connectionTestTimeoutMillis = preferences.getInt(
                KeyConnectionTestTimeoutMillis,
                defaults.connectionTestTimeoutMillis,
            ),
            connectionTestUnifiedDelay = preferences.getBoolean(
                KeyConnectionTestUnifiedDelay,
                defaults.connectionTestUnifiedDelay,
            ),
            connectionTestIgnoreHandshakeTime = preferences.getBoolean(
                KeyConnectionTestIgnoreHandshakeTime,
                defaults.connectionTestIgnoreHandshakeTime,
            ),
        ).withNormalizedConnectionTestSettings()
    }

    fun save(state: AppState) {
        preferences.edit {
            remove(ObsoleteSettingsPayloadKey)
            state.preferenceValues().forEach { (key, value) -> putPreferenceValue(key, value) }
        }
    }

    fun saveChanged(previous: AppState, next: AppState) {
        val changed = changedPreferenceValues(previous, next)
        if (changed.isEmpty()) return
        preferences.edit {
            changed.forEach { (key, value) -> putPreferenceValue(key, value) }
        }
    }

    @SuppressLint("UseKtx")
    fun saveMigration(previous: AppState, next: AppState) {
        val changed = changedPreferenceValues(previous, next)
        if (changed.isEmpty()) return
        val editor = preferences.edit()
        changed.forEach { (key, value) -> editor.putPreferenceValue(key, value) }
        check(editor.commit()) { "Failed to persist migrated app settings" }
    }

    private fun SharedPreferences.Editor.putPreferenceValue(
        key: String,
        value: AppPreferenceValue,
    ) {
        when (value) {
            is AppPreferenceValue.BooleanValue -> putBoolean(key, value.value)
            is AppPreferenceValue.IntValue -> putInt(key, value.value)
            is AppPreferenceValue.StringValue -> putString(key, value.value)
        }
    }

    private fun SharedPreferences.getServiceControl(
        defaults: ServiceControlSettings,
    ): ServiceControlSettings = normalizeServiceControlSettings(
        ServiceControlSettings(
            enabled = getBoolean(KeyServiceControlEnabled, defaults.enabled),
            keyguard = ServiceControlKeyguard(
                enabled = getBoolean(KeyServiceControlKeyguardEnabled, defaults.keyguard.enabled),
                lockStart = getBoolean(KeyServiceControlKeyguardLockStart, defaults.keyguard.lockStart),
                lockStop = getBoolean(KeyServiceControlKeyguardLockStop, defaults.keyguard.lockStop),
                unlockStart = getBoolean(KeyServiceControlKeyguardUnlockStart, defaults.keyguard.unlockStart),
                unlockStop = getBoolean(KeyServiceControlKeyguardUnlockStop, defaults.keyguard.unlockStop),
            ),
            schedule = ServiceControlSchedule(
                enabled = getBoolean(KeyServiceControlScheduleEnabled, defaults.schedule.enabled),
                startCron = getString(KeyServiceControlScheduleStartCron, defaults.schedule.startCron)
                    ?: defaults.schedule.startCron,
                stopCron = getString(KeyServiceControlScheduleStopCron, defaults.schedule.stopCron)
                    ?: defaults.schedule.stopCron,
            ),
            wifi = ServiceControlWifi(
                enabled = getBoolean(KeyServiceControlWifiEnabled, defaults.wifi.enabled),
                connectStart = getServiceControlWifiRule(
                    defaults.wifi.connectStart,
                    KeyServiceControlWifiConnectStartEnabled,
                    KeyServiceControlWifiConnectStartSsids,
                    KeyServiceControlWifiConnectStartBssids,
                ),
                connectStop = getServiceControlWifiRule(
                    defaults.wifi.connectStop,
                    KeyServiceControlWifiConnectStopEnabled,
                    KeyServiceControlWifiConnectStopSsids,
                    KeyServiceControlWifiConnectStopBssids,
                ),
                disconnectStart = getServiceControlWifiRule(
                    defaults.wifi.disconnectStart,
                    KeyServiceControlWifiDisconnectStartEnabled,
                    KeyServiceControlWifiDisconnectStartSsids,
                    KeyServiceControlWifiDisconnectStartBssids,
                ),
                disconnectStop = getServiceControlWifiRule(
                    defaults.wifi.disconnectStop,
                    KeyServiceControlWifiDisconnectStopEnabled,
                    KeyServiceControlWifiDisconnectStopSsids,
                    KeyServiceControlWifiDisconnectStopBssids,
                ),
            ),
        ),
    )

    private fun SharedPreferences.getServiceControlWifiRule(
        defaults: ServiceControlWifiRule,
        enabledKey: String,
        ssidsKey: String,
        bssidsKey: String,
    ): ServiceControlWifiRule = ServiceControlWifiRule(
        enabled = getBoolean(enabledKey, defaults.enabled),
        ssids = getStringList(ssidsKey, defaults.ssids),
        bssids = getStringList(bssidsKey, defaults.bssids),
    )

    private fun SharedPreferences.getStringList(
        key: String,
        defaultValue: List<String>,
    ): List<String> {
        return getString(key, null)?.let(StringListJson::decode) ?: defaultValue
    }

    private fun SharedPreferences.getStringMap(
        key: String,
        defaultValue: Map<String, String>,
    ): Map<String, String> {
        return getString(key, null)?.let(StringMapJson::decode) ?: defaultValue
    }
}

private const val PreferencesName = "asteriskbox_settings"
private const val ObsoleteSettingsPayloadKey = "settings"
internal const val KeyColorMode = "color_mode"
internal const val KeyNetworkActivityStyle = "network_activity_style"
internal const val KeyLanguageMode = "language_mode"
internal const val KeySeedIndex = "seed_index"
internal const val KeyHideRecentTasks = "hide_recent_tasks"
internal const val KeyAllowScreenshots = "allow_screenshots"
internal const val KeyHideLauncherIcon = "hide_launcher_icon"
internal const val KeyAutoHideNavigationBar = "auto_hide_navigation_bar"
internal const val KeyNavigationBarStyle = "navigation_bar_style"
internal const val KeyMainSwitchLocation = "main_switch_location"
private const val KeySubscriptionHwid = "subscription_hwid"
internal const val KeyOutboundListLayout = "outbound_list_layout"
internal const val KeyOutboundListSort = "outbound_list_sort"
internal const val KeyHiddenOutboundGroupSelectorIds = "hidden_outbound_group_selector_ids"
internal const val KeySelectorSelections = "selector_selections"
internal const val KeyRouteAutoDetectInterface = "route_auto_detect_interface"
internal const val KeyRouteOverrideAndroidVpn = "route_override_android_vpn"
internal const val KeyRouteDefaultNetworkStrategy = "route_default_network_strategy"
internal const val KeyRouteDefaultNetworkTypes = "route_default_network_types"
internal const val KeyRouteDefaultFallbackNetworkTypes = "route_default_fallback_network_types"
internal const val KeyRouteDefaultFallbackDelay = "route_default_fallback_delay"
internal const val KeyRouteFindProcess = "route_find_process"
internal const val KeyRouteFinal = "route_final"
internal const val KeyRunMode = "run_mode"
internal const val KeyHurgeMode = "sing_box_mode"
internal const val KeyHurgeProxyLayout = "sing_box_proxy_layout"
internal const val KeyHurgeProxyGroupLayout = "sing_box_proxy_group_layout"
internal const val KeyHurgeProxySort = "sing_box_proxy_sort"
internal const val KeyHonkNativeApiPort = "honk_native_api_port"
internal const val KeyHonkNativeApiSecret = "honk_native_api_secret"
internal const val KeyHonkNativeApiRemoteAccess = "honk_native_api_remote_access"
internal const val KeyAtpdVpnAutoMode = "atpd_vpn_auto_mode"
internal const val KeyAtpdVpnTargetMode = "atpd_vpn_target_mode"
internal const val KeyAtpdVpnFallbackMode = "atpd_vpn_fallback_mode"
internal const val KeyAtpdVpnBypassRoutes = "atpd_vpn_bypass_routes"
internal const val KeyAtpdTcpCongestion = "atpd_tcp_congestion"
internal const val KeyHonkDialMode = "honk_dial_mode"
internal const val KeyHonkWanInterface = "honk_wan_interface"
internal const val KeyHonkLanInterface = "honk_lan_interface"
internal const val KeyHonkDisableWaitingNetwork = "honk_disable_waiting_network"
internal const val KeyHonkShutdownWaitConnections = "honk_shutdown_wait_connections"
internal const val KeyHonkPreconnectNodeCount = "honk_preconnect_node_count"
internal const val KeyHonkTlsImplementation = "honk_tls_implementation"
internal const val KeyHonkUtlsImitate = "honk_utls_imitate"
internal const val KeyHonkTlsFragment = "honk_tls_fragment"
internal const val KeyHonkMptcp = "honk_mptcp"
internal const val KeyEnableLocalDns = "enable_local_dns"
internal const val KeyLocalProxyPort = "local_proxy_port"
internal const val KeyEnableDynamicLocalProxyPort = "enable_dynamic_local_proxy_port"
internal const val KeyLocalProxyListenAllInterfaces = "local_proxy_listen_all_interfaces"
internal const val KeyLocalProxyUsername = "local_proxy_username"
internal const val KeyLocalProxyPassword = "local_proxy_password"
internal const val KeyPluginProtocols = "plugin_protocols"
internal const val KeyCoreLogLevel = "core_log_level"
internal const val KeyEnableBroadcastControl = "enable_broadcast_control"
internal const val KeyEnableResourceAutoUpdate = "enable_resource_auto_update"
internal const val KeyEnableResourceCoreAutoUpdate = "enable_resource_core_auto_update"
internal const val KeyResourceAutoUpdateInterval = "resource_auto_update_interval"
internal const val KeyEnableAppAutoUpdateCheck = "enable_app_auto_update_check"
internal const val KeyResourceFileSource = "resource_file_source"
internal const val KeyCustomResourceFileGeositeGoogleUrl =
    "custom_resource_file_geosite_google_url"
internal const val KeyCustomResourceFileGeositeCnUrl = "custom_resource_file_geosite_cn_url"
internal const val KeyCustomResourceFileGeoipCnUrl = "custom_resource_file_geoip_cn_url"
internal const val KeyCustomResourceFileDirectCidrIpv4Url =
    "custom_resource_file_direct_cidr_ipv4_url"
internal const val KeyCustomResourceFileDirectCidrIpv6Url =
    "custom_resource_file_direct_cidr_ipv6_url"
internal const val KeyEnableSniffer = "enable_sniffer"
internal const val KeySnifferProtocols = "sniffer_protocols"
internal const val KeySnifferTimeout = "sniffer_timeout"
internal const val KeyEnableIpv6 = "enable_ipv6"
internal const val KeyEnableIpv6Prefer = "enable_ipv6_prefer"
internal const val KeyDnsFinal = "dns_final"
internal const val KeyRouteDefaultDomainResolver = "route_default_domain_resolver"
internal const val KeyDnsCacheCapacity = "dns_cache_capacity"
internal const val KeyDnsOptimisticCache = "dns_optimistic_cache"
internal const val KeyDnsDisableCache = "dns_disable_cache"
internal const val KeyDnsDisableExpire = "dns_disable_expire"
internal const val KeyDnsTimeout = "dns_timeout"
internal const val KeyEnableFakeIp = "enable_fake_ip"
internal const val KeyDnsFakeIpRange = "dns_fake_ip_range"
internal const val KeyStoreFakeIp = "store_fake_ip"
internal const val KeyStoreDns = "store_dns"
internal const val KeyEnableRootBootScript = "enable_root_boot_script"
internal const val KeyServiceControlEnabled = "service_control_enabled"
internal const val KeyServiceControlScheduleEnabled = "service_control_schedule_enabled"
internal const val KeyServiceControlScheduleStartCron = "service_control_schedule_start_cron"
internal const val KeyServiceControlScheduleStopCron = "service_control_schedule_stop_cron"
internal const val KeyServiceControlWifiEnabled = "service_control_wifi_enabled"
internal const val KeyServiceControlWifiConnectStartEnabled = "service_control_wifi_connect_start_enabled"
internal const val KeyServiceControlWifiConnectStartSsids = "service_control_wifi_connect_start_ssids"
internal const val KeyServiceControlWifiConnectStartBssids = "service_control_wifi_connect_start_bssids"
internal const val KeyServiceControlWifiConnectStopEnabled = "service_control_wifi_connect_stop_enabled"
internal const val KeyServiceControlWifiConnectStopSsids = "service_control_wifi_connect_stop_ssids"
internal const val KeyServiceControlWifiConnectStopBssids = "service_control_wifi_connect_stop_bssids"
internal const val KeyServiceControlWifiDisconnectStartEnabled = "service_control_wifi_disconnect_start_enabled"
internal const val KeyServiceControlWifiDisconnectStartSsids = "service_control_wifi_disconnect_start_ssids"
internal const val KeyServiceControlWifiDisconnectStartBssids = "service_control_wifi_disconnect_start_bssids"
internal const val KeyServiceControlWifiDisconnectStopEnabled = "service_control_wifi_disconnect_stop_enabled"
internal const val KeyServiceControlWifiDisconnectStopSsids = "service_control_wifi_disconnect_stop_ssids"
internal const val KeyServiceControlWifiDisconnectStopBssids = "service_control_wifi_disconnect_stop_bssids"
internal const val KeyExternalInterfaces = "external_interfaces"
internal const val KeyIgnoredInterfaces = "ignored_interfaces"
internal const val KeyPrivateAddressCidrs = "private_address_cidrs"
internal const val KeyProxyAppListMode = "proxy_app_list_mode"

// Global connection-test preference keys. Values shared with the husi
// `connectionTest*` settings (DataStore.kt:220-225).
internal const val KeyConnectionTestUrl = "connection_test_url"
internal const val KeyConnectionTestConcurrent = "connection_test_concurrent"
internal const val KeyConnectionTestTimeoutMillis = "connection_test_timeout_millis"
internal const val KeyConnectionTestUnifiedDelay = "connection_test_unified_delay"
internal const val KeyConnectionTestIgnoreHandshakeTime = "connection_test_ignore_handshake_time"

private val SubscriptionHwidLock = Any()
private val HonkApiSecretLock = Any()
private val HonkApiSecretRegex = Regex("^[0-9a-f]{32}$")

internal const val KeyServiceControlKeyguardEnabled = "service_control_keyguard_enabled"
internal const val KeyServiceControlKeyguardLockStart = "service_control_keyguard_lock_start"
internal const val KeyServiceControlKeyguardLockStop = "service_control_keyguard_lock_stop"
internal const val KeyServiceControlKeyguardUnlockStart = "service_control_keyguard_unlock_start"
internal const val KeyServiceControlKeyguardUnlockStop = "service_control_keyguard_unlock_stop"
