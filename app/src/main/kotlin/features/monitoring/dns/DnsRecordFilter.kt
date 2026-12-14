// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.dns

internal enum class DnsRecordFilter {
    Direct,
    Proxy,
    A,
    AAAA,
    HttpsOrSvcb,
    Answered,
    Failed,
    Timeout,
    Cached,
    Upstream,
    FakeIp,
    Local,
}

internal val DnsRouteFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.Direct,
    DnsRecordFilter.Proxy,
)

internal val DnsStatusFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.Answered,
    DnsRecordFilter.Failed,
    DnsRecordFilter.Timeout,
)

internal val DnsSourceFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.Cached,
    DnsRecordFilter.Upstream,
    DnsRecordFilter.FakeIp,
    DnsRecordFilter.Local,
)

internal val DnsQueryTypeFilters: List<DnsRecordFilter> = listOf(
    DnsRecordFilter.A,
    DnsRecordFilter.AAAA,
    DnsRecordFilter.HttpsOrSvcb,
)

private fun DnsRecord.matchesDnsFilter(filter: DnsRecordFilter): Boolean = when (filter) {
    DnsRecordFilter.Direct -> route == DnsRoute.Direct
    DnsRecordFilter.Proxy -> route == DnsRoute.Proxy
    DnsRecordFilter.Answered -> !failed
    DnsRecordFilter.Failed -> failed && event.status != "timeout"
    DnsRecordFilter.Timeout -> event.status == "timeout"
    DnsRecordFilter.Cached -> cached
    DnsRecordFilter.Upstream -> source == "upstream"
    DnsRecordFilter.FakeIp -> source == "fakeip"
    DnsRecordFilter.Local -> source == "local" || source == "hosts"
    DnsRecordFilter.A -> event.qtype == 1 || (event.qtype == 0 && event.answers.any { it.type == 1 })
    DnsRecordFilter.AAAA -> event.qtype == 28 || (event.qtype == 0 && event.answers.any { it.type == 28 })
    DnsRecordFilter.HttpsOrSvcb -> event.qtype == 64 || event.qtype == 65
}

private fun DnsRecord.matchesDnsQuery(term: String): Boolean {
    if (term.isEmpty()) return true
    return domain.contains(term, ignoreCase = true) ||
        recordType?.contains(term, ignoreCase = true) == true ||
        upstream.contains(term, ignoreCase = true) ||
        app.contains(term, ignoreCase = true) ||
        appPackage.contains(term, ignoreCase = true) ||
        event.uid?.toString()?.contains(term) == true ||
        event.outboundTag?.contains(term, ignoreCase = true) == true ||
        event.rcode?.let { dnsRcodeLabel(it).contains(term, ignoreCase = true) } == true ||
        event.answers.any { it.name.contains(term, ignoreCase = true) || it.data.contains(term, ignoreCase = true) }
}

internal fun filterDnsRecords(
    records: List<DnsRecord>,
    filters: List<DnsRecordFilter>,
    slowestFirst: Boolean,
    query: String,
    upstream: String? = null,
): List<DnsRecord> {
    val term = query.trim()
    val recent = records.asReversed()
    val matching = if (filters.isEmpty() && term.isEmpty() && upstream == null) recent else recent.filter { record ->
        (upstream == null || record.upstream == upstream) &&
            filters.all { record.matchesDnsFilter(it) } &&
            record.matchesDnsQuery(term)
    }
    return if (slowestFirst) matching.sortedByDescending { it.elapsedMillis } else matching
}
