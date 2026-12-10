// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import app.HurgeRouteRuleActionReject
import app.HurgeRouteRuleActionRoute
import app.HurgeRouteRuleState
import app.ManagedDirectOutboundTag
import engine.network.APP_GLOBAL_SELECTOR

internal data class DaeRuleImportResult(
    val updatedRules: List<HurgeRouteRuleState>,
    val addedCount: Int,
)

/**
 * Imports `routing { ... }` rules from a `honk` `.dae` document or seeds default service/CN
 * routing rules linked to Hurge's selector groups.
 */
internal object HonkDaeRuleImporter {
    private val safeIpOrCidrRegex = Regex("^[0-9A-Fa-f.:/]+$")

    private data class ParsedFuncCall(
        val negated: Boolean,
        val name: String,
        val rawArgs: String,
    )

    fun seedDefaultRules(appState: AppState): DaeRuleImportResult {
        val defaultDae = buildString {
            appendLine("routing {")
            appendLine("    dip(geoip:private) -> direct")
            if (appState.endpoints.any { it.type.equals("tailscale", ignoreCase = true) }) {
                appendLine("    dip(100.64.0.0/10) -> Tailscale")
            }
            appendLine("    domain(geosite:category-ads-all) -> block")
            appendLine("    domain(geosite:openai) -> OpenAI")
            appendLine("    domain(geosite:anthropic) -> Claude")
            appendLine("    domain(geosite:netflix) -> Netflix")
            appendLine("    domain(geosite:youtube) -> Youtube")
            appendLine("    domain(geosite:google) -> Google")
            appendLine("    domain(geosite:telegram) -> Telegram")
            appendLine("    dip(geoip:telegram) -> Telegram")
            appendLine("    domain(geosite:cn) -> direct")
            appendLine("    dip(geoip:cn) -> direct")
            appendLine("}")
        }
        return importFromDae(defaultDae, appState)
    }

    fun importFromDae(daeText: String, appState: AppState): DaeRuleImportResult {
        val rawLines = extractRoutingRuleLines(daeText)
        if (rawLines.isEmpty()) {
            return DaeRuleImportResult(updatedRules = appState.routeRules, addedCount = 0)
        }

        val selectorTagByLowerName = LinkedHashMap<String, String>()
        for (selector in appState.selectors) {
            selectorTagByLowerName[selector.remarks.trim().lowercase()] = selector.tag
            selectorTagByLowerName[HonkDaeQuoting.sanitizeGroupName(selector.remarks, fallback = selector.tag).lowercase()] = selector.tag
        }
        val endpointTagByLowerName = LinkedHashMap<String, String>()
        for (endpoint in appState.endpoints) {
            if (endpoint.remarks.isNotBlank()) {
                endpointTagByLowerName[endpoint.remarks.trim().lowercase()] = endpoint.tag
            }
            endpointTagByLowerName.putIfAbsent(endpoint.type.trim().lowercase(), endpoint.tag)
        }

        val existingSignatures = appState.routeRules.mapTo(mutableSetOf()) { ruleSignature(it) }
        var nextId = (appState.routeRules.maxOfOrNull { it.id } ?: 0) + 1
        val created = mutableListOf<HurgeRouteRuleState>()

        for (line in rawLines) {
            val arrowIdx = line.lastIndexOf("->")
            if (arrowIdx <= 0) continue
            val condExpr = line.substring(0, arrowIdx).trim()
            val rawTarget = line.substring(arrowIdx + 2).trim().substringBefore('(').trim().trim('\'', '"')
            if (condExpr.isEmpty() || rawTarget.isEmpty()) continue

            val (action, outboundTag) = resolveTarget(rawTarget, selectorTagByLowerName, endpointTagByLowerName)
            val parsed = parseConditionExpression(
                expr = condExpr,
                id = nextId,
                action = action,
                outbound = outboundTag,
                targetLabel = rawTarget,
            ) ?: continue

            val sig = ruleSignature(parsed)
            if (sig in existingSignatures) continue
            existingSignatures += sig
            created += parsed
            nextId++
        }

        return DaeRuleImportResult(
            updatedRules = appState.routeRules + created,
            addedCount = created.size,
        )
    }

    private fun resolveTarget(
        rawTarget: String,
        selectorTagByLowerName: Map<String, String>,
        endpointTagByLowerName: Map<String, String>,
    ): Pair<String, String> {
        val lower = rawTarget.lowercase()
        return when {
            lower == "block" -> HurgeRouteRuleActionReject to ""
            lower == "direct" -> HurgeRouteRuleActionRoute to ManagedDirectOutboundTag
            lower in selectorTagByLowerName -> HurgeRouteRuleActionRoute to selectorTagByLowerName.getValue(lower)
            HonkDaeQuoting.sanitizeGroupName(rawTarget, fallback = lower).lowercase() in selectorTagByLowerName ->
                HurgeRouteRuleActionRoute to selectorTagByLowerName.getValue(
                    HonkDaeQuoting.sanitizeGroupName(rawTarget, fallback = lower).lowercase(),
                )
            lower in endpointTagByLowerName -> HurgeRouteRuleActionRoute to endpointTagByLowerName.getValue(lower)
            else -> HurgeRouteRuleActionRoute to APP_GLOBAL_SELECTOR
        }
    }

    private fun parseConditionExpression(
        expr: String,
        id: Int,
        action: String,
        outbound: String,
        targetLabel: String,
    ): HurgeRouteRuleState? {
        val matches = parseFunctionCalls(expr)
        if (matches.isEmpty()) return null

        val domain = mutableListOf<String>()
        val domainSuffix = mutableListOf<String>()
        val domainKeyword = mutableListOf<String>()
        val domainRegex = mutableListOf<String>()
        val ipCidr = mutableListOf<String>()
        val sourceIpCidr = mutableListOf<String>()
        val ruleSet = mutableListOf<String>()
        val port = mutableListOf<String>()
        val portRange = mutableListOf<String>()
        val sourcePort = mutableListOf<String>()
        val sourcePortRange = mutableListOf<String>()
        val network = mutableListOf<String>()
        val processName = mutableListOf<String>()
        var ipIsPrivate = false
        var sourceIpIsPrivate = false
        var clashMode = ""
        var ipVersion = 0
        var invert = false

        if (matches.size == 1 && matches[0].negated) {
            invert = true
        } else if (matches.any { it.negated }) {
            // Compound rules with negated sub-clauses are skipped rather than silently inverted.
            return null
        }

        for (match in matches) {
            val fn = match.name.lowercase()
            val args = splitArgs(match.rawArgs)
            if (args.isEmpty()) continue
            when (fn) {
                "domain" -> {
                    for (arg in args) {
                        val lower = arg.lowercase()
                        when {
                            lower.startsWith("geosite:") -> ruleSet += "geosite:${arg.substring(8).trim()}"
                            lower.startsWith("full:") -> domain += arg.substring(5).trim().trim('\'', '"')
                            lower.startsWith("suffix:") -> domainSuffix += arg.substring(7).trim().trim('\'', '"')
                            lower.startsWith("keyword:") -> domainKeyword += arg.substring(8).trim().trim('\'', '"')
                            lower.startsWith("regex:") -> domainRegex += arg.substring(6).trim().trim('\'', '"')
                            else -> domainSuffix += arg.trim('\'', '"')
                        }
                    }
                }
                "dip" -> {
                    for (arg in args) {
                        val lower = arg.lowercase()
                        when {
                            lower == "geoip:private" -> ipIsPrivate = true
                            lower.startsWith("geoip:") -> ruleSet += "geoip:${arg.substring(6).trim()}"
                            safeIpOrCidrRegex.matches(arg) -> ipCidr += arg
                        }
                    }
                }
                "sip" -> {
                    for (arg in args) {
                        val lower = arg.lowercase()
                        when {
                            lower == "geoip:private" -> sourceIpIsPrivate = true
                            safeIpOrCidrRegex.matches(arg) -> sourceIpCidr += arg
                        }
                    }
                }
                "dport" -> {
                    for (arg in args) {
                        if ('-' in arg || ':' in arg) portRange += arg.replace(':', '-') else port += arg
                    }
                }
                "sport" -> {
                    for (arg in args) {
                        if ('-' in arg || ':' in arg) sourcePortRange += arg.replace(':', '-') else sourcePort += arg
                    }
                }
                "l4proto" -> {
                    args.map { it.lowercase() }.filter { it == "tcp" || it == "udp" }.forEach { network += it }
                }
                "ipversion" -> {
                    val v = args.firstOrNull()?.toIntOrNull()
                    if (v == 4 || v == 6) ipVersion = v
                }
                "pname" -> processName += args
                "clash_mode" -> clashMode = args.firstOrNull().orEmpty()
                else -> return null
            }
        }

        val hasAnyCondition = domain.isNotEmpty() ||
            domainSuffix.isNotEmpty() ||
            domainKeyword.isNotEmpty() ||
            domainRegex.isNotEmpty() ||
            ipCidr.isNotEmpty() ||
            sourceIpCidr.isNotEmpty() ||
            ruleSet.isNotEmpty() ||
            port.isNotEmpty() ||
            portRange.isNotEmpty() ||
            sourcePort.isNotEmpty() ||
            sourcePortRange.isNotEmpty() ||
            network.isNotEmpty() ||
            processName.isNotEmpty() ||
            ipIsPrivate ||
            sourceIpIsPrivate ||
            clashMode.isNotEmpty() ||
            ipVersion != 0
        if (!hasAnyCondition) return null

        val summary = buildString {
            when {
                ruleSet.isNotEmpty() -> append(ruleSet.first())
                ipIsPrivate -> append("geoip:private")
                ipCidr.isNotEmpty() -> append(ipCidr.first())
                processName.isNotEmpty() -> append(processName.first())
                domainSuffix.isNotEmpty() -> append(domainSuffix.first())
                domain.isNotEmpty() -> append(domain.first())
                clashMode.isNotEmpty() -> append("mode:$clashMode")
                else -> append(expr.take(32))
            }
            append(" → ")
            append(targetLabel)
        }

        return HurgeRouteRuleState(
            id = id,
            remarks = summary,
            enabled = true,
            clashMode = clashMode,
            ipVersion = ipVersion,
            network = network.distinct(),
            domain = domain.distinct(),
            domainSuffix = domainSuffix.distinct(),
            domainKeyword = domainKeyword.distinct(),
            domainRegex = domainRegex.distinct(),
            sourceIpCidr = sourceIpCidr.distinct(),
            ipCidr = ipCidr.distinct(),
            sourcePort = sourcePort.distinct(),
            sourcePortRange = sourcePortRange.distinct(),
            port = port.distinct(),
            portRange = portRange.distinct(),
            ruleSet = ruleSet.distinct(),
            sourceIpIsPrivate = sourceIpIsPrivate,
            ipIsPrivate = ipIsPrivate,
            invert = invert,
            action = action,
            outbound = outbound,
            processName = processName.distinct(),
        )
    }

    private fun extractRoutingRuleLines(daeText: String): List<String> {
        val result = mutableListOf<String>()
        var inRouting = false
        var depth = 0
        for (rawLine in daeText.lineSequence()) {
            val line = stripLineComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (!inRouting) {
                if (depth == 0 && line.matches(Regex("""^routing\s*\{$"""))) {
                    inRouting = true
                    depth = 1
                } else {
                    depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
                }
                continue
            }
            if (depth == 1 && line == "}") {
                inRouting = false
                depth = 0
                continue
            }
            if (depth == 1 && "->" in line && !line.startsWith("fallback:")) {
                result += line
            }
            depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
            if (depth == 0) inRouting = false
        }
        return result
    }

    private fun parseFunctionCalls(expr: String): List<ParsedFuncCall> {
        val calls = mutableListOf<ParsedFuncCall>()
        var i = 0
        val n = expr.length
        while (i < n) {
            while (i < n && (expr[i].isWhitespace() || expr[i] == '&' || expr[i] == '|')) i++
            if (i >= n) break
            var negated = false
            if (expr[i] == '!') {
                negated = true
                i++
                while (i < n && expr[i].isWhitespace()) i++
            }
            val nameStart = i
            while (i < n && (expr[i].isLetterOrDigit() || expr[i] == '_')) i++
            val name = expr.substring(nameStart, i)
            while (i < n && expr[i].isWhitespace()) i++
            if (name.isEmpty() || i >= n || expr[i] != '(') {
                if (i == nameStart) i++
                continue
            }
            i++ // skip '('
            val argsStart = i
            var parenDepth = 1
            var inSingle = false
            var inDouble = false
            while (i < n && parenDepth > 0) {
                val ch = expr[i]
                when {
                    ch == '\'' && !inDouble -> inSingle = !inSingle
                    ch == '"' && !inSingle -> inDouble = !inDouble
                    ch == '(' && !inSingle && !inDouble -> parenDepth++
                    ch == ')' && !inSingle && !inDouble -> parenDepth--
                }
                if (parenDepth > 0) i++
            }
            if (parenDepth == 0) {
                calls += ParsedFuncCall(
                    negated = negated,
                    name = name,
                    rawArgs = expr.substring(argsStart, i),
                )
                i++ // skip matching ')'
            }
        }
        return calls
    }

    private fun splitArgs(raw: String): List<String> {
        val items = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        for (ch in raw) {
            when {
                ch == '\'' && !inDouble -> {
                    inSingle = !inSingle
                    current.append(ch)
                }
                ch == '"' && !inSingle -> {
                    inDouble = !inDouble
                    current.append(ch)
                }
                ch == ',' && !inSingle && !inDouble -> {
                    val token = current.toString().trim().trim('\'', '"')
                    if (token.isNotEmpty()) items += token
                    current.clear()
                }
                else -> current.append(ch)
            }
        }
        val tail = current.toString().trim().trim('\'', '"')
        if (tail.isNotEmpty()) items += tail
        return items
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

    private fun ruleSignature(rule: HurgeRouteRuleState): String = listOf(
        rule.action,
        rule.outbound,
        rule.clashMode,
        rule.ipVersion.toString(),
        rule.ipIsPrivate.toString(),
        rule.sourceIpIsPrivate.toString(),
        rule.invert.toString(),
        rule.ruleSet.sorted().joinToString(","),
        rule.domain.sorted().joinToString(","),
        rule.domainSuffix.sorted().joinToString(","),
        rule.domainKeyword.sorted().joinToString(","),
        rule.domainRegex.sorted().joinToString(","),
        rule.ipCidr.sorted().joinToString(","),
        rule.sourceIpCidr.sorted().joinToString(","),
        rule.port.sorted().joinToString(","),
        rule.portRange.sorted().joinToString(","),
        rule.network.sorted().joinToString(","),
        rule.processName.sorted().joinToString(","),
    ).joinToString("|")
}
