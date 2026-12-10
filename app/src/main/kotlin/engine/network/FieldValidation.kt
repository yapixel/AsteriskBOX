// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package engine.network

import app.DefaultHurgeSnifferProtocols
import app.DefaultHurgeSnifferTimeout
import app.HurgeSnifferProtocols
import features.dns.DnsConfigurationMatchFields
import features.dns.DnsRuleBooleanMatchers
import features.dns.isDnsConfigurationEntry
import java.math.BigDecimal
import java.math.BigInteger

internal const val HurgeUnsigned16Max = 65_535
internal const val HurgeUnsigned32Max = 4_294_967_295L

internal fun isHurgeUnsigned16(value: String): Boolean =
    value.trim().toIntOrNull() in 0..HurgeUnsigned16Max

internal fun isHurgeUnsigned32(value: String): Boolean =
    value.trim().toLongOrNull() in 0..HurgeUnsigned32Max

internal fun isHurgePortRange(value: String): Boolean {
    val parts = value.trim().split(':', limit = 2)
    if (parts.size != 2 || parts.all(String::isBlank)) return false
    val start = parts[0].takeIf(String::isNotBlank)?.toIntOrNull()
    val end = parts[1].takeIf(String::isNotBlank)?.toIntOrNull()
    if (parts[0].isNotBlank() && start !in 0..HurgeUnsigned16Max) return false
    if (parts[1].isNotBlank() && end !in 0..HurgeUnsigned16Max) return false
    return start == null || end == null || start <= end
}

internal fun isHurgeDnsQueryType(value: String): Boolean {
    val normalized = value.trim()
    return isHurgeUnsigned16(normalized) || normalized in HurgeDnsQueryTypeNames
}

internal fun isHurgeDnsRCode(value: String): Boolean {
    val normalized = value.trim()
    return normalized.toIntOrNull() != null || normalized in HurgeDnsRCodeNames
}

private val HurgeDnsQueryTypeNames = setOf(
    "A", "AAAA", "AFSDB", "AMTRELAY", "ANY", "APL", "ATMA", "AVC", "AXFR",
    "CAA", "CDNSKEY", "CDS", "CERT", "CNAME", "CSYNC", "DHCID", "DLV",
    "DNAME", "DNSKEY", "DS", "EID", "EUI48", "EUI64", "GID", "GPOS",
    "HINFO", "HIP", "HTTPS", "IPSECKEY", "ISDN", "IXFR", "KEY", "KX",
    "L32", "L64", "LOC", "LP", "MAILA", "MAILB", "MB", "MD", "MF", "MG",
    "MINFO", "MR", "MX", "NAPTR", "NID", "NIMLOC", "NINFO", "NS",
    "NSAP-PTR", "NSEC", "NSEC3", "NSEC3PARAM", "NULL", "NXNAME", "NXT",
    "None", "OPENPGPKEY", "OPT", "PTR", "PX", "RESINFO", "RKEY", "RP",
    "RRSIG", "RT", "Reserved", "SIG", "SMIMEA", "SOA", "SPF", "SRV",
    "SSHFP", "SVCB", "TA", "TALINK", "TKEY", "TLSA", "TSIG", "TXT", "UID",
    "UINFO", "UNSPEC", "URI", "X25", "ZONEMD",
)

private val HurgeDnsRCodeNames = setOf(
    "NOERROR", "FORMERR", "SERVFAIL", "NXDOMAIN", "NOTIMP", "NOTIMPL",
    "REFUSED", "YXDOMAIN", "YXRRSET", "NXRRSET", "NOTAUTH", "NOTZONE",
    "DSOTYPENI", "BADSIG", "BADKEY", "BADTIME", "BADMODE", "BADNAME",
    "BADALG", "BADTRUNC", "BADCOOKIE",
)

internal fun hurgeRuleMatcherValueError(
    matcher: String,
    input: String,
    invalidMessage: String,
): String? {
    val value = input.trim()
    if (value.isEmpty()) return invalidMessage
    return when (matcher) {
        in DnsConfigurationMatchFields ->
            if (isDnsConfigurationEntry(matcher, value)) null else invalidMessage
        in DnsRuleBooleanMatchers ->
            if (value.toBooleanStrictOrNull() != null) null else invalidMessage
        "user_id" -> if (value.toIntOrNull() != null) null else invalidMessage
        "source_ip_cidr", "ip_cidr", "query_client_subnet" ->
            if (isIpAddress(value) || isCidrAddress(value)) null else invalidMessage
        in HurgeRuleAddressMapMatchers -> {
            val separator = value.indexOf('=')
            val name = value.substring(0, separator.coerceAtLeast(0)).trim()
            val addresses = if (separator in 1..<value.lastIndex) {
                value.substring(separator + 1).split(',').map(String::trim)
            } else {
                emptyList()
            }
            if (
                name.isNotEmpty() &&
                (matcher != "network_interface_address" || name in HurgeRuleNetworkTypes) &&
                addresses.isNotEmpty() &&
                addresses.all { address ->
                    isIpAddress(address) || isCidrAddress(address)
                }
            ) {
                null
            } else {
                invalidMessage
            }
        }
        "source_port", "port" ->
            if (isHurgeUnsigned16(value)) null else invalidMessage
        "query_type" ->
            if (isHurgeDnsQueryType(value)) null else invalidMessage
        "response_rcode" ->
            if (isHurgeDnsRCode(value)) null else invalidMessage
        "match_response" -> null
        "source_port_range", "port_range" ->
            if (isHurgePortRange(value)) null else invalidMessage
        "domain_regex", "process_path_regex", "package_name_regex" ->
            if (runCatching { Regex(value) }.isSuccess) null else invalidMessage
        else -> null
    }
}

private val HurgeRuleNetworkTypes = setOf("wifi", "cellular", "ethernet", "other")
private val HurgeRuleAddressMapMatchers = setOf("network_interface_address")

internal fun List<String>.sanitizedSnifferProtocols(): List<String> =
    map { value -> value.trim().lowercase() }
        .distinct()
        .filter(HurgeSnifferProtocols::contains)
        .ifEmpty { DefaultHurgeSnifferProtocols }

internal fun String.sanitizedSnifferTimeout(): String =
    trim().takeIf(::isNonNegativeHurgeDuration) ?: DefaultHurgeSnifferTimeout

internal fun isNonNegativeHurgeDuration(value: String): Boolean =
    hurgeDurationNanosOrNull(value)?.let { duration -> duration.signum() >= 0 } == true

internal fun isHurgeDurationNotGreaterThan(
    value: String,
    upperBound: String,
): Boolean {
    val duration = hurgeDurationNanosOrNull(value) ?: return false
    val maximum = hurgeDurationNanosOrNull(upperBound) ?: return false
    return duration <= maximum
}

internal fun hurgeDurationNanosOrNull(value: String): BigInteger? {
    val normalized = value.trim()
    if (!HurgeDurationRegex.matches(normalized)) {
        return null
    }

    val negative = normalized.startsWith('-')
    val unsigned = normalized.removePrefix("-").removePrefix("+")
    if (unsigned == "0") return BigInteger.ZERO

    val maxNanos = if (negative) NegativeDurationMagnitudeLimit else PositiveDurationLimit
    var totalNanos = BigInteger.ZERO
    DurationPartRegex.findAll(unsigned).forEach { match ->
        val amount = BigDecimal(match.groupValues[1])
        val unitNanos = DurationUnitNanos.getValue(match.groupValues[2])
        totalNanos += amount.multiply(unitNanos).toBigInteger()
        if (totalNanos > maxNanos) return null
    }
    return if (negative) totalNanos.negate() else totalNanos
}

private val HurgeDurationRegex = Regex(
    """^[+-]?(?:0|(?:(?:\d+(?:\.\d*)?|\.\d+)(?:ns|us|µs|μs|ms|s|m|h|d))+)$""",
)
private val DurationPartRegex = Regex(
    """(\d+(?:\.\d*)?|\.\d+)(ns|us|µs|μs|ms|s|m|h|d)""",
)
private val DurationUnitNanos = mapOf(
    "ns" to BigDecimal.ONE,
    "us" to BigDecimal("1000"),
    "µs" to BigDecimal("1000"),
    "μs" to BigDecimal("1000"),
    "ms" to BigDecimal("1000000"),
    "s" to BigDecimal("1000000000"),
    "m" to BigDecimal("60000000000"),
    "h" to BigDecimal("3600000000000"),
    "d" to BigDecimal("86400000000000"),
)
private val PositiveDurationLimit = BigInteger.valueOf(Long.MAX_VALUE)
private val NegativeDurationMagnitudeLimit = PositiveDurationLimit + BigInteger.ONE
