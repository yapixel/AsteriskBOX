// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

internal data class DefaultSelectorNodeInput(
    val id: String,
    val matchText: String,
)

internal data class DefaultSelectorGroupSpec(
    val honkName: String,
    val displayName: String,
    val nodeIds: List<String> = emptyList(),
    val subgroupHonkNames: List<String> = emptyList(),
    val interruptConnections: Boolean = false,
)

/**
 * Default regional and service `policy: selector` groups modeled after the user's `honk`
 * configuration when no manual selectors are defined in the app database.
 */
internal object HonkDefaultSelectorGroups {
    const val PROXY_GROUP_NAME = "Proxy"

    private val excludeInfoRegex = Regex("Traffic|Expire", RegexOption.IGNORE_CASE)
    private val proxyRegionRegex = Regex("HK|香港|AZ|JP|日本|SG|新加坡|TW|台湾|US|美国", RegexOption.IGNORE_CASE)
    private val hkRegex = Regex("HK|香港", RegexOption.IGNORE_CASE)
    private val twRegex = Regex("TW|台湾", RegexOption.IGNORE_CASE)
    private val jpRegex = Regex("JP|日本", RegexOption.IGNORE_CASE)
    private val sgRegex = Regex("SG|新加坡", RegexOption.IGNORE_CASE)
    private val usRegex = Regex("US|美国", RegexOption.IGNORE_CASE)
    private val telegramIncludeRegex = Regex("JP|日本|SG|新加坡|TW|台湾|US|美国", RegexOption.IGNORE_CASE)
    private val othersExcludeRegex = Regex("Traffic|Expire|HK|香港|JP|日本|SG|新加坡|TW|台湾|US|美国", RegexOption.IGNORE_CASE)

    fun build(
        nodes: List<DefaultSelectorNodeInput>,
        tailscaleIds: List<String> = emptyList(),
    ): List<DefaultSelectorGroupSpec> {
        if (nodes.isEmpty()) return emptyList()

        val nonInfoNodes = nodes.filterNot { excludeInfoRegex.containsMatchIn(it.matchText) }
        val hkNodes = nonInfoNodes.filter { hkRegex.containsMatchIn(it.matchText) }.map { it.id }
        val twNodes = nonInfoNodes.filter { twRegex.containsMatchIn(it.matchText) }.map { it.id }
        val jpNodes = nonInfoNodes.filter { jpRegex.containsMatchIn(it.matchText) }.map { it.id }
        val sgNodes = nonInfoNodes.filter { sgRegex.containsMatchIn(it.matchText) }.map { it.id }
        val usNodes = nonInfoNodes.filter { usRegex.containsMatchIn(it.matchText) }.map { it.id }
        val othersNodes = nodes.filterNot { othersExcludeRegex.containsMatchIn(it.matchText) }.map { it.id }

        val proxyNodes = nonInfoNodes
            .filter { proxyRegionRegex.containsMatchIn(it.matchText) }
            .map { it.id }
            .ifEmpty { nonInfoNodes.map { it.id } }
            .ifEmpty { nodes.map { it.id } }

        val telegramNodes = nonInfoNodes
            .filter { telegramIncludeRegex.containsMatchIn(it.matchText) && !hkRegex.containsMatchIn(it.matchText) }
            .map { it.id }

        val existingRegions = buildSet {
            if (hkNodes.isNotEmpty()) add("Hong_Kong")
            if (twNodes.isNotEmpty()) add("Taiwan")
            if (jpNodes.isNotEmpty()) add("Japan")
            if (sgNodes.isNotEmpty()) add("Singapore")
            if (usNodes.isNotEmpty()) add("US")
        }

        val result = mutableListOf<DefaultSelectorGroupSpec>()

        result += DefaultSelectorGroupSpec(
            honkName = PROXY_GROUP_NAME,
            displayName = PROXY_GROUP_NAME,
            nodeIds = proxyNodes,
            interruptConnections = true,
        )

        fun addSubgroupSelector(name: String, candidates: List<String>, extraNodeIds: List<String> = emptyList()) {
            val subgroups = candidates.filter { it == PROXY_GROUP_NAME || it in existingRegions }
            if (extraNodeIds.isEmpty() && subgroups.isEmpty()) return
            result += DefaultSelectorGroupSpec(
                honkName = name,
                displayName = name,
                nodeIds = extraNodeIds,
                subgroupHonkNames = subgroups,
                interruptConnections = false,
            )
        }

        addSubgroupSelector("Netflix", listOf("Hong_Kong", "Singapore", "Taiwan", "Japan", "US"))
        addSubgroupSelector("Youtube", listOf("Hong_Kong", "Singapore", "Taiwan", "Japan", "US"))
        addSubgroupSelector("Google", listOf("US", "Japan"))

        if (telegramNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Telegram",
                displayName = "Telegram",
                nodeIds = telegramNodes,
                interruptConnections = true,
            )
        }

        if (usNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "US",
                displayName = "US",
                nodeIds = usNodes,
                interruptConnections = true,
            )
        }

        addSubgroupSelector("OpenAI", listOf("Singapore", "Taiwan", "Japan", "US"))
        if (existingRegions.isNotEmpty() || tailscaleIds.isNotEmpty()) {
            addSubgroupSelector(
                name = "Claude",
                candidates = listOf("Japan", "US", "Singapore", "Taiwan", PROXY_GROUP_NAME),
                extraNodeIds = tailscaleIds,
            )
        }

        if (hkNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Hong_Kong",
                displayName = "Hong Kong",
                nodeIds = hkNodes,
                interruptConnections = true,
            )
        }
        if (twNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Taiwan",
                displayName = "Taiwan",
                nodeIds = twNodes,
                interruptConnections = true,
            )
        }
        if (jpNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Japan",
                displayName = "Japan",
                nodeIds = jpNodes,
                interruptConnections = true,
            )
        }
        if (sgNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Singapore",
                displayName = "Singapore",
                nodeIds = sgNodes,
                interruptConnections = true,
            )
        }
        if (othersNodes.isNotEmpty()) {
            result += DefaultSelectorGroupSpec(
                honkName = "Others",
                displayName = "Others",
                nodeIds = othersNodes,
                interruptConnections = true,
            )
        }

        return result
    }
}
