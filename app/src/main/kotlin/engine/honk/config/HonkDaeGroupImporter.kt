// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import app.AppState
import app.HurgeSelectorState
import app.HurgeSelectorTypeSelector
import app.HurgeSelectorTypeUrlTest
import app.managedSelectorTag

internal data class DaeGroupImportResult(
    val updatedSelectors: List<HurgeSelectorState>,
    val addedCount: Int,
)

/**
 * Imports `group { ... }` definitions from a `honk` `.dae` document or seeds the default
 * regional/service `selector` groups directly into Hurge's editable [AppState.selectors].
 */
internal object HonkDaeGroupImporter {
    private val groupHeaderRegex = Regex("""^([^{}]+?)\s*\{$""")
    private val policyRegex = Regex("""^policy\s*:\s*([A-Za-z0-9_-]+)""")
    private val interruptRegex = Regex("""^interrupt_connections\s*:\s*(true|false)""", RegexOption.IGNORE_CASE)
    private val regexArgPrefixRegex = Regex("""^regex\s*:\s*(['"])(.*)\1$""", RegexOption.DOT_MATCHES_ALL)
    private val quotedArgRegex = Regex("""(['"])(.*?)\1""")

    private data class ParsedFilterCall(
        val negated: Boolean,
        val name: String,
        val rawArgs: String,
    )

    private data class ParsedDaeGroup(
        val name: String,
        val policy: String,
        val interruptConnections: Boolean,
        val includeRegexes: List<String>,
        val excludeRegexes: List<String>,
        val subtags: List<String>,
        val subgroupNames: List<String>,
        val exactNames: List<String>,
    )

    fun seedDefaultGroups(appState: AppState): DaeGroupImportResult {
        val defaultDae = """
            group {
                Proxy {
                    filter: name(regex: 'HK|香港|AZ|JP|日本|SG|新加坡|TW|台湾|US|美国') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Netflix {
                    filter: group('Hong Kong', 'Singapore', 'Taiwan', 'Japan', 'US')
                    policy: selector
                }
                Youtube {
                    filter: group('Hong Kong', 'Singapore', 'Taiwan', 'Japan', 'US')
                    policy: selector
                }
                Google {
                    filter: group('US', 'Japan')
                    policy: selector
                }
                Telegram {
                    filter: name(regex: 'JP|日本|SG|新加坡|TW|台湾|US|美国') && !name(regex: 'HK|香港|Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                US {
                    filter: name(regex: 'US|美国') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                OpenAI {
                    filter: group('Singapore', 'Taiwan', 'Japan', 'US')
                    policy: selector
                }
                Claude {
                    filter: name('Tailscale')
                    filter: group('Japan', 'US', 'Singapore', 'Taiwan', 'Proxy')
                    policy: selector
                }
                Hong Kong {
                    filter: name(regex: 'HK|香港') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Taiwan {
                    filter: name(regex: 'TW|台湾') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Japan {
                    filter: name(regex: 'JP|日本') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Singapore {
                    filter: name(regex: 'SG|新加坡') && !name(regex: 'Traffic|Expire')
                    policy: selector
                    interrupt_connections: true
                }
                Others {
                    filter: !name(regex: 'Traffic|Expire|HK|香港|JP|日本|SG|新加坡|TW|台湾|US|美国')
                    policy: selector
                    interrupt_connections: true
                }
            }
        """.trimIndent()
        return importFromDae(defaultDae, appState)
    }

    fun importFromDae(daeText: String, appState: AppState): DaeGroupImportResult {
        val parsed = parseGroups(daeText)
        if (parsed.isEmpty()) {
            return DaeGroupImportResult(updatedSelectors = appState.selectors, addedCount = 0)
        }

        val existingByLowerName = appState.selectors.associateBy { it.remarks.trim().lowercase() }
        val toAdd = parsed.filter { it.name.trim().lowercase() !in existingByLowerName }
        if (toAdd.isEmpty()) {
            return DaeGroupImportResult(updatedSelectors = appState.selectors, addedCount = 0)
        }

        var nextId = (appState.selectors.maxOfOrNull { it.id } ?: 0) + 1
        val assignedIds = LinkedHashMap<String, Int>()
        val tagByLowerName = LinkedHashMap<String, String>()
        for (existing in appState.selectors) {
            tagByLowerName[existing.remarks.trim().lowercase()] = existing.tag
            tagByLowerName[HonkDaeQuoting.sanitizeGroupName(existing.remarks, fallback = existing.tag).lowercase()] = existing.tag
        }
        for (group in toAdd) {
            val id = nextId++
            val tag = managedSelectorTag(id, group.name)
            assignedIds[group.name] = id
            tagByLowerName[group.name.trim().lowercase()] = tag
            tagByLowerName[HonkDaeQuoting.sanitizeGroupName(group.name, fallback = "group_$id").lowercase()] = tag
        }

        val endpointTagByLowerName = LinkedHashMap<String, String>()
        for (endpoint in appState.endpoints) {
            if (endpoint.remarks.isNotBlank()) {
                endpointTagByLowerName[endpoint.remarks.trim().lowercase()] = endpoint.tag
            }
            endpointTagByLowerName.putIfAbsent(endpoint.type.trim().lowercase(), endpoint.tag)
        }
        val outboundTagByLowerName = LinkedHashMap<String, String>()
        for (outbound in appState.outbounds) {
            if (outbound.remarks.isNotBlank()) {
                outboundTagByLowerName.putIfAbsent(outbound.remarks.trim().lowercase(), outbound.tag)
            }
        }
        val outboundGroupIdByLowerName = LinkedHashMap<String, Int>()
        for (group in appState.outboundGroups) {
            if (group.name.isNotBlank()) {
                outboundGroupIdByLowerName.putIfAbsent(group.name.trim().lowercase(), group.id)
            }
        }

        val created = toAdd.map { group ->
            val id = assignedIds.getValue(group.name)
            val selectorType = when (group.policy.lowercase()) {
                "urltest", "min_moving_avg", "min_avg10", "min_last_delay" -> HurgeSelectorTypeUrlTest
                else -> HurgeSelectorTypeSelector
            }
            val regexPattern = buildCombinedRegex(group.includeRegexes, group.excludeRegexes)
            val memberTags = if (regexPattern.isNotEmpty()) {
                emptyList()
            } else {
                buildList {
                    for (exact in group.exactNames) {
                        val key = exact.trim().lowercase()
                        val resolved = endpointTagByLowerName[key]
                            ?: outboundTagByLowerName[key]
                            ?: tagByLowerName[key]
                        if (resolved != null) add(resolved)
                    }
                    for (sub in group.subgroupNames) {
                        val key = sub.trim().lowercase()
                        val resolved = tagByLowerName[key]
                            ?: tagByLowerName[HonkDaeQuoting.sanitizeGroupName(sub, fallback = sub).lowercase()]
                        if (resolved != null && resolved != managedSelectorTag(id, group.name)) {
                            add(resolved)
                        }
                    }
                }.distinct()
            }

            val matchedGroupIds = group.subtags
                .mapNotNull { outboundGroupIdByLowerName[it.trim().lowercase()] }
                .distinct()
                .takeIf { it.isNotEmpty() }

            HurgeSelectorState(
                id = id,
                remarks = group.name,
                outbounds = memberTags,
                type = selectorType,
                interruptExistConnections = group.interruptConnections,
                nodeNameRegex = regexPattern,
                matchOutboundGroupIds = matchedGroupIds,
            )
        }

        return DaeGroupImportResult(
            updatedSelectors = appState.selectors + created,
            addedCount = created.size,
        )
    }

    private fun buildCombinedRegex(includes: List<String>, excludes: List<String>): String {
        val inc = includes.filter(String::isNotBlank)
        val exc = excludes.filter(String::isNotBlank)
        if (inc.isEmpty() && exc.isEmpty()) return ""
        val prefix = exc.joinToString("") { "(?!.*(?:$it))" }
        val body = when {
            inc.isEmpty() -> ".+"
            inc.size == 1 && exc.isEmpty() -> inc.single()
            else -> inc.joinToString("") { "(?=.*(?:$it))" } + ".+"
        }
        return if (exc.isEmpty() && inc.size == 1) body else "^$prefix$body"
    }

    private fun parseGroups(daeText: String): List<ParsedDaeGroup> {
        val result = mutableListOf<ParsedDaeGroup>()
        var inGroupSection = false
        var depth = 0
        var currentName: String? = null
        var currentPolicy = "selector"
        var currentInterrupt = false
        val includeRegexes = mutableListOf<String>()
        val excludeRegexes = mutableListOf<String>()
        val subtags = mutableListOf<String>()
        val subgroupNames = mutableListOf<String>()
        val exactNames = mutableListOf<String>()

        fun flushCurrent() {
            val name = currentName?.trim()?.takeIf(String::isNotEmpty) ?: return
            result += ParsedDaeGroup(
                name = name,
                policy = currentPolicy,
                interruptConnections = currentInterrupt,
                includeRegexes = includeRegexes.toList(),
                excludeRegexes = excludeRegexes.toList(),
                subtags = subtags.distinct(),
                subgroupNames = subgroupNames.distinct(),
                exactNames = exactNames.distinct(),
            )
            currentName = null
            currentPolicy = "selector"
            currentInterrupt = false
            includeRegexes.clear()
            excludeRegexes.clear()
            subtags.clear()
            subgroupNames.clear()
            exactNames.clear()
        }

        for (rawLine in daeText.lineSequence()) {
            val line = stripLineComment(rawLine).trim()
            if (line.isEmpty()) continue

            if (!inGroupSection) {
                if (depth == 0 && line.matches(Regex("""^group\s*\{$"""))) {
                    inGroupSection = true
                    depth = 1
                } else {
                    depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
                }
                continue
            }

            if (depth == 1) {
                if (line == "}") {
                    inGroupSection = false
                    depth = 0
                    continue
                }
                val match = groupHeaderRegex.matchEntire(line)
                if (match != null) {
                    currentName = match.groupValues[1].trim().trim('\'', '"')
                    depth = 2
                    continue
                }
            } else if (depth == 2) {
                if (line == "}") {
                    flushCurrent()
                    depth = 1
                    continue
                }
                policyRegex.find(line)?.let { m ->
                    currentPolicy = m.groupValues[1].trim()
                }
                interruptRegex.find(line)?.let { m ->
                    currentInterrupt = m.groupValues[1].equals("true", ignoreCase = true)
                }
                if (line.startsWith("filter:")) {
                    val expr = line.removePrefix("filter:").trim()
                    for (call in parseFilterCalls(expr)) {
                        when (call.name.lowercase()) {
                            "name" -> {
                                val trimmedArgs = call.rawArgs.trim()
                                val regexMatch = regexArgPrefixRegex.matchEntire(trimmedArgs)
                                if (regexMatch != null) {
                                    val pattern = regexMatch.groupValues[2]
                                    if (call.negated) excludeRegexes += pattern else includeRegexes += pattern
                                } else if (!call.negated) {
                                    exactNames += extractArgs(trimmedArgs)
                                }
                            }
                            "subtag" -> if (!call.negated) subtags += extractArgs(call.rawArgs)
                            "group" -> if (!call.negated) subgroupNames += extractArgs(call.rawArgs)
                        }
                    }
                }
            }

            depth = (depth + line.count { it == '{' } - line.count { it == '}' }).coerceAtLeast(0)
            if (depth == 0) {
                flushCurrent()
                inGroupSection = false
            }
        }
        return result
    }

    private fun parseFilterCalls(expr: String): List<ParsedFilterCall> {
        val calls = mutableListOf<ParsedFilterCall>()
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
                calls += ParsedFilterCall(
                    negated = negated,
                    name = name,
                    rawArgs = expr.substring(argsStart, i),
                )
                i++ // skip matching ')'
            }
        }
        return calls
    }

    private fun extractArgs(raw: String): List<String> {
        val quoted = quotedArgRegex.findAll(raw).map { it.groupValues[2].trim() }.filter(String::isNotEmpty).toList()
        if (quoted.isNotEmpty()) return quoted
        return raw.split(',').map { it.trim().trim('\'', '"') }.filter(String::isNotEmpty)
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
