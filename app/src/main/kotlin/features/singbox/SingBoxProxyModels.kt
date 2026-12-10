// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

internal data class SingBoxProxyNode(
    val name: String,
    val type: String,
    val udp: Boolean = false,
    val delay: Int? = null,
    val delayUpdatedAtEpochSeconds: Long? = null,
    val unsupportedReason: String? = null,
    val runtimeId: String = name,
)

internal data class SingBoxProxyGroup(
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

internal data class SingBoxProxiesState(
    val groups: List<SingBoxProxyGroup> = emptyList(),
    val nodes: List<SingBoxProxyNode> = emptyList(),
    val nodeByName: Map<String, SingBoxProxyNode> = emptyMap(),
    val updatedAtMillis: Long = 0L,
) {
    fun node(name: String): SingBoxProxyNode =
        nodeByName[name] ?: SingBoxProxyNode(name = name, type = "Proxy")
}

internal data class SingBoxDelayProgress(
    val baselines: Map<String, Long>,
    val total: Int,
    val completed: Int = 0,
)
