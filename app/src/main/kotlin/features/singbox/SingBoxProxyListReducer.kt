// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import app.AppState
import app.SingBoxSelectorTypeSelector
import app.currentManagedTagsByIdentity
import app.managedOutboundGroupSelectorTag
import app.modes.SingBoxProxyLayoutAuto
import app.modes.SingBoxProxyLayoutDouble
import app.modes.SingBoxProxyLayoutMultiple
import app.modes.SingBoxProxyLayoutSingle
import app.modes.SingBoxProxySortDefault
import app.modes.SingBoxProxySortDelay
import app.modes.SingBoxProxySortName
import app.outboundSelectionTag
import app.resolveRuntimeManagedTag
import app.selectableManagedOutbounds
import app.selectorRegexMemberTags
import app.withCanonicalManagedTagReferences
import engine.honk.config.HonkDaeQuoting
import engine.honk.runtime.HonkGroupSummary
import engine.network.APP_DIRECT_OUTBOUND
import engine.network.APP_GLOBAL_SELECTOR
import features.selector.selectorGroupMembersByReference

internal enum class SingBoxProxyDelayStatus {
    NotTested,
    Testing,
    Measured,
    Failed,
}

internal fun singBoxProxyNodeGridItemKey(name: String, index: Int, delaySortEnabled: Boolean, groupName: String): String =
    if (delaySortEnabled) "delay-slot:${groupName.length}:$groupName:$index" else "node:${groupName.length}:$groupName:$name"

internal fun resolveSingBoxProxyDelayStatus(
    nodeName: String,
    delay: Int?,
    delayUpdatedAtEpochSeconds: Long?,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): SingBoxProxyDelayStatus {
    val testingBaseline = testingBaselines[nodeName]
    val hasFreshMeasuredDelay =
        delay != null &&
            delay >= 0 &&
            delayUpdatedAtEpochSeconds != null &&
            testingBaseline != null &&
            delayUpdatedAtEpochSeconds > testingBaseline
    return when {
        hasFreshMeasuredDelay -> SingBoxProxyDelayStatus.Measured
        testingBaseline != null -> SingBoxProxyDelayStatus.Testing
        nodeName in failedNodes -> SingBoxProxyDelayStatus.Failed
        delay != null && delay >= 0 -> SingBoxProxyDelayStatus.Measured
        delay != null -> SingBoxProxyDelayStatus.Failed
        else -> SingBoxProxyDelayStatus.NotTested
    }
}

/**
 * Resolves any managed tag (node, group, selector, direct) to the name the
 * user sees, so a selector that points at a group still reads as a name.
 */
internal fun managedOutboundAlias(state: AppState, tag: String?): String? {
    if (tag.isNullOrBlank()) return null
    if (tag == APP_DIRECT_OUTBOUND || tag == APP_GLOBAL_SELECTOR) return null
    val outboundTag = state.outboundSelectionTag(tag)
    val choices = selectableManagedOutbounds(state)
    choices.firstOrNull { choice -> choice.tag == outboundTag }
        ?.label
        ?.takeIf { label -> label.isNotBlank() }
        ?.let { return it }
    val resolvedTag = resolveRuntimeManagedTag(outboundTag, state.currentManagedTagsByIdentity())
    if (resolvedTag == outboundTag) return null
    return choices.firstOrNull { choice -> choice.tag == resolvedTag }
        ?.label
        ?.takeIf { label -> label.isNotBlank() }
}

/**
 * Follows the global selector down through nested groups to the node that
 * actually carries traffic.
 */
internal fun activeSingBoxNodeTag(proxies: SingBoxProxiesState): String? {
    val groups = proxies.groups
    val root = groups.firstOrNull { group -> group.name == APP_GLOBAL_SELECTOR } ?: groups.firstOrNull()
    var name = root?.now?.takeIf { it.isNotBlank() } ?: return null
    repeat(groups.size) {
        val group = groups.firstOrNull { candidate -> candidate.name == name } ?: return name
        val next = group.now.takeIf { it.isNotBlank() && it != name } ?: return name
        name = next
    }
    return name
}

internal fun prioritizeGlobalSingBoxProxyGroup(
    proxies: SingBoxProxiesState,
): SingBoxProxiesState {
    val (globalSelector, remainingGroups) = proxies.groups.partition { group ->
        group.name == APP_GLOBAL_SELECTOR
    }
    return proxies.copy(groups = globalSelector + remainingGroups)
}

internal fun reduceSingBoxProxyNodeNames(
    group: SingBoxProxyGroup?,
    proxies: SingBoxProxiesState,
    query: String,
    sort: Int,
    displayNames: Map<String, String> = emptyMap(),
    testingBaselines: Map<String, Long> = emptyMap(),
    failedNodes: Set<String> = emptySet(),
    protocolTypes: Map<String, String> = emptyMap(),
): List<String> {
    val keyword = query.trim()
    return group?.all
        ?.filter { nodeName ->
            val node = proxies.node(nodeName)
            val protocolType = protocolTypes[nodeName] ?: node.type
            val displayType = protocolType.displaySingBoxProtocolName()
            keyword.isEmpty() ||
                node.name.contains(keyword, ignoreCase = true) ||
                node.runtimeId.contains(keyword, ignoreCase = true) ||
                displayNames[nodeName]?.contains(keyword, ignoreCase = true) == true ||
                protocolType.contains(keyword, ignoreCase = true) ||
                displayType.contains(keyword, ignoreCase = true)
        }
        ?.sortSingBoxProxyNodeNames(
            proxies = proxies,
            sort = resolveSingBoxProxySort(sort),
            displayNames = displayNames,
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
        )
        .orEmpty()
}

internal data class SingBoxProxyGroupSection(
    val group: SingBoxProxyGroup,
    val nodes: List<String>,
)

internal fun reduceSingBoxProxyGroupSections(
    proxies: SingBoxProxiesState,
    query: String,
    sort: Int,
    displayNamesForGroup: (SingBoxProxyGroup) -> Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
    protocolTypes: Map<String, String> = emptyMap(),
): List<SingBoxProxyGroupSection> {
    val keyword = query.trim()
    return proxies.groups.mapNotNull { group ->
        val matchesGroup = group.displayName.contains(keyword, ignoreCase = true) ||
            group.name.contains(keyword, ignoreCase = true)
        val nodes = reduceSingBoxProxyNodeNames(
            group = group,
            proxies = proxies,
            query = if (matchesGroup) "" else keyword,
            sort = sort,
            displayNames = displayNamesForGroup(group),
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
            protocolTypes = protocolTypes,
        )
        if (matchesGroup || nodes.isNotEmpty()) SingBoxProxyGroupSection(group, nodes) else null
    }
}

internal fun resolveSingBoxProxyLayout(layout: Int, isWideScreen: Boolean): Int {
    return when (layout) {
        SingBoxProxyLayoutSingle, SingBoxProxyLayoutDouble, SingBoxProxyLayoutMultiple -> layout
        SingBoxProxyLayoutAuto -> if (isWideScreen) SingBoxProxyLayoutMultiple else SingBoxProxyLayoutDouble
        else -> if (isWideScreen) SingBoxProxyLayoutMultiple else SingBoxProxyLayoutDouble
    }
}

internal fun resolveSingBoxProxyColumns(layout: Int): Int {
    return when (layout) {
        SingBoxProxyLayoutSingle -> 1
        SingBoxProxyLayoutMultiple -> 3
        else -> 2
    }
}

internal fun resolveSingBoxProxySort(sort: Int): Int {
    return when (sort) {
        SingBoxProxySortName, SingBoxProxySortDelay -> sort
        else -> SingBoxProxySortDefault
    }
}

internal fun isSingBoxProxyNodeCurrent(
    group: SingBoxProxyGroup,
    nodeName: String,
    pendingSelections: Map<String, String>,
): Boolean {
    return (pendingSelections[group.name] ?: group.now) == nodeName
}

internal data class SingBoxProxySelectionBehavior(
    val canSelect: Boolean,
    val cardEnabled: Boolean,
)

internal fun buildOfflineSingBoxProxiesState(appState: AppState): SingBoxProxiesState =
    buildHurgeProxiesState(appState = appState, liveGroups = emptyList())

/**
 * Builds proxy groups and members from [appState] using `honk` compiled identifier conventions,
 * overlaid with any live [HonkGroupSummary] selections reported by `/api/v1/groups`.
 */
internal fun buildHurgeProxiesState(
    appState: AppState,
    liveGroups: List<HonkGroupSummary> = emptyList(),
): SingBoxProxiesState {
    val canonicalState = appState.withCanonicalManagedTagReferences()
    val usedGlobalNames = mutableSetOf("direct", "block")
    val honkTagByManagedTag = LinkedHashMap<String, String>()
    val managedTagByHonkTag = LinkedHashMap<String, String>()
    val typeByTag = LinkedHashMap<String, String>().apply {
        put(APP_DIRECT_OUTBOUND, "direct")
        put("direct", "direct")
        put("block", "block")
    }
    honkTagByManagedTag[APP_DIRECT_OUTBOUND] = "direct"
    managedTagByHonkTag["direct"] = APP_DIRECT_OUTBOUND

    val enabledGroupIds = canonicalState.outboundGroups.filter { it.enabled }.map { it.id }.toSet()
    val sortedOutbounds = canonicalState.outbounds
        .filter { it.groupId in enabledGroupIds }
        .sortedWith(compareBy({ it.groupId }, { it.id }))
    val enabledOutboundTags = mutableListOf<String>()

    for (outbound in sortedOutbounds) {
        val baseTag = HonkDaeQuoting.sanitizeNodeTag(outbound.remarks, fallback = "node_${outbound.id}")
        val honkTag = allocateUniqueGroupOrNodeName(baseTag, usedGlobalNames)
        honkTagByManagedTag[outbound.tag] = honkTag
        managedTagByHonkTag[honkTag] = outbound.tag
        typeByTag[outbound.tag] = outbound.type
        enabledOutboundTags += outbound.tag
    }

    for (endpoint in canonicalState.endpoints) {
        val baseName = HonkDaeQuoting.sanitizeTailscaleName(endpoint.remarks, fallback = "ts-${endpoint.id}")
        val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
        honkTagByManagedTag[endpoint.tag] = honkName
        managedTagByHonkTag[honkName] = endpoint.tag
        typeByTag[endpoint.tag] = endpoint.type
    }

    val liveByName = liveGroups.associateBy { it.name }
    val liveById = liveGroups.associateBy { it.id }

    fun findLiveGroup(honkName: String, displayName: String? = null): HonkGroupSummary? =
        liveById[honkName]
            ?: liveByName[honkName]
            ?: displayName?.let { liveByName[it] }

    val selectorHonkNames = canonicalState.selectors.associate { selector ->
        val baseName = HonkDaeQuoting.sanitizeGroupName(selector.remarks, fallback = "group_${selector.id}")
        val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
        honkTagByManagedTag[selector.tag] = honkName
        managedTagByHonkTag[honkName] = selector.tag
        typeByTag[selector.tag] = selector.type
        selector.id to honkName
    }

    val groupMembersByRef = canonicalState.selectorGroupMembersByReference()
    val groups = mutableListOf<SingBoxProxyGroup>()
    val matchedLiveIds = mutableSetOf<String>()

    canonicalState.outboundGroups
        .filter { it.enabled }
        .forEach { outboundGroup ->
            val groupRef = managedOutboundGroupSelectorTag(outboundGroup.id, outboundGroup.name)
            val members = groupMembersByRef[groupRef].orEmpty()
            if (members.isEmpty()) return@forEach
            val baseName = HonkDaeQuoting.sanitizeGroupName(outboundGroup.name, fallback = "sub_${outboundGroup.id}")
            val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
            honkTagByManagedTag[groupRef] = honkName
            managedTagByHonkTag[honkName] = groupRef
            typeByTag[groupRef] = SingBoxSelectorTypeSelector
            val live = findLiveGroup(honkName, outboundGroup.name)
            if (live != null) matchedLiveIds += live.id
            val isReferencedInDae = outboundGroup.exposeSelector ||
                canonicalState.selectors.any { groupRef in it.outbounds } ||
                canonicalState.routeRules.any { it.payloadMatches(groupRef) } ||
                live != null
            if (!isReferencedInDae) return@forEach
            val liveSelection = live?.selection?.tcpMemberId
                ?.let { memberId -> managedTagByHonkTag[memberId] ?: memberId }
            val resolvedNow = liveSelection
                ?: canonicalState.selectorSelections[groupRef]?.takeIf { it in members }
                ?: members.firstOrNull().orEmpty()
            groups += SingBoxProxyGroup(
                name = groupRef,
                id = live?.id ?: honkName,
                type = live?.policy?.kind ?: SingBoxSelectorTypeSelector,
                displayName = outboundGroup.name,
                now = resolvedNow,
                all = members,
                icon = live?.icon.orEmpty(),
            )
        }

    canonicalState.selectors.forEach { selector ->
        val honkName = selectorHonkNames.getValue(selector.id)
        val rawMembers = if (selector.nodeNameRegex.isNotBlank()) {
            canonicalState.selectorRegexMemberTags(selector)
        } else {
            selector.outbounds
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
        }
        val live = findLiveGroup(honkName, selector.remarks)
        if (live != null) matchedLiveIds += live.id
        val liveSelection = live?.selection?.tcpMemberId
            ?.let { memberId -> managedTagByHonkTag[memberId] ?: memberId }
        val persisted = canonicalState.selectorSelections[selector.tag]?.takeIf { it in rawMembers }
        val defaultSelection = selector.default.takeIf { it in rawMembers } ?: rawMembers.firstOrNull().orEmpty()
        val resolvedNow = liveSelection ?: persisted ?: defaultSelection
        groups += SingBoxProxyGroup(
            name = selector.tag,
            id = live?.id ?: honkName,
            type = live?.policy?.kind ?: selector.type,
            displayName = selector.remarks.ifBlank { honkName },
            now = resolvedNow,
            all = rawMembers,
            icon = live?.icon.orEmpty(),
            testUrl = selector.url,
        )
    }

    if (canonicalState.selectors.isEmpty() && enabledOutboundTags.isNotEmpty()) {
        val proxyName = allocateUniqueGroupOrNodeName("proxy", usedGlobalNames)
        val live = findLiveGroup(proxyName, "proxy")
        if (live != null) matchedLiveIds += live.id
        val liveSelection = live?.selection?.tcpMemberId
            ?.let { memberId -> managedTagByHonkTag[memberId] ?: memberId }
        val persisted = canonicalState.selectorSelections[APP_GLOBAL_SELECTOR]
            ?.takeIf { it in enabledOutboundTags }
        val resolvedNow = liveSelection ?: persisted ?: enabledOutboundTags.firstOrNull().orEmpty()
        groups += SingBoxProxyGroup(
            name = APP_GLOBAL_SELECTOR,
            id = live?.id ?: proxyName,
            type = live?.policy?.kind ?: SingBoxSelectorTypeSelector,
            now = resolvedNow,
            all = enabledOutboundTags,
            icon = live?.icon.orEmpty(),
        )
    }

    for (live in liveGroups) {
        if (live.id in matchedLiveIds) continue
        val resolvedNow = live.selection?.tcpMemberId
            ?.let { memberId -> managedTagByHonkTag[memberId] ?: memberId }
            .orEmpty()
        val members = listOfNotNull(resolvedNow.takeIf(String::isNotBlank))
        groups += SingBoxProxyGroup(
            name = live.name,
            id = live.id,
            type = live.policy.kind,
            displayName = live.name,
            now = resolvedNow,
            all = members,
            icon = live.icon.orEmpty(),
        )
    }

    val nodes = (groups.asSequence().flatMap { it.all.asSequence() } + enabledOutboundTags.asSequence())
        .distinct()
        .map { tag ->
            SingBoxProxyNode(
                name = tag,
                type = typeByTag[tag] ?: "Proxy",
                runtimeId = honkTagByManagedTag[tag] ?: tag,
            )
        }
        .toList()
    return SingBoxProxiesState(
        groups = groups,
        nodes = nodes,
        nodeByName = nodes.associateBy(SingBoxProxyNode::name),
        updatedAtMillis = if (liveGroups.isNotEmpty()) System.currentTimeMillis() else 0L,
    )
}

private fun app.SingBoxRouteRuleState.payloadMatches(targetTag: String): Boolean =
    outbound == targetTag || logicalRules.any { it.payloadMatches(targetTag) }

private fun allocateUniqueGroupOrNodeName(base: String, used: MutableSet<String>): String {
    if (used.add(base)) return base
    var suffix = 2
    while (true) {
        val candidate = "${base}_$suffix"
        if (used.add(candidate)) return candidate
        suffix++
    }
}

internal fun resolveSingBoxProxySelectionBehavior(
    group: SingBoxProxyGroup,
    runtimeAvailable: Boolean,
    offlineSelectionAvailable: Boolean = false,
): SingBoxProxySelectionBehavior {
    return when (group.type.normalizedSingBoxGroupType()) {
        "select", "selector" -> SingBoxProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable || offlineSelectionAvailable,
        )
        "fallback" -> SingBoxProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable,
        )
        "urltest", "min", "minmovingavg", "minavg10", "random", "fixed" -> SingBoxProxySelectionBehavior(
            canSelect = false,
            cardEnabled = true,
        )
        else -> SingBoxProxySelectionBehavior(
            canSelect = false,
            cardEnabled = false,
        )
    }
}

internal fun isSingBoxProxyGroupSelectable(group: SingBoxProxyGroup): Boolean {
    return resolveSingBoxProxySelectionBehavior(
        group = group,
        runtimeAvailable = true,
    ).canSelect
}

internal fun isSingBoxProxySelectionPersistent(group: SingBoxProxyGroup): Boolean {
    return when (group.type.normalizedSingBoxGroupType()) {
        "select", "selector" -> true
        else -> false
    }
}

private fun List<String>.sortSingBoxProxyNodeNames(
    proxies: SingBoxProxiesState,
    sort: Int,
    displayNames: Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): List<String> {
    return when (sort) {
        SingBoxProxySortName -> sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        SingBoxProxySortDelay -> sortedWith(
            compareBy<String> { nodeName ->
                val node = proxies.node(nodeName)
                when (resolveSingBoxProxyDelayStatus(
                    nodeName = nodeName,
                    delay = node.delay,
                    delayUpdatedAtEpochSeconds = node.delayUpdatedAtEpochSeconds,
                    testingBaselines = testingBaselines,
                    failedNodes = failedNodes,
                )) {
                    SingBoxProxyDelayStatus.Measured -> node.delay.toSingBoxProxyDelaySortValue()
                    SingBoxProxyDelayStatus.Testing -> {
                        if (node.delay != null && node.delay >= 0) {
                            node.delay.toSingBoxProxyDelaySortValue()
                        } else {
                            Int.MAX_VALUE
                        }
                    }
                    SingBoxProxyDelayStatus.Failed -> Int.MAX_VALUE - 1
                    SingBoxProxyDelayStatus.NotTested -> Int.MAX_VALUE
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        else -> this
    }
}

private fun Int?.toSingBoxProxyDelaySortValue(): Int {
    return when {
        this == null -> Int.MAX_VALUE
        this < 0 -> Int.MAX_VALUE - 1
        else -> this
    }
}

private fun String.normalizedSingBoxGroupType(): String {
    return trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
}
