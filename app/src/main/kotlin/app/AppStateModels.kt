// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import engine.atpd.AtpConfigSettings
import engine.atpd.TcpCongestionMode
import engine.honk.config.HonkCompileOptions
import engine.network.NetworkDefaults
import androidx.compose.runtime.Stable
import features.resources.ResourceFileDirectCidrIpv4Name
import features.resources.ResourceFileDirectCidrIpv4Url
import features.resources.ResourceFileDirectCidrIpv6Name
import features.resources.ResourceFileDirectCidrIpv6Url
import features.resources.ResourceFileGeoipCnUrl
import features.resources.ResourceFileGeoipDatName
import features.resources.ResourceFileGeoipDatUrl
import features.resources.ResourceFileGeositeCnUrl
import features.resources.ResourceFileGeositeDatName
import features.resources.ResourceFileGeositeDatUrl
import features.resources.ResourceFileGeositeGoogleUrl
import features.resources.ResourceFileSourceCustom
import features.resources.ResourceFileSourceDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

@Stable
data class SubscriptionInfo(
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireAtSeconds: Long = 0L,
) {
    /** Aggregate used bytes: upload + download. Saturates at 0 for negative inputs. */
    val usedBytes: Long
        get() {
            val upload = uploadBytes.coerceAtLeast(0L)
            val download = downloadBytes.coerceAtLeast(0L)
            val sum = upload + download
            return if (sum < 0L) Long.MAX_VALUE else sum
        }

    /**
     * True when the server reported a positive total quota so a progress bar makes sense.
     */
    val hasMeteredQuota: Boolean
        get() = totalBytes > 0L

    /**
     * Progress in `[0, 1]` for a metered quota. Returns `0f` when total is unknown or 0,
     * so callers can render a stable track without special-casing the unlimited branch.
     */
    val usageProgress: Float
        get() {
            if (!hasMeteredQuota) return 0f
            val used = usedBytes.toDouble()
            val total = totalBytes.toDouble()
            return (used / total).coerceIn(0.0, 1.0).toFloat()
        }
}

@Stable
enum class OutboundGroupUpdateStatus {
    NEVER,
    SUCCESS,
    PARTIAL,
    NOT_MODIFIED,
    FAILED,
}

@Stable
data class OutboundGroupState(
    val id: Int,
    val name: String,
    val url: String = "",
    val userAgent: String = DefaultOutboundSubscriptionUserAgent,
    val detour: String = "",
    val landing: String = "",
    val aliasFilter: String = "",
    val updateInterval: String = "",
    val requestHeaders: Map<String, String>? = null,
    val updateViaProxy: Boolean = false,
    val ageSecretKey: String = "",
    val enabled: Boolean = true,
    val exposeSelector: Boolean = true,
    val strictImport: Boolean = false,
    val lastUpdateAttemptAtMillis: Long = 0L,
    val lastUpdatedAtMillis: Long = 0L,
    val lastUpdateStatus: OutboundGroupUpdateStatus = OutboundGroupUpdateStatus.NEVER,
    val lastUpdateImportedCount: Int = 0,
    val lastUpdateSkippedCount: Int = 0,
    val lastUpdateDuplicateCount: Int = 0,
    val consecutiveUpdateFailures: Int = 0,
    val lastUpdateErrorSummary: String = "",
    val subscriptionEtag: String = "",
    val subscriptionLastModified: String = "",
    val subscriptionInfo: SubscriptionInfo = SubscriptionInfo(),
)

@Stable
data class OutboundState(
    val id: Int,
    val groupId: Int,
    val remarks: String,
    val type: String,
    val json: String,
) {
    val tag: String
        get() = managedOutboundTag(id, remarks)
}

val SupportedHurgeEndpointTypes = listOf(
    "tailscale",
)

@Stable
data class HurgeEndpointState(
    val id: Int,
    val remarks: String,
    val type: String,
    val json: String,
) {
    val tag: String
        get() = managedEndpointTag(id, remarks)
}

const val HurgeSelectorTypeSelector = "selector"
const val HurgeSelectorTypeUrlTest = "urltest"
const val DefaultHurgeUrlTestUrl = NetworkDefaults.CONNECTIVITY_CHECK_URL
const val DefaultHurgeUrlTestInterval = "3m"
const val DefaultHurgeUrlTestTolerance = 50
const val DefaultHurgeUrlTestIdleTimeout = "30m"

val SupportedHurgeSelectorTypes = listOf(
    HurgeSelectorTypeSelector,
    HurgeSelectorTypeUrlTest,
)

@Stable
data class HurgeSelectorState(
    val id: Int,
    val remarks: String,
    val outbounds: List<String> = emptyList(),
    val default: String = "",
    val type: String = HurgeSelectorTypeSelector,
    val url: String = DefaultHurgeUrlTestUrl,
    val interval: String = DefaultHurgeUrlTestInterval,
    val tolerance: Int = DefaultHurgeUrlTestTolerance,
    val idleTimeout: String = DefaultHurgeUrlTestIdleTimeout,
    val interruptExistConnections: Boolean = true,
    val fallbackEnabled: Boolean = false,
    val fallbackMaxDelay: String = "",
    val nodeNameRegex: String = "",
    // Null matches all enabled outbound groups. An empty list matches none.
    val matchOutboundGroupIds: List<Int>? = null,
) {
    val tag: String
        get() = managedSelectorTag(id, remarks)
}

const val HurgeRouteRuleActionRoute = "route"
const val HurgeRouteRuleActionReject = "reject"
const val HurgeRouteRuleTypeDefault = "default"
const val HurgeRouteRuleTypeLogical = "logical"
const val HurgeRouteRuleLogicalModeAnd = "and"
const val HurgeRouteRuleLogicalModeOr = "or"
val HurgeRouteNetworkStrategies = listOf("default", "hybrid", "fallback")
val HurgeRouteNetworkTypes = listOf("wifi", "cellular", "ethernet", "other")

internal fun List<String>.sanitizedRouteNetworkTypes(): List<String> {
    val selected = map { value -> value.trim().lowercase() }.toSet()
    return HurgeRouteNetworkTypes.filter(selected::contains)
}

@Stable
@Serializable
data class HurgeRouteRuleState(
    val id: Int,
    val remarks: String = "",
    val enabled: Boolean = true,
    val type: String = HurgeRouteRuleTypeDefault,
    val logicalMode: String = HurgeRouteRuleLogicalModeAnd,
    val logicalRules: List<HurgeRouteRuleState> = emptyList(),
    val inbound: List<String> = emptyList(),
    // Read legacy user conditions so they can be disabled instead of becoming unconditional.
    val clashMode: String = "",
    val ipVersion: Int = 0,
    val network: List<String> = emptyList(),
    val protocol: List<String> = emptyList(),
    val domain: List<String> = emptyList(),
    val domainSuffix: List<String> = emptyList(),
    val domainKeyword: List<String> = emptyList(),
    val domainRegex: List<String> = emptyList(),
    val sourceIpCidr: List<String> = emptyList(),
    val ipCidr: List<String> = emptyList(),
    val sourcePort: List<String> = emptyList(),
    val sourcePortRange: List<String> = emptyList(),
    val port: List<String> = emptyList(),
    val portRange: List<String> = emptyList(),
    val packageName: List<String> = emptyList(),
    val networkType: List<String> = emptyList(),
    val wifiSsid: List<String> = emptyList(),
    val wifiBssid: List<String> = emptyList(),
    val dnsServerAddress: List<String> = emptyList(),
    val dnsSearchDomain: List<String> = emptyList(),
    val ruleSet: List<String> = emptyList(),
    val sourceIpIsPrivate: Boolean = false,
    val ipIsPrivate: Boolean = false,
    val invert: Boolean = false,
    val action: String = HurgeRouteRuleActionRoute,
    val outbound: String = "",
    val rejectMethod: String = "default",
    val rejectNoDrop: Boolean = false,
    val authUser: List<String> = emptyList(),
    val client: List<String> = emptyList(),
    val packageNameRegex: List<String> = emptyList(),
    val networkInterfaceAddress: List<String> = emptyList(),
    val sourceMacAddress: List<String> = emptyList(),
    val sourceHostname: List<String> = emptyList(),
    val preferredBy: List<String> = emptyList(),
    val networkIsExpensive: Boolean = false,
    val processName: List<String> = emptyList(),
    val processPath: List<String> = emptyList(),
    val processPathRegex: List<String> = emptyList(),
    val user: List<String> = emptyList(),
    val userId: List<String> = emptyList(),
)

const val DefaultOutboundSubscriptionUserAgent = "sing-box"

const val DefaultHonkNativeApiPort = 9080
const val DefaultAtpdVpnTargetMode = "Google VPN"
const val DefaultAtpdVpnFallbackMode = "Rule"
const val DefaultAtpdTcpCongestion = "auto"
const val DefaultHonkDialMode = "domain++"
const val DefaultHonkWanInterface = "auto"

val SupportedHonkDialModes = listOf("ip", "domain", "domain+", "domain++")
val SupportedAtpdTcpCongestionModes = listOf("auto", "bbr3", "bbr", "cubic", "off")

internal fun normalizeAtpdTcpCongestion(value: String): String =
    TcpCongestionMode.fromConfigValue(value)?.configValue ?: DefaultAtpdTcpCongestion

internal fun normalizeHonkDialMode(value: String): String {
    val normalized = value.trim().lowercase()
    return if (normalized in SupportedHonkDialModes) normalized else DefaultHonkDialMode
}

internal fun normalizeHonkLogLevel(value: String): String =
    when (value.trim().lowercase()) {
        "trace", "debug", "info", "warn", "error" -> value.trim().lowercase()
        "warning" -> "warn"
        "panic", "fatal" -> "error"
        else -> "info"
    }

internal fun AppState.honkModeName(): String = when (hurgeMode) {
    app.modes.HurgeModeGlobal -> "Global"
    app.modes.HurgeModeDirect -> "Direct"
    else -> "Rule"
}

internal fun deriveAtpdIpcPort(apiPort: Int): Int {
    val safePort = apiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
    return if (safePort + 10_000 <= 65_535) safePort + 10_000 else safePort - 10_000
}

internal fun AppState.toAtpConfigSettings(
    resolvedApiSecret: String = honkNativeApiSecret,
    resolvedIpcSecret: String = honkNativeApiSecret,
): AtpConfigSettings {
    val resolvedApiPort = honkNativeApiPort.takeIf { it in 1..65535 } ?: DefaultHonkNativeApiPort
    val trimmedIpcSecret = resolvedIpcSecret.trim()
    return AtpConfigSettings(
        coreType = "honk",
        apiPort = resolvedApiPort,
        apiSecret = resolvedApiSecret,
        vpnAutoMode = atpdVpnAutoMode,
        vpnTargetMode = atpdVpnTargetMode.trim().ifEmpty { DefaultAtpdVpnTargetMode },
        vpnFallbackMode = atpdVpnFallbackMode.trim().ifEmpty { DefaultAtpdVpnFallbackMode },
        vpnBypassRoutes = atpdVpnBypassRoutes.map(String::trim).filter(String::isNotEmpty),
        tcpCongestion = normalizeAtpdTcpCongestion(atpdTcpCongestion),
        ipcAllowedUid = runCatching { android.os.Process.myUid() }.getOrNull()?.takeIf { it > 0 },
        ipcTcpPort = if (trimmedIpcSecret.isNotEmpty()) deriveAtpdIpcPort(resolvedApiPort) else 0,
        ipcSecret = trimmedIpcSecret,
    )
}

internal fun AppState.toHonkCompileOptions(): HonkCompileOptions =
    HonkCompileOptions(
        wanInterface = honkWanInterface.trim().ifEmpty { DefaultHonkWanInterface },
        lanInterface = honkLanInterface.trim(),
        logLevel = normalizeHonkLogLevel(coreLogLevel),
        dialMode = normalizeHonkDialMode(honkDialMode),
        disableWaitingNetwork = honkDisableWaitingNetwork,
        shutdownWaitConnections = honkShutdownWaitConnections,
        preconnectNodeCount = honkPreconnectNodeCount.trim().ifEmpty { "auto" },
        tlsImplementation = honkTlsImplementation.trim().ifEmpty { "tls" },
        utlsImitate = honkUtlsImitate.trim().ifEmpty { "chrome_auto" },
        tlsFragment = honkTlsFragment,
        mptcp = honkMptcp,
        tcpCheckUrl = connectionTestUrl.trim().ifEmpty { "https://www.gstatic.com/generate_204" },
        ipVersionPrefer = when {
            !enableIpv6 -> 4
            enableIpv6Prefer -> 6
            else -> null
        },
        defaultFallbackOutbound = routeFinal.trim().takeIf(String::isNotEmpty),
        nativeApiRemoteAccess = honkNativeApiRemoteAccess,
    )

enum class ResourceFileKind(
    val fileName: String,
) {
    GeositeDat(ResourceFileGeositeDatName),
    GeoipDat(ResourceFileGeoipDatName),
    DirectCidrIpv4(ResourceFileDirectCidrIpv4Name),
    DirectCidrIpv6(ResourceFileDirectCidrIpv6Name),
    ;

    val displayName: String
        get() = fileName
}

@Stable
data class ResourceFileStatus(
    val exists: Boolean = false,
    val sizeBytes: Long = 0,
    val updatedAtMillis: Long = 0,
    val isBundledCore: Boolean = false,
)

@Stable
data class CustomResourceFileState(
    val id: Int,
    val name: String,
    val url: String,
)

@Stable
data class CustomResourceFileStatus(
    val file: CustomResourceFileState,
    val status: ResourceFileStatus = ResourceFileStatus(),
)

@Stable
@Serializable
data class HurgeDnsServerState(
    val id: Int = 0,
    val remarks: String = "",
    val type: String = "local",
    val server: String = "",
    val serverPort: String = "",
    val path: String = "",
    val hostsResourceIds: List<Int> = emptyList(),
    val predefinedHosts: List<String> = emptyList(),
    val interfaceName: String = "",
    val interfaceNames: List<String> = emptyList(),
    // Read old FakeIP server records/backups before moving them to the dedicated settings.
    val inet4Range: String = "",
    val inet6Range: String = "",
    val endpoint: String = "",
    val service: String = "",
    val acceptDefaultResolvers: Boolean = false,
    val acceptSearchDomain: Boolean = false,
    val preferGo: Boolean = false,
    val neighborDomain: List<String> = emptyList(),
    val domainResolver: String = "",
    val detour: String = "",
    val tlsServerName: String = "",
    val tlsInsecure: Boolean = false,
    val servers: List<String> = emptyList(),
) {
    val tag: String
        get() = managedDnsServerTag(id, remarks)
}

@Stable
@Serializable
data class HurgeDnsRuleMatchState(
    val field: String = "domain_suffix",
    val values: List<String> = emptyList(),
    val encodeAsString: Boolean = false,
)

const val HurgeDnsRuleTypeDefault = "default"
const val HurgeDnsRuleTypeLogical = "logical"
const val HurgeDnsRuleLogicalModeAnd = "and"
const val HurgeDnsRuleLogicalModeOr = "or"

@Stable
@Serializable
data class HurgeDnsRuleState(
    val id: Int = 0,
    val remarks: String = "",
    val enabled: Boolean = true,
    val type: String = HurgeDnsRuleTypeDefault,
    val logicalMode: String = HurgeDnsRuleLogicalModeAnd,
    val logicalRules: List<HurgeDnsRuleState> = emptyList(),
    val matches: List<HurgeDnsRuleMatchState> = emptyList(),
    val ipVersion: String = "",
    @Serializable(with = DnsRuleNetworkSerializer::class)
    val network: List<String> = emptyList(),
    val invert: Boolean = false,
    val action: String = "route",
    val server: String = "",
    val disableCache: Boolean = false,
    val rewriteTtl: String = "",
    val timeout: String = "",
    val clientSubnet: String = "",
    val rejectMethod: String = "default",
    val noDrop: Boolean = false,
    val rcode: String = "",
    val answer: List<String> = emptyList(),
    val ns: List<String> = emptyList(),
    val extra: List<String> = emptyList(),
) {
    val evaluationTag: String
        get() = managedDnsEvaluationTag(id, remarks)
}

// Persisted DNS rules used a string before transport matching became multi-select.
internal object DnsRuleNetworkSerializer : JsonTransformingSerializer<List<String>>(
    ListSerializer(String.serializer()),
) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive && element.isString) {
            JsonArray(element.content.trim().takeIf(String::isNotEmpty)?.let { listOf(JsonPrimitive(it)) }.orEmpty())
        } else {
            element
        }
}

val HurgeDnsServerTypes = listOf(
    "local",
    "hosts",
    "group",
    "udp",
    "tcp",
    "tls",
    "quic",
    "https",
    "h3",
    "dhcp",
    "mdns",
    "tailscale",
    "openconnect",
    "openvpn",
    "resolved",
)

val HurgeDnsRuleMatchers = listOf(
    "domain",
    "domain_suffix",
    "domain_keyword",
    "domain_regex",
    "rule_set",
    "query_type",
    "inbound",
    "auth_user",
    "protocol",
    "source_ip_cidr",
    "source_port",
    "source_port_range",
    "port",
    "port_range",
    "package_name",
    "package_name_regex",
    "network_type",
    "network_interface_address",
    "source_mac_address",
    "source_hostname",
    "preferred_by",
    "dns_server_address",
    "dns_search_domain",
    "wifi_ssid",
    "wifi_bssid",
    "match_response",
    "response_rcode",
    "response_answer",
    "response_ns",
    "response_extra",
    "query_client_subnet",
    "query_dnssec",
    "source_ip_is_private",
    "network_is_expensive",
    "ip_cidr",
    "ip_is_private",
    "ip_accept_any",
    "process_name",
    "process_path",
    "process_path_regex",
    "user",
    "user_id",
)

val HurgeDnsRuleActions = listOf(
    "route",
    "evaluate",
    "respond",
    "route-options",
    "reject",
    "predefined",
)

@Stable
data class ResourceFilesStatus(
    val resourceFiles: Map<ResourceFileKind, ResourceFileStatus> = emptyMap(),
    val customResourceFiles: List<CustomResourceFileStatus> = emptyList(),
)

data class ResourceFileUpdateSource(
    val id: Int,
    val geositeDatUrl: String = ResourceFileGeositeDatUrl,
    val geoipDatUrl: String = ResourceFileGeoipDatUrl,
    val geositeGoogleUrl: String,
    val geositeCnUrl: String,
    val geoipCnUrl: String,
    val directCidrIpv4Url: String,
    val directCidrIpv6Url: String,
)

val ResourceFileUpdateSources = listOf(
    ResourceFileUpdateSource(
        id = ResourceFileSourceDefault,
        geositeDatUrl = ResourceFileGeositeDatUrl,
        geoipDatUrl = ResourceFileGeoipDatUrl,
        geositeGoogleUrl = ResourceFileGeositeGoogleUrl,
        geositeCnUrl = ResourceFileGeositeCnUrl,
        geoipCnUrl = ResourceFileGeoipCnUrl,
        directCidrIpv4Url = ResourceFileDirectCidrIpv4Url,
        directCidrIpv6Url = ResourceFileDirectCidrIpv6Url,
    ),
)

fun resourceFileUpdateSourceAt(index: Int): ResourceFileUpdateSource =
    ResourceFileUpdateSources.getOrElse(index) { ResourceFileUpdateSources.first() }

fun AppState.nextAvailableOutboundGroupId(): Int {
    val usedIds = outboundGroups.mapTo(mutableSetOf()) { group -> group.id }
    var candidate = nextOutboundGroupId.coerceAtLeast(1)
    while (candidate in usedIds) candidate += 1
    return candidate
}

fun AppState.nextAvailableCustomResourceFileId(): Int {
    val usedIds = customResourceFiles.mapTo(mutableSetOf()) { file -> file.id }
    var candidate = nextCustomResourceFileId.coerceAtLeast(1)
    while (candidate in usedIds) candidate += 1
    return candidate
}

fun AppState.nextAvailableRouteRuleId(): Int {
    val usedIds = routeRules.mapTo(mutableSetOf()) { rule -> rule.id }
    var candidate = nextRouteRuleId.coerceAtLeast(1)
    while (candidate in usedIds) candidate += 1
    return candidate
}

fun AppState.nextAvailableDnsRuleId(): Int {
    val usedIds = dnsRules.mapTo(mutableSetOf()) { rule -> rule.id }
    var candidate = nextDnsRuleId.coerceAtLeast(1)
    while (candidate in usedIds) candidate += 1
    return candidate
}

fun AppState.nextAvailableSelectorId(): Int {
    val usedIds = selectors.mapTo(mutableSetOf()) { selector -> selector.id }
    var candidate = nextSelectorId.coerceAtLeast(1)
    while (candidate in usedIds) candidate += 1
    return candidate
}

fun AppState.withSelectorSelection(
    selectorTag: String,
    outboundTag: String,
): AppState {
    val normalizedSelectorTag = selectorTag.trim()
    val normalizedOutboundTag = outboundSelectionTag(outboundTag.trim())
    if (normalizedSelectorTag.isEmpty() || normalizedOutboundTag.isEmpty()) return this
    if (selectorSelections[normalizedSelectorTag] == normalizedOutboundTag) return this
    return copy(
        selectorSelections = selectorSelections + (normalizedSelectorTag to normalizedOutboundTag),
    )
}

internal fun AppState.outboundSelectionTag(tag: String): String {
    val identity = managedTagIdentityOrNull(tag)
    if (identity?.kind != ManagedTagKind.OUTBOUND_GROUP_LANDING) return tag
    return identity.key.ifEmpty { outbounds.firstOrNull { it.id == identity.id }?.tag ?: tag }
}

fun AppState.withRemovedManagedOutboundTags(
    removedTags: Set<String>,
): AppState {
    if (removedTags.isEmpty()) return this
    val enabledGroupIds = outboundGroups
        .filter { group -> group.enabled }
        .mapTo(mutableSetOf()) { group -> group.id }
    val availableTargetTags = outbounds
        .filter { outbound -> outbound.groupId in enabledGroupIds }
        .mapTo(mutableSetOf()) { outbound -> outbound.tag }
        .apply { addAll(endpoints.map(HurgeEndpointState::tag)) }
    val unavailableTags = removedTags - availableTargetTags
    if (unavailableTags.isEmpty()) return this
    val unavailableWithDependencies = unavailableTags.toMutableSet()
    var updatedSelectors = selectors
    var updatedOutbounds = outbounds
    while (true) {
        updatedSelectors = updatedSelectors.map { selector ->
            val members = selector.outbounds.filterNot(unavailableWithDependencies::contains)
            selector.copy(
                outbounds = members,
                default = if (selector.type == HurgeSelectorTypeUrlTest) {
                    ""
                } else {
                    selector.default.takeIf { tag ->
                        tag in members || (
                            selector.nodeNameRegex.isNotBlank() && tag !in unavailableWithDependencies
                            )
                    }
                        ?: members.firstOrNull().orEmpty()
                },
            )
        }
        val prunedRaw = updatedOutbounds.withPrunedUnavailableGroupedMembers(
            unavailableWithDependencies,
        )
        updatedOutbounds = prunedRaw.outbounds
        val newlyUnavailableTags = updatedSelectors
            .filter { selector -> selector.outbounds.isEmpty() && selector.nodeNameRegex.isBlank() }
            .mapTo(mutableSetOf(), HurgeSelectorState::tag)
            .apply { addAll(prunedRaw.newlyUnavailableTags) }
            .minus(unavailableWithDependencies)
        if (newlyUnavailableTags.isEmpty()) break
        unavailableWithDependencies += newlyUnavailableTags
    }
    val dependentDnsServerTags = dnsServers
        .filter { server ->
            server.type in EndpointBackedDnsServerTypes &&
                server.endpoint in unavailableWithDependencies
        }
        .mapTo(mutableSetOf(), HurgeDnsServerState::tag)
    return copy(
        outboundGroups = outboundGroups.map { group ->
            group.copy(detour = group.detour.takeUnless(unavailableWithDependencies::contains).orEmpty())
        },
        outbounds = unavailableWithDependencies.fold(updatedOutbounds) { currentOutbounds, tag ->
            currentOutbounds.replaceManagedReference(
                field = "detour",
                previousTag = tag,
                replacementTag = "",
            )
        },
        endpoints = unavailableWithDependencies.fold(endpoints) { updatedEndpoints, tag ->
            updatedEndpoints.replaceEndpointManagedReference(
                field = "detour",
                previousTag = tag,
                replacementTag = "",
            )
        },
        selectors = updatedSelectors,
        selectorSelections = selectorSelections
            .filterKeys { selectorTag -> selectorTag !in unavailableWithDependencies }
            .filterValues { outboundTag -> outboundTag !in unavailableWithDependencies },
        routeFinal = routeFinal
            .takeUnless(unavailableWithDependencies::contains)
            .orEmpty(),
        routeRules = routeRules.map { rule ->
            rule.updateManagedPreferredByReferences { tag ->
                tag.takeUnless(unavailableWithDependencies::contains)
            }.copy(outbound = rule.outbound.takeUnless(unavailableWithDependencies::contains).orEmpty())
        },
        dnsServers = dnsServers.map { server ->
            server.copy(
                detour = server.detour
                    .takeUnless(unavailableWithDependencies::contains)
                    .orEmpty(),
            )
        },
    ).withRemovedManagedDnsServers(dependentDnsServerTags)
}

fun AppState.withRemovedManagedOutbound(outboundId: Int): AppState {
    return withRemovedManagedOutbounds(setOf(outboundId))
}

internal fun AppState.withRemovedManagedOutbounds(outboundIds: Set<Int>): AppState {
    val removed = outbounds.filter { outbound -> outbound.id in outboundIds }
    if (removed.isEmpty()) return this
    val remaining = outbounds.filterNot { outbound -> outbound.id in outboundIds }
    val remainingGroupIds = remaining.mapTo(mutableSetOf(), OutboundState::groupId)
    val emptiedGroupIds = removed.mapTo(mutableSetOf(), OutboundState::groupId) - remainingGroupIds
    val removedTags = removed.mapTo(mutableSetOf(), OutboundState::tag)
    outboundGroups.filter { group -> group.id in emptiedGroupIds }.forEach { group ->
        removedTags += managedOutboundGroupSelectorTag(group.id, group.name)
    }
    return copy(outbounds = remaining).withRemovedManagedOutboundTags(removedTags)
}

fun AppState.resourceFileUpdateSource(): ResourceFileUpdateSource {
    if (resourceFileSource != ResourceFileSourceCustom) {
        return resourceFileUpdateSourceAt(resourceFileSource)
    }
    val fallback = ResourceFileUpdateSources.first()
    return ResourceFileUpdateSource(
        id = ResourceFileSourceCustom,
        geositeGoogleUrl = customResourceFileGeositeGoogleUrl.trim().ifBlank {
            fallback.geositeGoogleUrl
        },
        geositeCnUrl = customResourceFileGeositeCnUrl.trim().ifBlank {
            fallback.geositeCnUrl
        },
        geoipCnUrl = customResourceFileGeoipCnUrl.trim().ifBlank {
            fallback.geoipCnUrl
        },
        directCidrIpv4Url = customResourceFileDirectCidrIpv4Url.trim().ifBlank {
            fallback.directCidrIpv4Url
        },
        directCidrIpv6Url = customResourceFileDirectCidrIpv6Url.trim().ifBlank {
            fallback.directCidrIpv6Url
        },
    )
}

fun ResourceFileUpdateSource.urlFor(kind: ResourceFileKind): String? =
    when (kind) {
        ResourceFileKind.GeositeDat -> geositeDatUrl
        ResourceFileKind.GeoipDat -> geoipDatUrl
        ResourceFileKind.DirectCidrIpv4 -> directCidrIpv4Url
        ResourceFileKind.DirectCidrIpv6 -> directCidrIpv6Url
    }

fun ResourceFilesStatus.statusOf(kind: ResourceFileKind): ResourceFileStatus =
    resourceFiles[kind] ?: ResourceFileStatus()

fun sanitizeCustomResourceFileName(value: String, fallback: String): String {
    val candidate = value
        .trim()
        .replace('\\', '/')
        .substringAfterLast('/')
        .map { char -> if (char.isResourceFileNameChar()) char else '_' }
        .joinToString("")
        .trim()
    return candidate
        .takeUnless { it.isBlank() || it == "." || it == ".." }
        ?: fallback
}

fun customResourceFileNameOrNull(value: String): String? {
    if (value.isBlank() || value != value.trim()) return null
    if (value.any { char -> char.isWhitespace() || char == ':' }) return null
    return sanitizeCustomResourceFileName(value, fallback = "")
        .takeIf { sanitized -> sanitized == value }
}

private fun Char.isResourceFileNameChar(): Boolean =
    code >= 32 && this != '/' && this != '\\'

private val EndpointBackedDnsServerTypes = setOf("tailscale", "openconnect", "openvpn")
