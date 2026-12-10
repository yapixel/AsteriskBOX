// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dns

import app.HurgeDnsRuleState
import app.HurgeDnsRuleTypeLogical
import app.HurgeRouteRuleState
import app.HurgeRouteRuleTypeLogical

internal fun HurgeRouteRuleState.hasValidDnsConfigurationMatchers(tags: Set<String>): Boolean =
    if (type == HurgeRouteRuleTypeLogical) {
        logicalRules.all { it.hasValidDnsConfigurationMatchers(tags) }
    } else {
        validDnsConfigurationEntries("dns_server_address", dnsServerAddress, tags) &&
            validDnsConfigurationEntries("dns_search_domain", dnsSearchDomain, tags)
    }

internal fun HurgeDnsRuleState.hasValidDnsConfigurationMatchers(tags: Set<String>): Boolean =
    if (type == HurgeDnsRuleTypeLogical) {
        logicalRules.all { it.hasValidDnsConfigurationMatchers(tags) }
    } else {
        matches.filter { it.field in DnsConfigurationMatchFields }.all {
            validDnsConfigurationEntries(it.field, it.values, tags)
        }
    }

private fun validDnsConfigurationEntries(field: String, entries: List<String>, tags: Set<String>): Boolean =
    entries.all { dnsConfigurationEntryTag(it) in tags && isDnsConfigurationEntry(field, it) }

internal fun HurgeRouteRuleState.disableUnavailableDnsConfigurationReferences(
    availableTags: Set<String>,
): HurgeRouteRuleState {
    val children = logicalRules.map { it.disableUnavailableDnsConfigurationReferences(availableTags) }
    return copy(enabled = enabled && !hasUnavailableDnsConfigurationReferences(availableTags), logicalRules = children)
}

internal fun HurgeDnsRuleState.disableUnavailableDnsConfigurationReferences(
    availableTags: Set<String>,
): HurgeDnsRuleState {
    val children = logicalRules.map { it.disableUnavailableDnsConfigurationReferences(availableTags) }
    return copy(enabled = enabled && !hasUnavailableDnsConfigurationReferences(availableTags), logicalRules = children)
}

// Keep this check independent of enabled state: re-enabling a parent must not
// omit a child that was disabled by an earlier reference-pruning pass.
private fun HurgeRouteRuleState.hasUnavailableDnsConfigurationReferences(tags: Set<String>): Boolean =
    if (type == HurgeRouteRuleTypeLogical) {
        logicalRules.any { it.hasUnavailableDnsConfigurationReferences(tags) }
    } else {
        (dnsServerAddress + dnsSearchDomain).any { dnsConfigurationEntryTag(it) !in tags }
    }

private fun HurgeDnsRuleState.hasUnavailableDnsConfigurationReferences(tags: Set<String>): Boolean =
    if (type == HurgeDnsRuleTypeLogical) {
        logicalRules.any { it.hasUnavailableDnsConfigurationReferences(tags) }
    } else {
        matches.filter { it.field in DnsConfigurationMatchFields }.any { match ->
            match.values.any { dnsConfigurationEntryTag(it) !in tags }
        }
    }
