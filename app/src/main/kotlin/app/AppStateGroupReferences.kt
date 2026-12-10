// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app

import engine.network.APP_DIRECT_OUTBOUND
import engine.network.APP_GLOBAL_SELECTOR
import features.outbound.SupportedSingBoxProxyOutboundTypes
import features.selector.expandSelectorMemberReferences
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import utils.stringOrEmpty

/** Shared by outbound detour resolution and the reference picker's dependency graph. */
internal fun OutboundState.inheritedGroupDetour(
    groupDetour: String,
    parsed: JsonObject,
): String? {
    if (type !in SupportedSingBoxProxyOutboundTypes) return null
    val target = groupDetour.trim().takeIf(String::isNotEmpty) ?: return null
    if (target == tag) return null
    val explicit = parsed["detour"]
    if (explicit != null && (explicit as? JsonPrimitive)?.contentOrNull != "") return null
    return target
}

internal class GroupLandingTarget(
    val outbound: JsonObject,
    val members: List<GroupLandingTarget> = emptyList(),
) {
    val tag: String get() = outbound.stringOrEmpty("tag")
}

internal fun AppState.groupLandingTargets(
    outboundsByTag: Map<String, JsonObject>,
    editedGroupId: Int? = null,
): Map<String, GroupLandingTarget> {
    val selectorsByTag = selectors.filter { selector ->
        selector.type == SingBoxSelectorTypeSelector || selector.type == SingBoxSelectorTypeUrlTest
    }.associateBy { it.tag }
    val availableTags = outboundsByTag.keys + selectorsByTag.keys + endpoints.map { it.tag } +
        APP_DIRECT_OUTBOUND + APP_GLOBAL_SELECTOR
    val groupsWithLanding = outboundGroups
        .filter { it.enabled && (it.id == editedGroupId || it.landing.isNotBlank()) }
        .mapTo(mutableSetOf()) { managedOutboundGroupSelectorTag(it.id, it.name) }
    val resolved = mutableMapOf<String, GroupLandingTarget?>()
    val resolving = mutableSetOf<String>()

    fun resolve(tag: String): GroupLandingTarget? {
        if (tag in resolved) return resolved[tag]
        if (!resolving.add(tag)) return null
        val selector = selectorsByTag[tag]
        val target = if (selector == null) {
            val outbound = outboundsByTag[tag]
            val type = outbound?.stringOrEmpty("type").orEmpty()
            if (outbound != null && type in SupportedSingBoxProxyOutboundTypes && type != "shadowtls") {
                GroupLandingTarget(outbound)
            } else {
                null
            }
        } else if (selector.outbounds.any { it.trim() in groupsWithLanding }) {
            null
        } else {
            val references = expandSelectorMemberReferences(selector.outbounds, availableTags)
            val members = references.map(::resolve)
            if (members.isEmpty() || members.any { it == null }) {
                null
            } else {
                val synthetic = JsonObject(
                    mapOf(
                        "tag" to JsonPrimitive(tag),
                        "type" to JsonPrimitive(selector.type),
                    ),
                )
                GroupLandingTarget(synthetic, members.filterNotNull())
            }
        }
        resolving.remove(tag)
        resolved[tag] = target
        return target
    }

    return (outboundsByTag.keys + selectorsByTag.keys).mapNotNull { tag ->
        resolve(tag)?.let { tag to it }
    }.toMap()
}
