// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import app.HurgeDnsServerState
import app.HurgeEndpointState
import app.ManagedDirectOutboundTag
import app.OutboundGroupState
import app.OutboundState
import app.SupportedHonkDialModes
import engine.network.APP_GLOBAL_SELECTOR
import features.outbound.OutboundImportPipeline
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class DaeFullConfigImportResult(
    val updatedState: AppState,
    val subscriptionsAdded: Int,
    val nodesAdded: Int,
    val endpointsAdded: Int,
    val dnsServersAdded: Int,
    val groupsAdded: Int,
    val rulesAdded: Int,
) {
    val totalImported: Int
        get() = subscriptionsAdded + nodesAdded + endpointsAdded + dnsServersAdded + groupsAdded + rulesAdded
}

/**
 * Full-document importer for `honk` `.dae` configurations (`global`, `subscription`, `node`,
 * `tailscale`, `dns`, `group`, `routing`).
 */
internal object HonkDaeConfigImporter {
    private val keyValueRegex = Regex("""^([A-Za-z0-9_.-]+)\s*:\s*(.+)$""")
    private val subEntryWithBlockRegex = Regex("""^([^:{}]+?)\s*:\s*(['"])(.*?)\2\s*\{$""")
    private val subEntrySingleRegex = Regex("""^([^:{}]+?)\s*:\s*(['"])(.*?)\2$""")
    private val bareQuotedRegex = Regex("""^(['"])(.*?)\1$""")
    private val blockHeaderRegex = Regex("""^([^{}]+?)\s*\{$""")
    private val upstreamEntryRegex = Regex("""^([A-Za-z0-9_-]+)\s*:\s*(['"])(.*?)\2(?:\s*->\s*['"]?([A-Za-z0-9_ -]+)['"]?)?$""")

    private val daeSectionHeaderRegex = Regex(
        """(?m)^\s*(global|subscription|node|dns|group|routing|tailscale)\s*\{""",
    )

    fun looksLikeDaeConfig(text: String): Boolean {
        val trimmed = text.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty() || trimmed.startsWith("{") || trimmed.startsWith("[")) return false
        return daeSectionHeaderRegex.containsMatchIn(trimmed)
    }

    suspend fun importFullConfig(
        daeText: String,
        currentState: AppState,
    ): DaeFullConfigImportResult {
        var state = currentState

        // 1. global {}
        val globalProps = parseSimpleSectionProps(daeText, "global")
        val dialMode = globalProps["dial_mode"]?.trim()?.lowercase()
        val wanInterface = globalProps["wan_interface"]?.trim()
        val logLevel = globalProps["log_level"]?.trim()?.lowercase()
        val tcpCheckUrl = globalProps["tcp_check_url"]?.trim()
        if (dialMode != null && dialMode in SupportedHonkDialModes) {
            state = state.copy(honkDialMode = dialMode)
        }
        if (!wanInterface.isNullOrBlank()) {
            state = state.copy(honkWanInterface = wanInterface)
        }
        if (!logLevel.isNullOrBlank()) {
            state = state.copy(coreLogLevel = app.normalizeHonkLogLevel(logLevel))
        }
        if (!tcpCheckUrl.isNullOrBlank() && (tcpCheckUrl.startsWith("http://") || tcpCheckUrl.startsWith("https://"))) {
            state = state.copy(connectionTestUrl = tcpCheckUrl)
        }

        // 2. subscription {}
        val subResult = importSubscriptions(daeText, state)
        state = subResult.first
        val subscriptionsAdded = subResult.second

        // 3. node {}
        val nodeResult = importNodes(daeText, state)
        state = nodeResult.first
        val nodesAdded = nodeResult.second

        // 4. tailscale {}
        val tsResult = importTailscales(daeText, state)
        state = tsResult.first
        val endpointsAdded = tsResult.second

        // 5. group {}
        val groupResult = HonkDaeGroupImporter.importFromDae(daeText, state)
        state = state.copy(selectors = groupResult.updatedSelectors)

        // 6. dns {}
        val dnsResult = importDns(daeText, state)
        state = dnsResult.first
        val dnsServersAdded = dnsResult.second

        // 7. routing {} + fallback (prune any previously stored rules with broken regexes)
        val healedBaseState = state.copy(
            routeRules = state.routeRules.filter { rule ->
                rule.domainRegex.all { pattern -> runCatching { Regex(pattern) }.isSuccess }
            },
        )
        val ruleResult = HonkDaeRuleImporter.importFromDae(daeText, healedBaseState)
        val routingFallback = extractSectionFallback(daeText, "routing")
        val resolvedRouteFinal = routingFallback?.let { resolveFinalTarget(it, healedBaseState) }
        state = healedBaseState.copy(
            routeRules = ruleResult.updatedRules,
            routeFinal = resolvedRouteFinal ?: healedBaseState.routeFinal,
        )

        return DaeFullConfigImportResult(
            updatedState = state,
            subscriptionsAdded = subscriptionsAdded,
            nodesAdded = nodesAdded,
            endpointsAdded = endpointsAdded,
            dnsServersAdded = dnsServersAdded,
            groupsAdded = groupResult.addedCount,
            rulesAdded = ruleResult.addedCount,
        )
    }

    private fun importSubscriptions(daeText: String, state: AppState): Pair<AppState, Int> {
        val lines = extractTopLevelSectionLines(daeText, "subscription")
        if (lines.isEmpty()) return state to 0

        val existingByUrl = state.outboundGroups.associateBy { it.url.trim() }
        val existingByName = state.outboundGroups.associateBy { it.name.trim().lowercase() }
        var nextId = (state.outboundGroups.maxOfOrNull { it.id } ?: 0) + 1
        val created = mutableListOf<OutboundGroupState>()

        var inBlock = false
        var blockName = ""
        var blockUrl = ""
        var blockInterval = ""
        var blockUpdateViaProxy = false

        fun flushBlock() {
            val cleanUrl = blockUrl.trim()
            val cleanName = blockName.trim().ifBlank { "sub_$nextId" }
            if (cleanUrl.isNotEmpty() && cleanUrl !in existingByUrl && cleanName.lowercase() !in existingByName) {
                created += OutboundGroupState(
                    id = nextId++,
                    name = cleanName,
                    url = cleanUrl,
                    updateInterval = blockInterval,
                    updateViaProxy = blockUpdateViaProxy,
                    enabled = true,
                    exposeSelector = false,
                )
            }
            inBlock = false
            blockName = ""
            blockUrl = ""
            blockInterval = ""
            blockUpdateViaProxy = false
        }

        for (line in lines) {
            if (!inBlock) {
                val withBlock = subEntryWithBlockRegex.matchEntire(line)
                if (withBlock != null) {
                    inBlock = true
                    blockName = withBlock.groupValues[1].trim().trim('\'', '"')
                    blockUrl = withBlock.groupValues[3].trim()
                    continue
                }
                val single = subEntrySingleRegex.matchEntire(line)
                if (single != null) {
                    blockName = single.groupValues[1].trim().trim('\'', '"')
                    blockUrl = single.groupValues[3].trim()
                    flushBlock()
                    continue
                }
                val bare = bareQuotedRegex.matchEntire(line)
                if (bare != null && (bare.groupValues[2].startsWith("http://") || bare.groupValues[2].startsWith("https://"))) {
                    blockName = "sub_$nextId"
                    blockUrl = bare.groupValues[2].trim()
                    flushBlock()
                }
            } else {
                if (line == "}") {
                    flushBlock()
                    continue
                }
                val kv = keyValueRegex.matchEntire(line) ?: continue
                val key = kv.groupValues[1].lowercase()
                val value = kv.groupValues[2].trim().trim('\'', '"')
                when (key) {
                    "interval" -> blockInterval = value
                    "route" -> blockUpdateViaProxy = !value.equals("direct", ignoreCase = true)
                }
            }
        }
        if (inBlock) flushBlock()

        return if (created.isEmpty()) state to 0
        else state.copy(outboundGroups = state.outboundGroups + created) to created.size
    }

    private suspend fun importNodes(daeText: String, state: AppState): Pair<AppState, Int> {
        val lines = extractTopLevelSectionLines(daeText, "node")
        if (lines.isEmpty()) return state to 0

        val entries = mutableListOf<Pair<String?, String>>()
        for (line in lines) {
            val named = subEntrySingleRegex.matchEntire(line)
            if (named != null) {
                entries += named.groupValues[1].trim().trim('\'', '"') to named.groupValues[3].trim()
                continue
            }
            val bare = bareQuotedRegex.matchEntire(line)
            if (bare != null && "://" in bare.groupValues[2]) {
                entries += null to bare.groupValues[2].trim()
            }
        }
        if (entries.isEmpty()) return state to 0

        val existingGroup = state.outboundGroups.firstOrNull { it.name.equals("DAE Nodes", ignoreCase = true) }
        val groupId = existingGroup?.id ?: ((state.outboundGroups.maxOfOrNull { it.id } ?: 0) + 1)
        val updatedGroups = if (existingGroup != null) {
            state.outboundGroups
        } else {
            state.outboundGroups + OutboundGroupState(
                id = groupId,
                name = "DAE Nodes",
                enabled = true,
                exposeSelector = false,
            )
        }

        val existingJsonSet = state.outbounds.mapTo(mutableSetOf()) { it.json }
        var nextOutboundId = (state.outbounds.maxOfOrNull { it.id } ?: 0) + 1
        val created = mutableListOf<OutboundState>()

        for ((tag, uri) in entries) {
            val outcome = runCatching { OutboundImportPipeline.parseOutcome(uri) }.getOrNull() ?: continue
            val imported = outcome.accepted.firstOrNull() ?: continue
            if (imported.json in existingJsonSet) continue
            existingJsonSet += imported.json
            created += OutboundState(
                id = nextOutboundId++,
                groupId = groupId,
                remarks = tag?.takeIf(String::isNotBlank) ?: imported.remarks,
                type = imported.type,
                json = imported.json,
            )
        }

        return if (created.isEmpty()) state to 0
        else state.copy(outboundGroups = updatedGroups, outbounds = state.outbounds + created) to created.size
    }

    private fun importTailscales(daeText: String, state: AppState): Pair<AppState, Int> {
        val lines = extractTopLevelSectionLines(daeText, "tailscale")
        if (lines.isEmpty()) return state to 0

        val existingNames = state.endpoints.mapTo(mutableSetOf()) { it.remarks.trim().lowercase() }
        var nextId = (state.endpoints.maxOfOrNull { it.id } ?: 0) + 1
        val created = mutableListOf<HurgeEndpointState>()

        var currentName: String? = null
        val props = LinkedHashMap<String, String>()

        fun flush() {
            val name = currentName?.trim()?.takeIf(String::isNotEmpty) ?: return
            if (name.lowercase() !in existingNames) {
                val jsonObj = buildJsonObject {
                    put("type", "tailscale")
                    props["control_url"]?.let { put("control_url", it) }
                    props["auth_key"]?.let { put("auth_key", it) }
                    props["hostname"]?.let { put("hostname", it) }
                    props["ephemeral"]?.let { put("ephemeral", it.equals("true", ignoreCase = true)) }
                    props["accept_routes"]?.let { put("accept_routes", it.equals("true", ignoreCase = true)) }
                    props["exit_node"]?.let { put("exit_node", it) }
                    props["advertise_exit_node"]?.let { put("advertise_exit_node", it.equals("true", ignoreCase = true)) }
                    props["detour"]?.let { put("detour", it) }
                    props["advertise_routes"]?.let { raw ->
                        val items = raw.split(',').map { it.trim().trim('\'', '"') }.filter(String::isNotEmpty)
                        if (items.isNotEmpty()) put("advertise_routes", JsonArray(items.map(::JsonPrimitive)))
                    }
                    props["advertise_tags"]?.let { raw ->
                        val items = raw.split(',').map { it.trim().trim('\'', '"') }.filter(String::isNotEmpty)
                        if (items.isNotEmpty()) put("advertise_tags", JsonArray(items.map(::JsonPrimitive)))
                    }
                }
                created += HurgeEndpointState(
                    id = nextId++,
                    remarks = name,
                    type = "tailscale",
                    json = jsonObj.toString(),
                )
                existingNames += name.lowercase()
            }
            currentName = null
            props.clear()
        }

        for (line in lines) {
            if (currentName == null) {
                val header = blockHeaderRegex.matchEntire(line)
                if (header != null) {
                    currentName = header.groupValues[1].trim().trim('\'', '"')
                }
            } else if (line == "}") {
                flush()
            } else {
                val kv = keyValueRegex.matchEntire(line) ?: continue
                props[kv.groupValues[1].lowercase()] = kv.groupValues[2].trim().trim('\'', '"')
            }
        }
        flush()

        return if (created.isEmpty()) state to 0
        else state.copy(endpoints = state.endpoints + created) to created.size
    }

    private fun importDns(daeText: String, state: AppState): Pair<AppState, Int> {
        val dnsLines = extractTopLevelSectionLines(daeText, "dns")
        if (dnsLines.isEmpty()) return state to 0

        val existingNames = state.dnsServers.mapTo(mutableSetOf()) { it.remarks.trim().lowercase() }
        var nextId = (state.dnsServers.maxOfOrNull { it.id } ?: 0) + 1
        val created = mutableListOf<HurgeDnsServerState>()

        var inUpstream = false
        var depth = 0
        var dnsFallbackName: String? = null

        for (line in dnsLines) {
            if (!inUpstream && depth == 0 && line.matches(Regex("""^upstream\s*\{$"""))) {
                inUpstream = true
                depth = 1
                continue
            }
            if (inUpstream) {
                if (line == "}") {
                    inUpstream = false
                    depth = 0
                    continue
                }
                val match = upstreamEntryRegex.matchEntire(line) ?: continue
                val name = match.groupValues[1].trim()
                val rawUri = match.groupValues[3].trim()
                val rawDetour = match.groupValues[4].trim()
                if (name.lowercase() in existingNames) continue

                val serverState = buildDnsServerState(
                    id = nextId,
                    name = name,
                    rawUri = rawUri,
                    rawDetour = rawDetour,
                    state = state,
                ) ?: continue
                created += serverState
                existingNames += name.lowercase()
                nextId++
                continue
            }
            if (line.startsWith("fallback:") && !line.contains("accept")) {
                dnsFallbackName = line.removePrefix("fallback:").trim().trim('\'', '"')
            }
            depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
        }

        val allDns = state.dnsServers + created
        val resolvedDnsFinal = dnsFallbackName?.let { name ->
            allDns.firstOrNull { it.remarks.equals(name, ignoreCase = true) }?.tag
        }
        return state.copy(
            dnsServers = allDns,
            dnsFinal = resolvedDnsFinal ?: state.dnsFinal,
        ) to created.size
    }

    private fun buildDnsServerState(
        id: Int,
        name: String,
        rawUri: String,
        rawDetour: String,
        state: AppState,
    ): HurgeDnsServerState? {
        val detourTag = when {
            rawDetour.isEmpty() -> ""
            rawDetour.equals("direct", ignoreCase = true) -> ManagedDirectOutboundTag
            else -> resolveFinalTarget(rawDetour, state)
        }
        val uri = runCatching { URI(rawUri) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        return when (scheme) {
            "tailscale" -> {
                val epName = uri.host.orEmpty().ifBlank { rawUri.removePrefix("tailscale://").trim() }
                val epTag = state.endpoints.firstOrNull { it.remarks.equals(epName, ignoreCase = true) }?.tag ?: epName
                HurgeDnsServerState(id = id, remarks = name, type = "tailscale", endpoint = epTag)
            }
            "udp", "tcp", "tls", "https", "h3", "quic" -> {
                val host = uri.host?.takeIf(String::isNotBlank) ?: return null
                val port = uri.port.takeIf { it > 0 }?.toString().orEmpty()
                val path = uri.rawPath.orEmpty().takeIf { it.isNotBlank() && it != "/" }.orEmpty()
                HurgeDnsServerState(
                    id = id,
                    remarks = name,
                    type = scheme,
                    server = host,
                    serverPort = port,
                    path = path,
                    detour = detourTag,
                )
            }
            else -> null
        }
    }

    private fun resolveFinalTarget(rawTarget: String, state: AppState): String {
        val lower = rawTarget.trim().lowercase()
        if (lower == "direct") return ManagedDirectOutboundTag
        state.selectors.firstOrNull {
            it.remarks.equals(rawTarget, ignoreCase = true) ||
                HonkDaeQuoting.sanitizeGroupName(it.remarks, fallback = it.tag).equals(rawTarget, ignoreCase = true)
        }?.let { return it.tag }
        state.endpoints.firstOrNull { it.remarks.equals(rawTarget, ignoreCase = true) }?.let { return it.tag }
        return APP_GLOBAL_SELECTOR
    }

    private fun parseSimpleSectionProps(daeText: String, sectionName: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (line in extractTopLevelSectionLines(daeText, sectionName)) {
            val kv = keyValueRegex.matchEntire(line) ?: continue
            result[kv.groupValues[1].lowercase()] = kv.groupValues[2].trim().trim('\'', '"')
        }
        return result
    }

    private fun extractSectionFallback(daeText: String, sectionName: String): String? {
        for (line in extractTopLevelSectionLines(daeText, sectionName)) {
            if (line.startsWith("fallback:")) {
                return line.removePrefix("fallback:").trim().trim('\'', '"').takeIf(String::isNotEmpty)
            }
        }
        return null
    }

    private fun extractTopLevelSectionLines(daeText: String, sectionName: String): List<String> {
        val result = mutableListOf<String>()
        var inSection = false
        var depth = 0
        val headerRegex = Regex("""^${Regex.escape(sectionName)}\s*\{$""")
        for (rawLine in daeText.lineSequence()) {
            val line = stripLineComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (!inSection) {
                if (depth == 0 && headerRegex.matches(line)) {
                    inSection = true
                    depth = 1
                } else {
                    depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
                }
                continue
            }
            val nextDepth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
            if (nextDepth == 0) {
                inSection = false
                depth = 0
                continue
            }
            result += line
            depth = nextDepth
        }
        return result
    }

    private fun stripLineComment(line: String): String {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            when (val ch = line[i]) {
                '\'' -> if (!inDouble) inSingle = !inSingle
                '"' -> if (!inSingle) inDouble = !inDouble
                '#' -> if (!inSingle && !inDouble) return line.substring(0, i)
            }
        }
        return line
    }
}
