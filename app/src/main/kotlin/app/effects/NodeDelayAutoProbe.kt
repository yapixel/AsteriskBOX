// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.DefaultAtpdVpnTargetMode
import app.modes.SingBoxModeDirect
import data.AndroidAppStateStore
import engine.atpd.AtpdRuntimeStatus
import engine.honk.runtime.HonkGroupSummary
import engine.honk.runtime.HonkProbeRequest
import engine.honk.runtime.HonkProbeTarget
import engine.honk.runtime.HonkRuntimeModeResponse
import engine.honk.runtime.HonkRuntimeRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Probes the first active proxy node via `honk` Native API on home entry and resume when proxy
 * routing is active and neither Direct nor Google VPN bypass mode is engaged.
 */
@Composable
internal fun NodeDelayAutoProbe(
    stateStore: AndroidAppStateStore,
    honkRuntime: HonkRuntimeRepository,
    homeVisible: Boolean,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestHomeVisible = rememberUpdatedState(homeVisible)
    LaunchedEffect(lifecycleOwner, stateStore, honkRuntime) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { latestHomeVisible.value }.collect { visible ->
                if (!visible) return@collect
                val nodeId = combine(
                    honkRuntime.status,
                    honkRuntime.modeState,
                    honkRuntime.groups,
                    stateStore.state,
                ) { status, modeState, groups, appState ->
                    activeResumeProbeNodeId(
                        proxyRunning = appState.proxyRunning,
                        singBoxMode = appState.singBoxMode,
                        atpdStatus = status,
                        modeState = modeState,
                        groups = groups,
                    )
                }.first { candidate -> candidate != null } ?: return@collect

                if (!latestHomeVisible.value) return@collect
                honkRuntime.probeDelay(
                    HonkProbeRequest(target = HonkProbeTarget.node(nodeId)),
                )
            }
        }
    }
}

internal fun activeResumeProbeNodeId(
    proxyRunning: Boolean,
    singBoxMode: Int,
    atpdStatus: AtpdRuntimeStatus,
    modeState: HonkRuntimeModeResponse?,
    groups: List<HonkGroupSummary>,
): String? {
    if (!proxyRunning || !atpdStatus.coreRunning || !atpdStatus.apiReady || atpdStatus.vpnActive) {
        return null
    }
    if (singBoxMode == SingBoxModeDirect) {
        return null
    }
    val activeMode = modeState?.mode?.takeIf(String::isNotBlank) ?: atpdStatus.currentMode
    if (
        activeMode.equals("Direct", ignoreCase = true) ||
        activeMode.equals(DefaultAtpdVpnTargetMode, ignoreCase = true)
    ) {
        return null
    }
    return groups.firstNotNullOfOrNull { group ->
        group.selection?.tcpMemberId
            ?.trim()
            ?.takeIf { member ->
                member.isNotEmpty() &&
                    !member.equals("direct", ignoreCase = true) &&
                    !member.equals("block", ignoreCase = true)
            }
    }
}
