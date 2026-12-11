// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AtpdRuntimeStatus(
    @SerialName("daemon_running")
    val daemonRunning: Boolean = false,
    @SerialName("daemon_pid")
    val daemonPid: Int? = null,
    @SerialName("core_type")
    val coreType: String = "honk",
    @SerialName("core_running")
    val coreRunning: Boolean = false,
    @SerialName("core_pid")
    val corePid: Int? = null,
    @SerialName("uptime_sec")
    val uptimeSec: Long = 0L,
    @SerialName("api_engine")
    val apiEngine: String? = null,
    @SerialName("api_port")
    val apiPort: Int = 9080,
    @SerialName("api_ready")
    val apiReady: Boolean = false,
    @SerialName("version")
    val version: String? = null,
    @SerialName("current_mode")
    val currentMode: String? = null,
    @SerialName("mode_list")
    val modeList: List<String> = emptyList(),
    @SerialName("vpn_active")
    val vpnActive: Boolean = false,
    @SerialName("vpn_interface")
    val vpnInterface: String? = null,
    @SerialName("vpn_type")
    val vpnType: String? = null,
    @SerialName("tcp_congestion")
    val tcpCongestion: String? = null,
    @SerialName("uplink_total")
    val uplinkTotal: Long = 0L,
    @SerialName("downlink_total")
    val downlinkTotal: Long = 0L,
    @SerialName("connections")
    val connections: Int = 0,
    @SerialName("memory_bytes")
    val memoryBytes: Long = 0L,
    @SerialName("atpd_version")
    val atpdVersion: String? = null,
    @SerialName("last_error")
    val lastError: String? = null,
)
