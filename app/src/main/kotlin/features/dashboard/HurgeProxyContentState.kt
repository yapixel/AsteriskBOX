// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

internal enum class HurgeProxyContentState {
    ServiceStopped,
    Loading,
    Empty,
    Ready,
}

internal fun resolveHurgeProxyContentState(
    serviceRunning: Boolean,
    hasProxyGroups: Boolean,
    refreshing: Boolean,
): HurgeProxyContentState = when {
    !serviceRunning -> HurgeProxyContentState.ServiceStopped
    hasProxyGroups -> HurgeProxyContentState.Ready
    refreshing -> HurgeProxyContentState.Loading
    else -> HurgeProxyContentState.Empty
}
