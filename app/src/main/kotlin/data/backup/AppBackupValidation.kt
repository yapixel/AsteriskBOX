// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package data.backup

import app.OutboundGroupUpdateStatus
import app.HurgeDnsRuleState
import app.HurgeDnsServerState
import app.HurgeRouteRuleState

internal fun AppBackupData.validateForRestore() {
    requireValidIds("outbound group", outboundGroups, AppBackupOutboundGroup::id)
    requireValidIds("outbound", outbounds, AppBackupOutbound::id)
    requireValidIds("endpoint", endpoints, AppBackupEndpoint::id)
    requireValidIds("selector", selectors, AppBackupSelector::id)
    requireValidIds("route rule", routeRules, HurgeRouteRuleState::id)
    requireValidIds("DNS server", dnsServers, HurgeDnsServerState::id)
    requireValidIds("DNS rule", dnsRules, HurgeDnsRuleState::id)
    dnsRules.forEach { rule -> rule.requireValidLogicalChildIds("DNS rule ${rule.id}") }
    requireValidIds("custom resource file", customResourceFiles, AppBackupCustomResourceFile::id)

    val groupIds = outboundGroups.mapTo(mutableSetOf(), AppBackupOutboundGroup::id)
    outbounds.forEach { outbound ->
        require(outbound.groupId in groupIds) {
            "Outbound ${outbound.id} references missing group ${outbound.groupId}"
        }
    }
    outboundGroups.forEach { group ->
        require(
            OutboundGroupUpdateStatus.entries.any { status -> status.name == group.lastUpdateStatus },
        ) {
            "Unknown outbound group update status: ${group.lastUpdateStatus}"
        }
    }
}

private fun HurgeDnsRuleState.requireValidLogicalChildIds(parentLabel: String) {
    requireValidIds(
        "$parentLabel logical child",
        logicalRules,
        HurgeDnsRuleState::id,
    )
    logicalRules.forEach { child ->
        child.requireValidLogicalChildIds("$parentLabel logical child ${child.id}")
    }
}

private inline fun <T> requireValidIds(
    label: String,
    items: List<T>,
    idOf: (T) -> Int,
) {
    val ids = mutableSetOf<Int>()
    items.forEach { item ->
        val id = idOf(item)
        require(id > 0) { "$label ID must be positive" }
        require(id < Int.MAX_VALUE) { "$label ID is too large" }
        require(ids.add(id)) { "Duplicate $label ID: $id" }
    }
}
