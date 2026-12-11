// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.atpd

enum class TcpCongestionMode(val configValue: String) {
    AUTO("auto"),
    BBR3("bbr3"),
    BBR("bbr"),
    CUBIC("cubic"),
    OFF("off");

    companion object {
        fun fromConfigValue(value: String): TcpCongestionMode? =
            entries.firstOrNull { it.configValue.equals(value.trim(), ignoreCase = true) }
    }
}

data class AtpConfigSettings(
    val coreType: String = "honk",
    val coreUserGroup: String = "root:net_admin",
    val dataDir: String = AtpdRuntimePaths.DATA_DIR,
    val runDir: String = AtpdRuntimePaths.RUN_DIR,
    val logFile: String = AtpdRuntimePaths.ATP_LOG,
    val coreBin: String = AtpdRuntimePaths.HONK_BIN,
    val coreConfig: String = AtpdRuntimePaths.HONK_CONF,
    val coreLogFile: String = AtpdRuntimePaths.HONK_LOG,
    val ksuPropSync: Boolean = false,
    val apiHost: String = "127.0.0.1",
    val apiPort: Int = 9080,
    val apiSecret: String = "",
    val vpnAutoMode: Boolean = true,
    val vpnTargetMode: String = "Google VPN",
    val vpnFallbackMode: String = "Rule",
    val vpnBypassRoutes: List<String> = emptyList(),
    val tcpCongestion: String = TcpCongestionMode.AUTO.configValue,
    val ipcAllowedUid: Int? = null,
    val ipcTcpPort: Int = 0,
    val ipcSecret: String = "",
) {
    override fun toString(): String {
        val redactedSecret = if (apiSecret.isEmpty()) "<empty>" else "<redacted>"
        val redactedIpcSecret = if (ipcSecret.isEmpty()) "<empty>" else "<redacted>"
        return "AtpConfigSettings(" +
            "coreType=$coreType, " +
            "coreUserGroup=$coreUserGroup, " +
            "dataDir=$dataDir, " +
            "runDir=$runDir, " +
            "logFile=$logFile, " +
            "apiHost=$apiHost, " +
            "apiPort=$apiPort, " +
            "apiSecret=$redactedSecret, " +
            "vpnAutoMode=$vpnAutoMode, " +
            "vpnTargetMode=$vpnTargetMode, " +
            "vpnFallbackMode=$vpnFallbackMode, " +
            "vpnBypassRoutes=$vpnBypassRoutes, " +
            "tcpCongestion=$tcpCongestion, " +
            "ipcAllowedUid=$ipcAllowedUid, " +
            "ipcTcpPort=$ipcTcpPort, " +
            "ipcSecret=$redactedIpcSecret" +
            ")"
    }
}
