// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dns

import app.HurgeDnsRuleLogicalModeAnd
import app.HurgeDnsRuleLogicalModeOr
import app.HurgeDnsRuleMatchState
import app.HurgeDnsRuleMatchers
import app.HurgeDnsRuleState
import app.HurgeDnsRuleTypeDefault
import app.HurgeDnsRuleTypeLogical
import app.HurgeDnsServerState
import engine.network.isCidrAddress
import engine.network.isIpAddress
import engine.network.hurgeRuleMatcherValueError
import utils.toTrimmedNonEmptyDistinctList

internal val DnsConfigurationMatchFields = setOf("dns_server_address", "dns_search_domain")
internal val DnsConfigurationServerTypes =
    setOf("local", "dhcp", "resolved", "tailscale", "openvpn", "openconnect")

internal val DnsRuleBooleanMatchers = setOf(
    "query_dnssec",
    "source_ip_is_private",
    "network_is_expensive",
    "ip_is_private",
    "ip_accept_any",
)

internal fun dnsConfigurationEntryTag(entry: String): String = entry.substringBefore('=').trim()

internal fun mapDnsConfigurationTags(values: List<String>, resolve: (String) -> String): List<String> =
    values.map { entry ->
        if ('=' in entry) resolve(dnsConfigurationEntryTag(entry)) + "=" + entry.substringAfter('=')
        else entry
    }

internal fun isDnsConfigurationEntry(field: String, entry: String): Boolean {
    val separator = entry.indexOf('=')
    if (separator <= 0 || separator == entry.lastIndex) return false
    if (dnsConfigurationEntryTag(entry).isBlank()) return false
    val values = entry.substring(separator + 1).split(',').map(String::trim)
    return values.all { value ->
        when (field) {
            "dns_server_address" -> '%' !in value && (isIpAddress(value) || isCidrAddress(value))
            "dns_search_domain" -> value.isNotEmpty() && value.none { it.isWhitespace() || it in "=/" }
            else -> false
        }
    }
}

internal fun HurgeDnsServerState.sanitized(): HurgeDnsServerState =
    copy(
        remarks = remarks.trim(),
        type = type.trim().lowercase(),
        server = server.trim(),
        serverPort = serverPort.trim(),
        path = path.trim(),
        hostsResourceIds = hostsResourceIds.distinct(),
        predefinedHosts = predefinedHosts.toTrimmedNonEmptyDistinctList(),
        interfaceName = interfaceName.trim(),
        interfaceNames = interfaceNames.toTrimmedNonEmptyDistinctList(),
        inet4Range = inet4Range.trim(),
        inet6Range = inet6Range.trim(),
        endpoint = endpoint.trim(),
        service = service.trim(),
        neighborDomain = neighborDomain.toTrimmedNonEmptyDistinctList(),
        domainResolver = domainResolver.trim(),
        detour = detour.trim(),
        tlsServerName = tlsServerName.trim(),
        servers = servers.toTrimmedNonEmptyDistinctList(),
    )

internal fun HurgeDnsRuleMatchState.sanitized(): HurgeDnsRuleMatchState =
    copy(
        field = field.trim(),
        values = values.toTrimmedNonEmptyDistinctList(),
    )

internal fun HurgeDnsRuleState.withoutInactiveFields(): HurgeDnsRuleState {
    val matchRule = if (type == HurgeDnsRuleTypeLogical) {
        copy(matches = emptyList(), ipVersion = "", network = emptyList())
    } else {
        copy(logicalMode = HurgeDnsRuleLogicalModeAnd, logicalRules = emptyList())
    }
    val routeOptions = action in setOf("route", "evaluate", "route-options")
    val reject = action == "reject"
    val predefined = action == "predefined"
    return matchRule.copy(
        server = server.takeIf { action == "route" || action == "evaluate" }.orEmpty(),
        disableCache = routeOptions && disableCache,
        rewriteTtl = rewriteTtl.takeIf { routeOptions }.orEmpty(),
        timeout = timeout.takeIf { routeOptions }.orEmpty(),
        clientSubnet = clientSubnet.takeIf { routeOptions }.orEmpty(),
        rejectMethod = if (reject) rejectMethod else "default",
        noDrop = reject && rejectMethod != "drop" && noDrop,
        rcode = rcode.takeIf { predefined }.orEmpty(),
        answer = if (predefined) answer else emptyList(),
        ns = if (predefined) ns else emptyList(),
        extra = if (predefined) extra else emptyList(),
    )
}

internal fun HurgeDnsRuleState.sanitized(): HurgeDnsRuleState {
    val children = logicalRules.map(HurgeDnsRuleState::sanitized)
    val lostMatcher = type != HurgeDnsRuleTypeLogical && matches.any { match ->
        match.field.trim() !in HurgeDnsRuleMatchers && match.values.any(String::isNotBlank)
    }
    val lostEnabledChild = type == HurgeDnsRuleTypeLogical &&
        logicalRules.zip(children).any { (previous, updated) -> previous.enabled && !updated.enabled }
    return copy(
        enabled = enabled && !lostMatcher && !lostEnabledChild,
        remarks = remarks.trim(),
        type = type.takeIf { value ->
            value == HurgeDnsRuleTypeDefault || value == HurgeDnsRuleTypeLogical
        } ?: HurgeDnsRuleTypeDefault,
        logicalMode = logicalMode.takeIf { value ->
            value == HurgeDnsRuleLogicalModeAnd || value == HurgeDnsRuleLogicalModeOr
        } ?: HurgeDnsRuleLogicalModeAnd,
        logicalRules = children,
        matches = matches
            .map(HurgeDnsRuleMatchState::sanitized)
            .filter { match -> match.field in HurgeDnsRuleMatchers && match.values.isNotEmpty() }
            .groupBy(HurgeDnsRuleMatchState::field)
            .map { (field, matches) ->
                HurgeDnsRuleMatchState(
                    field = field,
                    values = matches.flatMap(HurgeDnsRuleMatchState::values)
                        .toTrimmedNonEmptyDistinctList(),
                    encodeAsString = matches.any(HurgeDnsRuleMatchState::encodeAsString),
                )
            },
        ipVersion = ipVersion.trim(),
        network = network.toTrimmedNonEmptyDistinctList(),
        action = action.trim(),
        server = server.trim(),
        rewriteTtl = rewriteTtl.trim(),
        timeout = timeout.trim(),
        clientSubnet = clientSubnet.trim(),
        rejectMethod = rejectMethod.trim(),
        rcode = rcode.trim(),
        answer = answer.toTrimmedNonEmptyDistinctList(),
        ns = ns.toTrimmedNonEmptyDistinctList(),
        extra = extra.toTrimmedNonEmptyDistinctList(),
    ).withoutInactiveFields()
}

internal fun HurgeDnsRuleState.hasValidDnsRuleStructure(
    nested: Boolean = false,
    validateDisabledChildren: Boolean = true,
): Boolean {
    return when (type) {
        HurgeDnsRuleTypeLogical -> {
            val enabledChildren = logicalRules.filter(HurgeDnsRuleState::enabled)
            val childrenToValidate = if (validateDisabledChildren) {
                logicalRules
            } else {
                enabledChildren
            }
            logicalMode in setOf(HurgeDnsRuleLogicalModeAnd, HurgeDnsRuleLogicalModeOr) &&
                enabledChildren.isNotEmpty() &&
                childrenToValidate.all { child ->
                    child.hasValidDnsRuleStructure(
                        nested = true,
                        validateDisabledChildren = validateDisabledChildren,
                    )
                }
        }
        HurgeDnsRuleTypeDefault ->
            (!nested || hasDefaultDnsMatchers()) && hasValidDnsResponseIpMatchers()
        else -> false
    }
}

private fun HurgeDnsRuleState.hasValidDnsResponseIpMatchers(): Boolean {
    val hasResponseIpMatcher = matches.any { match ->
        when (match.field) {
            "ip_cidr" -> match.values.isNotEmpty()
            "ip_is_private", "ip_accept_any" -> match.values.any { it == "true" }
            else -> false
        }
    }
    return !hasResponseIpMatcher || matches.any { match ->
        match.field == "match_response" && match.values.singleOrNull()?.let { value ->
            value.isNotBlank() && (match.encodeAsString || value != "false")
        } == true
    }
}

private fun HurgeDnsRuleState.hasDefaultDnsMatchers(): Boolean {
    if (ipVersion.toIntOrNull()?.let { it == 4 || it == 6 } == true) return true
    if (network.any { it == "tcp" || it == "udp" }) return true
    return matches.filter { it.field in HurgeDnsRuleMatchers }.any { match ->
        when (match.field) {
            in DnsRuleBooleanMatchers -> match.values.singleOrNull()?.toBooleanStrictOrNull() == true
            in DnsConfigurationMatchFields -> match.values.any { isDnsConfigurationEntry(match.field, it) }
            "network_interface_address" -> match.values.all {
                hurgeRuleMatcherValueError(match.field, it, "invalid") == null
            } && match.values.isNotEmpty()
            "source_port", "port", "user_id" -> match.values.any { it.toIntOrNull() != null }
            else -> match.values.isNotEmpty()
        }
    }
}
