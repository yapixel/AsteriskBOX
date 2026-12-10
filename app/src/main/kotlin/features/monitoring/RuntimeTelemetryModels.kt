// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring

import engine.network.APP_DIRECT_OUTBOUND
import java.util.ArrayDeque

internal enum class ConnectionRouteKind {
    Proxy,
    Direct,
}

internal data class ConnectionCounts(
    val activeCount: Int,
    val directCount: Int,
    val proxyCount: Int,
)

internal data class SingBoxConnection(
    val id: String,
    val network: String = "",
    val inboundType: String = "",
    val sourceAddress: String = "",
    val destinationAddress: String = "",
    val destinationIp: String = "",
    val process: String = "",
    val processPath: String = "",
    val uid: Long? = null,
    val outbound: String = "",
    val outboundType: String = "",
    val chains: List<String> = emptyList(),
    val rule: String = "",
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val uploadBytesPerSecond: Long? = null,
    val downloadBytesPerSecond: Long? = null,
    val startedAtMillis: Long? = null,
)

internal data class SingBoxConnectionsState(
    val uploadTotalBytes: Long = 0L,
    val downloadTotalBytes: Long = 0L,
    val connections: List<SingBoxConnection> = emptyList(),
    val updatedAtMillis: Long = 0L,
)

internal fun List<SingBoxConnection>.connectionCounts(): ConnectionCounts {
    var directCount = 0
    var proxyCount = 0
    forEach { connection ->
        when (connection.resolvedConnectionRoute()) {
            ConnectionRouteKind.Direct -> directCount += 1
            ConnectionRouteKind.Proxy -> proxyCount += 1
            null -> Unit
        }
    }
    return ConnectionCounts(size, directCount, proxyCount)
}

internal fun SingBoxConnection.resolvedConnectionRoute(): ConnectionRouteKind? = when {
    outboundType.equals("direct", ignoreCase = true) -> ConnectionRouteKind.Direct
    outboundType.isNotBlank() -> ConnectionRouteKind.Proxy
    outbound == APP_DIRECT_OUTBOUND -> ConnectionRouteKind.Direct
    outbound.equals("direct", ignoreCase = true) -> ConnectionRouteKind.Direct
    outbound.isNotBlank() -> ConnectionRouteKind.Proxy
    else -> null
}

internal data class SingBoxTrafficSample(
    val up: Long = 0L,
    val down: Long = 0L,
    val totalUp: Long? = null,
    val totalDown: Long? = null,
    val timestampMillis: Long = System.currentTimeMillis(),
) {
    val speed: Long
        get() = up + down
}

internal data class SingBoxTrafficState(
    val latest: SingBoxTrafficSample = SingBoxTrafficSample(),
    val totalUp: Long = 0L,
    val totalDown: Long = 0L,
    val connected: Boolean = false,
)

internal const val TrafficHistoryCapacity = 64

internal class SingBoxTrafficHistoryBuffer(
    private val capacity: Int = TrafficHistoryCapacity,
) {
    private val samples = ArrayDeque<SingBoxTrafficSample>(capacity)

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    fun append(sample: SingBoxTrafficSample) {
        if (samples.size == capacity) samples.removeFirst()
        samples.addLast(sample)
    }

    fun snapshot(limit: Int = capacity): List<SingBoxTrafficSample> {
        if (limit <= 0 || samples.isEmpty()) return emptyList()
        val firstIncludedIndex = (samples.size - limit).coerceAtLeast(0)
        return buildList(minOf(samples.size, limit)) {
            samples.forEachIndexed { index, sample ->
                if (index >= firstIncludedIndex) add(sample)
            }
        }
    }

    fun clear() {
        samples.clear()
    }
}
