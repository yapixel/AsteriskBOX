// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dns

import app.SingBoxDnsRuleLogicalModeAnd
import app.SingBoxDnsRuleLogicalModeOr
import app.SingBoxDnsRuleMatchState
import app.SingBoxDnsRuleMatchers
import app.SingBoxDnsRuleState
import app.SingBoxDnsRuleTypeDefault
import app.SingBoxDnsRuleTypeLogical
import app.SingBoxDnsServerState
import engine.network.isCidrAddress
import engine.network.isIpAddress
import engine.network.singBoxRuleMatcherValueError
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

internal fun SingBoxDnsServerState.sanitized(): SingBoxDnsServerState =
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

internal fun SingBoxDnsRuleMatchState.sanitized(): SingBoxDnsRuleMatchState =
    copy(
        field = field.trim(),
        values = values.toTrimmedNonEmptyDistinctList(),
    )

internal fun SingBoxDnsRuleState.withoutInactiveFields(): SingBoxDnsRuleState {
    val matchRule = if (type == SingBoxDnsRuleTypeLogical) {
        copy(matches = emptyList(), ipVersion = "", network = emptyList())
    } else {
        copy(logicalMode = SingBoxDnsRuleLogicalModeAnd, logicalRules = emptyList())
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

internal fun SingBoxDnsRuleState.sanitized(): SingBoxDnsRuleState {
    val children = logicalRules.map(SingBoxDnsRuleState::sanitized)
    val lostMatcher = type != SingBoxDnsRuleTypeLogical && matches.any { match ->
        match.field.trim() !in SingBoxDnsRuleMatchers && match.values.any(String::isNotBlank)
    }
    val lostEnabledChild = type == SingBoxDnsRuleTypeLogical &&
        logicalRules.zip(children).any { (previous, updated) -> previous.enabled && !updated.enabled }
    return copy(
        enabled = enabled && !lostMatcher && !lostEnabledChild,
        remarks = remarks.trim(),
        type = type.takeIf { value ->
            value == SingBoxDnsRuleTypeDefault || value == SingBoxDnsRuleTypeLogical
        } ?: SingBoxDnsRuleTypeDefault,
        logicalMode = logicalMode.takeIf { value ->
            value == SingBoxDnsRuleLogicalModeAnd || value == SingBoxDnsRuleLogicalModeOr
        } ?: SingBoxDnsRuleLogicalModeAnd,
        logicalRules = children,
        matches = matches
            .map(SingBoxDnsRuleMatchState::sanitized)
            .filter { match -> match.field in SingBoxDnsRuleMatchers && match.values.isNotEmpty() }
            .groupBy(SingBoxDnsRuleMatchState::field)
            .map { (field, matches) ->
                SingBoxDnsRuleMatchState(
                    field = field,
                    values = matches.flatMap(SingBoxDnsRuleMatchState::values)
                        .toTrimmedNonEmptyDistinctList(),
                    encodeAsString = matches.any(SingBoxDnsRuleMatchState::encodeAsString),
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

internal fun SingBoxDnsRuleState.hasValidDnsRuleStructure(
    nested: Boolean = false,
    validateDisabledChildren: Boolean = true,
): Boolean {
    return when (type) {
        SingBoxDnsRuleTypeLogical -> {
            val enabledChildren = logicalRules.filter(SingBoxDnsRuleState::enabled)
            val childrenToValidate = if (validateDisabledChildren) {
                logicalRules
            } else {
                enabledChildren
            }
            logicalMode in setOf(SingBoxDnsRuleLogicalModeAnd, SingBoxDnsRuleLogicalModeOr) &&
                enabledChildren.isNotEmpty() &&
                childrenToValidate.all { child ->
                    child.hasValidDnsRuleStructure(
                        nested = true,
                        validateDisabledChildren = validateDisabledChildren,
                    )
                }
        }
        SingBoxDnsRuleTypeDefault ->
            (!nested || hasDefaultDnsMatchers()) && hasValidDnsResponseIpMatchers()
        else -> false
    }
}

private fun SingBoxDnsRuleState.hasValidDnsResponseIpMatchers(): Boolean {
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

private fun SingBoxDnsRuleState.hasDefaultDnsMatchers(): Boolean {
    if (ipVersion.toIntOrNull()?.let { it == 4 || it == 6 } == true) return true
    if (network.any { it == "tcp" || it == "udp" }) return true
    return matches.filter { it.field in SingBoxDnsRuleMatchers }.any { match ->
        when (match.field) {
            in DnsRuleBooleanMatchers -> match.values.singleOrNull()?.toBooleanStrictOrNull() == true
            in DnsConfigurationMatchFields -> match.values.any { isDnsConfigurationEntry(match.field, it) }
            "network_interface_address" -> match.values.all {
                singBoxRuleMatcherValueError(match.field, it, "invalid") == null
            } && match.values.isNotEmpty()
            "source_port", "port", "user_id" -> match.values.any { it.toIntOrNull() != null }
            else -> match.values.isNotEmpty()
        }
    }
}
