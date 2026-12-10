// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

import app.AppState
import app.HurgeSelectorTypeSelector
import app.currentManagedTagsByIdentity
import app.managedOutboundGroupSelectorTag
import app.modes.HurgeProxyLayoutAuto
import app.modes.HurgeProxyLayoutDouble
import app.modes.HurgeProxyLayoutMultiple
import app.modes.HurgeProxyLayoutSingle
import app.modes.HurgeProxySortDefault
import app.modes.HurgeProxySortDelay
import app.modes.HurgeProxySortName
import app.outboundSelectionTag
import app.resolveRuntimeManagedTag
import app.selectableManagedOutbounds
import app.selectorRegexMemberTags
import app.withCanonicalManagedTagReferences
import engine.honk.config.DefaultSelectorNodeInput
import engine.honk.config.HonkDaeQuoting
import engine.honk.config.HonkDefaultSelectorGroups
import engine.honk.runtime.HonkGroupSummary
import engine.honk.runtime.HonkNodeDelay
import engine.network.APP_DIRECT_OUTBOUND
import engine.network.APP_GLOBAL_SELECTOR
import features.selector.selectorGroupMembersByReference

internal enum class HurgeProxyDelayStatus {
    NotTested,
    Testing,
    Measured,
    Failed,
}

internal fun hurgeProxyNodeGridItemKey(name: String, index: Int, delaySortEnabled: Boolean, groupName: String): String =
    if (delaySortEnabled) "delay-slot:${groupName.length}:$groupName:$index" else "node:${groupName.length}:$groupName:$name"

internal fun resolveHurgeProxyDelayStatus(
    nodeName: String,
    delay: Int?,
    delayUpdatedAtEpochSeconds: Long?,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): HurgeProxyDelayStatus {
    val testingBaseline = testingBaselines[nodeName]
    val hasFreshMeasuredDelay =
        delay != null &&
            delay >= 0 &&
            delayUpdatedAtEpochSeconds != null &&
            testingBaseline != null &&
            delayUpdatedAtEpochSeconds > testingBaseline
    return when {
        hasFreshMeasuredDelay -> HurgeProxyDelayStatus.Measured
        testingBaseline != null -> HurgeProxyDelayStatus.Testing
        nodeName in failedNodes -> HurgeProxyDelayStatus.Failed
        delay != null && delay >= 0 -> HurgeProxyDelayStatus.Measured
        delay != null -> HurgeProxyDelayStatus.Failed
        else -> HurgeProxyDelayStatus.NotTested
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
internal fun activeHurgeNodeTag(proxies: HurgeProxiesState): String? {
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

internal fun prioritizeGlobalHurgeProxyGroup(
    proxies: HurgeProxiesState,
): HurgeProxiesState {
    val (globalSelector, remainingGroups) = proxies.groups.partition { group ->
        group.name == APP_GLOBAL_SELECTOR
    }
    return proxies.copy(groups = globalSelector + remainingGroups)
}

internal fun reduceHurgeProxyNodeNames(
    group: HurgeProxyGroup?,
    proxies: HurgeProxiesState,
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
            val displayType = protocolType.displayHurgeProtocolName()
            keyword.isEmpty() ||
                node.name.contains(keyword, ignoreCase = true) ||
                node.runtimeId.contains(keyword, ignoreCase = true) ||
                displayNames[nodeName]?.contains(keyword, ignoreCase = true) == true ||
                protocolType.contains(keyword, ignoreCase = true) ||
                displayType.contains(keyword, ignoreCase = true)
        }
        ?.sortHurgeProxyNodeNames(
            proxies = proxies,
            sort = resolveHurgeProxySort(sort),
            displayNames = displayNames,
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
        )
        .orEmpty()
}

internal data class HurgeProxyGroupSection(
    val group: HurgeProxyGroup,
    val nodes: List<String>,
)

internal fun reduceHurgeProxyGroupSections(
    proxies: HurgeProxiesState,
    query: String,
    sort: Int,
    displayNamesForGroup: (HurgeProxyGroup) -> Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
    protocolTypes: Map<String, String> = emptyMap(),
): List<HurgeProxyGroupSection> {
    val keyword = query.trim()
    return proxies.groups.mapNotNull { group ->
        val matchesGroup = group.displayName.contains(keyword, ignoreCase = true) ||
            group.name.contains(keyword, ignoreCase = true)
        val nodes = reduceHurgeProxyNodeNames(
            group = group,
            proxies = proxies,
            query = if (matchesGroup) "" else keyword,
            sort = sort,
            displayNames = displayNamesForGroup(group),
            testingBaselines = testingBaselines,
            failedNodes = failedNodes,
            protocolTypes = protocolTypes,
        )
        if (matchesGroup || nodes.isNotEmpty()) HurgeProxyGroupSection(group, nodes) else null
    }
}

internal fun resolveHurgeProxyLayout(layout: Int, isWideScreen: Boolean): Int {
    return when (layout) {
        HurgeProxyLayoutSingle, HurgeProxyLayoutDouble, HurgeProxyLayoutMultiple -> layout
        HurgeProxyLayoutAuto -> if (isWideScreen) HurgeProxyLayoutMultiple else HurgeProxyLayoutDouble
        else -> if (isWideScreen) HurgeProxyLayoutMultiple else HurgeProxyLayoutDouble
    }
}

internal fun resolveHurgeProxyColumns(layout: Int): Int {
    return when (layout) {
        HurgeProxyLayoutSingle -> 1
        HurgeProxyLayoutMultiple -> 3
        else -> 2
    }
}

internal fun resolveHurgeProxySort(sort: Int): Int {
    return when (sort) {
        HurgeProxySortName, HurgeProxySortDelay -> sort
        else -> HurgeProxySortDefault
    }
}

internal fun isHurgeProxyNodeCurrent(
    group: HurgeProxyGroup,
    nodeName: String,
    pendingSelections: Map<String, String>,
): Boolean {
    return (pendingSelections[group.name] ?: group.now) == nodeName
}

internal data class HurgeProxySelectionBehavior(
    val canSelect: Boolean,
    val cardEnabled: Boolean,
)

internal fun buildOfflineHurgeProxiesState(appState: AppState): HurgeProxiesState =
    buildHurgeProxiesState(appState = appState, liveGroups = emptyList())

/**
 * Builds proxy groups and members from [appState] using `honk` compiled identifier conventions,
 * overlaid with any live [HonkGroupSummary] selections reported by `/api/v1/groups`.
 */
internal fun buildHurgeProxiesState(
    appState: AppState,
    liveGroups: List<HonkGroupSummary> = emptyList(),
    nodeDelays: Map<String, HonkNodeDelay> = emptyMap(),
): HurgeProxiesState {
    if (liveGroups.isNotEmpty()) {
        return buildOnlineHurgeProxiesState(
            appState = appState,
            liveGroups = liveGroups,
            nodeDelays = nodeDelays,
        )
    }
    return buildOfflineHurgeProxiesStateInternal(appState = appState, nodeDelays = nodeDelays)
}

/**
 * Online fast path: treats `honk`'s live `(group.id, member.id, member.name, member.kind)` as the
 * single source of truth so node names and selection UUIDs never drift from runtime state.
 * [appState] is consulted only as a read-only lookup for protocol badges and friendly group labels.
 */
private fun buildOnlineHurgeProxiesState(
    appState: AppState,
    liveGroups: List<HonkGroupSummary>,
    nodeDelays: Map<String, HonkNodeDelay>,
): HurgeProxiesState {
    val protocolByName = LinkedHashMap<String, String>().apply {
        put("direct", "direct")
        put("block", "block")
    }
    for (outbound in appState.outbounds) {
        if (outbound.remarks.isNotBlank()) {
            protocolByName.putIfAbsent(outbound.remarks, outbound.type)
            val sanitized = HonkDaeQuoting.sanitizeNodeTag(outbound.remarks, fallback = "node_${outbound.id}")
            protocolByName.putIfAbsent(sanitized, outbound.type)
        }
    }
    for (endpoint in appState.endpoints) {
        if (endpoint.remarks.isNotBlank()) {
            protocolByName.putIfAbsent(endpoint.remarks, endpoint.type)
            val sanitized = HonkDaeQuoting.sanitizeTailscaleName(endpoint.remarks, fallback = "ts-${endpoint.id}")
            protocolByName.putIfAbsent(sanitized, endpoint.type)
        }
    }

    val groupDisplayByHonkName = LinkedHashMap<String, String>().apply {
        put("Hong_Kong", "Hong Kong")
    }
    for (selector in appState.selectors) {
        if (selector.remarks.isNotBlank()) {
            val sanitized = HonkDaeQuoting.sanitizeGroupName(selector.remarks, fallback = "group_${selector.id}")
            groupDisplayByHonkName.putIfAbsent(sanitized, selector.remarks)
            groupDisplayByHonkName.putIfAbsent(selector.remarks, selector.remarks)
        }
    }
    for (group in appState.outboundGroups) {
        if (group.name.isNotBlank()) {
            val sanitized = HonkDaeQuoting.sanitizeGroupName(group.name, fallback = "sub_${group.id}")
            groupDisplayByHonkName.putIfAbsent(sanitized, group.name)
            groupDisplayByHonkName.putIfAbsent(group.name, group.name)
        }
    }

    val keyByMemberId = LinkedHashMap<String, String>()
    val memberIdByKey = LinkedHashMap<String, String>()
    val memberKindByKey = LinkedHashMap<String, String>()

    fun registerMember(memberId: String, memberName: String?, memberKind: String): String {
        if (memberId.isNotBlank()) {
            keyByMemberId[memberId]?.let { return it }
        }
        val baseKey = memberName?.takeIf(String::isNotBlank)?.let { raw ->
            if (memberKind == "group") groupDisplayByHonkName[raw] ?: raw else raw
        } ?: memberId
        val existingOwner = memberIdByKey[baseKey]
        val uniqueKey = if (existingOwner != null && memberId.isNotBlank() && existingOwner != memberId) {
            "$baseKey (${memberId.take(4)})"
        } else {
            baseKey
        }
        if (memberId.isNotBlank()) {
            keyByMemberId[memberId] = uniqueKey
            memberIdByKey[uniqueKey] = memberId
        }
        if (memberKind.isNotBlank()) {
            memberKindByKey.putIfAbsent(uniqueKey, memberKind)
        }
        return uniqueKey
    }

    val groups = liveGroups.map { live ->
        val memberKeys = live.members
            .map { member -> registerMember(member.id, member.name, member.kind) }
            .distinct()
        val selectedId = live.selection?.tcpMemberId?.takeIf(String::isNotBlank)
        val selectedKey = selectedId?.let { id ->
            val matched = live.members.firstOrNull { it.id == id }
            registerMember(id, matched?.name, matched?.kind.orEmpty())
        }.orEmpty()
        val isGlobalProxy = live.name.equals(HonkDefaultSelectorGroups.PROXY_GROUP_NAME, ignoreCase = true)
        val groupKey = if (isGlobalProxy) APP_GLOBAL_SELECTOR else live.name
        val displayName = groupDisplayByHonkName[live.name] ?: live.name
        HurgeProxyGroup(
            name = groupKey,
            id = live.id,
            type = live.policy.kind,
            displayName = displayName,
            now = selectedKey.ifBlank { memberKeys.firstOrNull().orEmpty() },
            all = memberKeys.ifEmpty { listOfNotNull(selectedKey.takeIf(String::isNotBlank)) },
            icon = live.icon.orEmpty(),
        )
    }

    val nodes = groups.asSequence()
        .flatMap { it.all.asSequence() }
        .distinct()
        .map { key ->
            val runtimeId = memberIdByKey[key] ?: key
            val isGroup = memberKindByKey[key] == "group"
            val delayInfo = nodeDelays[runtimeId] ?: nodeDelays[key]
            HurgeProxyNode(
                name = key,
                type = if (isGroup) HurgeSelectorTypeSelector else protocolByName[key] ?: "Proxy",
                delay = delayInfo?.delayMs,
                delayUpdatedAtEpochSeconds = delayInfo?.updatedAtEpochSeconds,
                runtimeId = runtimeId,
            )
        }
        .toList()

    return HurgeProxiesState(
        groups = groups,
        nodes = nodes,
        nodeByName = nodes.associateBy(HurgeProxyNode::name),
        updatedAtMillis = System.currentTimeMillis(),
    )
}

private fun buildOfflineHurgeProxiesStateInternal(
    appState: AppState,
    nodeDelays: Map<String, HonkNodeDelay> = emptyMap(),
): HurgeProxiesState {
    val liveGroups = emptyList<HonkGroupSummary>()
    val canonicalState = appState.withCanonicalManagedTagReferences()
    val usedGlobalNames = mutableSetOf("direct", "block")
    val honkTagByManagedTag = LinkedHashMap<String, String>()
    val managedTagByHonkTag = LinkedHashMap<String, String>()
    val managedTagByRemarks = LinkedHashMap<String, String>()
    val remarksByManagedTag = LinkedHashMap<String, String>()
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
        if (outbound.remarks.isNotBlank()) {
            managedTagByRemarks.putIfAbsent(outbound.remarks, outbound.tag)
            remarksByManagedTag[outbound.tag] = outbound.remarks
        }
        typeByTag[outbound.tag] = outbound.type
        enabledOutboundTags += outbound.tag
    }

    for (endpoint in canonicalState.endpoints) {
        val baseName = HonkDaeQuoting.sanitizeTailscaleName(endpoint.remarks, fallback = "ts-${endpoint.id}")
        val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
        honkTagByManagedTag[endpoint.tag] = honkName
        managedTagByHonkTag[honkName] = endpoint.tag
        if (endpoint.remarks.isNotBlank()) {
            managedTagByRemarks.putIfAbsent(endpoint.remarks, endpoint.tag)
            remarksByManagedTag[endpoint.tag] = endpoint.remarks
        }
        typeByTag[endpoint.tag] = endpoint.type
    }

    val liveByName = liveGroups.associateBy { it.name }
    val liveById = liveGroups.associateBy { it.id }
    val liveMemberNameById = LinkedHashMap<String, String>()
    val liveMemberIdByName = LinkedHashMap<String, String>()
    val liveMemberIdByTag = LinkedHashMap<String, String>()
    for (group in liveGroups) {
        for (member in group.members) {
            if (member.id.isNotBlank() && member.name.isNotBlank()) {
                liveMemberNameById.putIfAbsent(member.id, member.name)
                liveMemberIdByName.putIfAbsent(member.name, member.id)
                val sanitized = HonkDaeQuoting.sanitizeNodeTag(member.name, fallback = member.id)
                liveMemberIdByName.putIfAbsent(sanitized, member.id)
            }
        }
    }

    val tagByMemberId = LinkedHashMap<String, String>()

    fun resolveMemberToTag(memberId: String, memberName: String?, memberKind: String = ""): String {
        if (memberId.isNotBlank()) {
            tagByMemberId[memberId]?.let { return it }
        }
        val cleanName = memberName?.takeIf(String::isNotBlank)
        val candidate = if (cleanName != null) {
            val sanitized = HonkDaeQuoting.sanitizeNodeTag(cleanName, fallback = cleanName)
            managedTagByHonkTag[cleanName]
                ?: managedTagByRemarks[cleanName]
                ?: managedTagByHonkTag[sanitized]
                ?: cleanName
        } else {
            managedTagByHonkTag[memberId] ?: memberId
        }
        val existingMemberForTag = liveMemberIdByTag[candidate]
        val tag = if (existingMemberForTag != null && memberId.isNotBlank() && existingMemberForTag != memberId) {
            val fallbackTag = cleanName?.takeIf { liveMemberIdByTag[it] == null } ?: memberId
            fallbackTag
        } else {
            candidate
        }
        if (memberId.isNotBlank()) {
            liveMemberIdByTag[tag] = memberId
            tagByMemberId[memberId] = tag
        }
        if (memberKind == "group") {
            typeByTag.putIfAbsent(tag, HurgeSelectorTypeSelector)
        }
        return tag
    }

    fun resolveLiveMemberTags(live: HonkGroupSummary?): List<String> {
        if (live == null || live.members.isEmpty()) return emptyList()
        return live.members
            .map { member -> resolveMemberToTag(member.id, member.name, member.kind) }
            .distinct()
    }

    fun resolveLiveMemberTag(live: HonkGroupSummary?): String? {
        val memberId = live?.selection?.tcpMemberId?.takeIf(String::isNotBlank) ?: return null
        val member = live.members.firstOrNull { it.id == memberId }
        val memberName = member?.name?.takeIf(String::isNotBlank) ?: liveMemberNameById[memberId]
        return resolveMemberToTag(memberId, memberName, member?.kind.orEmpty())
    }

    fun findLiveGroup(honkName: String, displayName: String? = null): HonkGroupSummary? =
        liveById[honkName]
            ?: liveByName[honkName]
            ?: displayName?.let { liveByName[it] }

    val selectorHonkNames = canonicalState.selectors.associate { selector ->
        val baseName = HonkDaeQuoting.sanitizeGroupName(selector.remarks, fallback = "group_${selector.id}")
        val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
        honkTagByManagedTag[selector.tag] = honkName
        managedTagByHonkTag[honkName] = selector.tag
        if (selector.remarks.isNotBlank()) {
            managedTagByRemarks.putIfAbsent(selector.remarks, selector.tag)
            remarksByManagedTag[selector.tag] = selector.remarks
        }
        typeByTag[selector.tag] = selector.type
        selector.id to honkName
    }

    val groupMembersByRef = canonicalState.selectorGroupMembersByReference()
    val groups = mutableListOf<HurgeProxyGroup>()
    val matchedLiveIds = mutableSetOf<String>()

    canonicalState.outboundGroups
        .filter { it.enabled }
        .forEach { outboundGroup ->
            val groupRef = managedOutboundGroupSelectorTag(outboundGroup.id, outboundGroup.name)
            val staticMembers = groupMembersByRef[groupRef].orEmpty()
            if (staticMembers.isEmpty()) return@forEach
            val baseName = HonkDaeQuoting.sanitizeGroupName(outboundGroup.name, fallback = "sub_${outboundGroup.id}")
            val honkName = allocateUniqueGroupOrNodeName(baseName, usedGlobalNames)
            honkTagByManagedTag[groupRef] = honkName
            managedTagByHonkTag[honkName] = groupRef
            if (outboundGroup.name.isNotBlank()) {
                managedTagByRemarks.putIfAbsent(outboundGroup.name, groupRef)
                remarksByManagedTag[groupRef] = outboundGroup.name
            }
            typeByTag[groupRef] = HurgeSelectorTypeSelector
            val live = findLiveGroup(honkName, outboundGroup.name)
            if (live != null) matchedLiveIds += live.id
            val isReferencedInDae = outboundGroup.exposeSelector ||
                canonicalState.selectors.any { groupRef in it.outbounds } ||
                canonicalState.routeRules.any { it.payloadMatches(groupRef) } ||
                live != null
            if (!isReferencedInDae) return@forEach
            val resolvedMembers = resolveLiveMemberTags(live).ifEmpty { staticMembers }
            val liveSelection = resolveLiveMemberTag(live)
            val resolvedNow = liveSelection
                ?: canonicalState.selectorSelections[groupRef]?.takeIf { it in resolvedMembers }
                ?: resolvedMembers.firstOrNull().orEmpty()
            groups += HurgeProxyGroup(
                name = groupRef,
                id = live?.id ?: honkName,
                type = live?.policy?.kind ?: HurgeSelectorTypeSelector,
                displayName = outboundGroup.name,
                now = resolvedNow,
                all = resolvedMembers,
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
        val resolvedMembers = resolveLiveMemberTags(live).ifEmpty { rawMembers }
        val liveSelection = resolveLiveMemberTag(live)
        val persisted = canonicalState.selectorSelections[selector.tag]?.takeIf { it in resolvedMembers }
        val defaultSelection = selector.default.takeIf { it in resolvedMembers } ?: resolvedMembers.firstOrNull().orEmpty()
        val resolvedNow = liveSelection ?: persisted ?: defaultSelection
        groups += HurgeProxyGroup(
            name = selector.tag,
            id = live?.id ?: honkName,
            type = live?.policy?.kind ?: selector.type,
            displayName = selector.remarks.ifBlank { honkName },
            now = resolvedNow,
            all = resolvedMembers,
            icon = live?.icon.orEmpty(),
            testUrl = selector.url,
        )
    }

    if (canonicalState.selectors.isEmpty() && enabledOutboundTags.isNotEmpty()) {
        val defaultSpecs = HonkDefaultSelectorGroups.build(
            nodes = sortedOutbounds.map {
                DefaultSelectorNodeInput(id = it.tag, matchText = it.remarks.ifBlank { it.tag })
            },
            tailscaleIds = canonicalState.endpoints
                .filter { it.type.equals("tailscale", ignoreCase = true) }
                .map { it.tag },
        )
        val specHonkNameBySpec = defaultSpecs.associate { spec ->
            val honkName = allocateUniqueGroupOrNodeName(spec.honkName, usedGlobalNames)
            val groupKey = if (spec.honkName == HonkDefaultSelectorGroups.PROXY_GROUP_NAME) {
                APP_GLOBAL_SELECTOR
            } else {
                spec.honkName
            }
            honkTagByManagedTag[groupKey] = honkName
            managedTagByHonkTag[honkName] = groupKey
            managedTagByRemarks.putIfAbsent(spec.displayName, groupKey)
            remarksByManagedTag[groupKey] = spec.displayName
            typeByTag[groupKey] = HurgeSelectorTypeSelector
            spec.honkName to honkName
        }
        val synthesizedGroups = defaultSpecs.map { spec ->
            val honkName = specHonkNameBySpec.getValue(spec.honkName)
            val groupKey = if (spec.honkName == HonkDefaultSelectorGroups.PROXY_GROUP_NAME) {
                APP_GLOBAL_SELECTOR
            } else {
                spec.honkName
            }
            val live = findLiveGroup(honkName, spec.displayName)
                ?: if (groupKey == APP_GLOBAL_SELECTOR) findLiveGroup("proxy", "proxy") else null
            if (live != null) matchedLiveIds += live.id
            val staticMembers = (spec.nodeIds + spec.subgroupHonkNames.map { sub ->
                if (sub == HonkDefaultSelectorGroups.PROXY_GROUP_NAME) APP_GLOBAL_SELECTOR else sub
            }).distinct()
            val resolvedMembers = resolveLiveMemberTags(live).ifEmpty { staticMembers }
            val liveSelection = resolveLiveMemberTag(live)
            val persisted = canonicalState.selectorSelections[groupKey]
                ?.takeIf { it in resolvedMembers }
            val resolvedNow = liveSelection ?: persisted ?: resolvedMembers.firstOrNull().orEmpty()
            HurgeProxyGroup(
                name = groupKey,
                id = live?.id ?: honkName,
                type = live?.policy?.kind ?: HurgeSelectorTypeSelector,
                displayName = spec.displayName,
                now = resolvedNow,
                all = resolvedMembers,
                icon = live?.icon.orEmpty(),
            )
        }
        groups.addAll(0, synthesizedGroups)
    }

    for (live in liveGroups) {
        if (live.id in matchedLiveIds) continue
        val resolvedNow = resolveLiveMemberTag(live).orEmpty()
        val liveMemberTags = resolveLiveMemberTags(live)
        val members = liveMemberTags.ifEmpty { listOfNotNull(resolvedNow.takeIf(String::isNotBlank)) }
        groups += HurgeProxyGroup(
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
            val honkTag = honkTagByManagedTag[tag] ?: tag
            val remarks = remarksByManagedTag[tag]
            val resolvedRuntimeId = liveMemberIdByTag[tag]
                ?: liveMemberIdByName[honkTag]
                ?: remarks?.let { liveMemberIdByName[it] }
                ?: liveMemberIdByName[tag]
                ?: honkTag
            val delayInfo = nodeDelays[resolvedRuntimeId]
                ?: nodeDelays[honkTag]
                ?: remarks?.let { nodeDelays[it] }
                ?: nodeDelays[tag]
            HurgeProxyNode(
                name = tag,
                type = typeByTag[tag] ?: "Proxy",
                delay = delayInfo?.delayMs,
                delayUpdatedAtEpochSeconds = delayInfo?.updatedAtEpochSeconds,
                runtimeId = resolvedRuntimeId,
            )
        }
        .toList()
    return HurgeProxiesState(
        groups = groups,
        nodes = nodes,
        nodeByName = nodes.associateBy(HurgeProxyNode::name),
        updatedAtMillis = if (liveGroups.isNotEmpty()) System.currentTimeMillis() else 0L,
    )
}

private fun app.HurgeRouteRuleState.payloadMatches(targetTag: String): Boolean =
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

internal fun resolveHurgeProxySelectionBehavior(
    group: HurgeProxyGroup,
    runtimeAvailable: Boolean,
    offlineSelectionAvailable: Boolean = false,
): HurgeProxySelectionBehavior {
    return when (group.type.normalizedHurgeGroupType()) {
        "select", "selector" -> HurgeProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable || offlineSelectionAvailable,
        )
        "fallback" -> HurgeProxySelectionBehavior(
            canSelect = true,
            cardEnabled = runtimeAvailable,
        )
        "urltest", "min", "minmovingavg", "minavg10", "random", "fixed" -> HurgeProxySelectionBehavior(
            canSelect = false,
            cardEnabled = true,
        )
        else -> HurgeProxySelectionBehavior(
            canSelect = false,
            cardEnabled = false,
        )
    }
}

internal fun isHurgeProxyGroupSelectable(group: HurgeProxyGroup): Boolean {
    return resolveHurgeProxySelectionBehavior(
        group = group,
        runtimeAvailable = true,
    ).canSelect
}

internal fun isHurgeProxySelectionPersistent(group: HurgeProxyGroup): Boolean {
    return when (group.type.normalizedHurgeGroupType()) {
        "select", "selector" -> true
        else -> false
    }
}

private fun List<String>.sortHurgeProxyNodeNames(
    proxies: HurgeProxiesState,
    sort: Int,
    displayNames: Map<String, String>,
    testingBaselines: Map<String, Long>,
    failedNodes: Set<String>,
): List<String> {
    return when (sort) {
        HurgeProxySortName -> sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        HurgeProxySortDelay -> sortedWith(
            compareBy<String> { nodeName ->
                val node = proxies.node(nodeName)
                when (resolveHurgeProxyDelayStatus(
                    nodeName = nodeName,
                    delay = node.delay,
                    delayUpdatedAtEpochSeconds = node.delayUpdatedAtEpochSeconds,
                    testingBaselines = testingBaselines,
                    failedNodes = failedNodes,
                )) {
                    HurgeProxyDelayStatus.Measured -> node.delay.toHurgeProxyDelaySortValue()
                    HurgeProxyDelayStatus.Testing -> {
                        if (node.delay != null && node.delay >= 0) {
                            node.delay.toHurgeProxyDelaySortValue()
                        } else {
                            Int.MAX_VALUE
                        }
                    }
                    HurgeProxyDelayStatus.Failed -> Int.MAX_VALUE - 1
                    HurgeProxyDelayStatus.NotTested -> Int.MAX_VALUE
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { nodeName ->
                displayNames[nodeName] ?: proxies.node(nodeName).name
            },
        )
        else -> this
    }
}

private fun Int?.toHurgeProxyDelaySortValue(): Int {
    return when {
        this == null -> Int.MAX_VALUE
        this < 0 -> Int.MAX_VALUE - 1
        else -> this
    }
}

private fun String.normalizedHurgeGroupType(): String {
    return trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
}
