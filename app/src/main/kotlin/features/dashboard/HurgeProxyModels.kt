// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

internal data class HurgeProxyNode(
    val name: String,
    val type: String,
    val udp: Boolean = false,
    val delay: Int? = null,
    val delayUpdatedAtEpochSeconds: Long? = null,
    val unsupportedReason: String? = null,
    val runtimeId: String = name,
)

internal data class HurgeProxyGroup(
    val name: String,
    val type: String,
    val displayName: String = name,
    val now: String = "",
    val all: List<String> = emptyList(),
    val hidden: Boolean = false,
    val icon: String = "",
    val testUrl: String = "",
    val id: String = name,
)

internal data class HurgeProxiesState(
    val groups: List<HurgeProxyGroup> = emptyList(),
    val nodes: List<HurgeProxyNode> = emptyList(),
    val nodeByName: Map<String, HurgeProxyNode> = emptyMap(),
    val updatedAtMillis: Long = 0L,
) {
    fun node(name: String): HurgeProxyNode =
        nodeByName[name] ?: HurgeProxyNode(name = name, type = "Proxy")
}

internal data class HurgeDelayProgress(
    val baselines: Map<String, Long>,
    val total: Int,
    val completed: Int = 0,
)
