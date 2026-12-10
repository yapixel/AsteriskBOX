// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import data.AndroidAppStateStore

@Composable
internal fun HurgeRuntimeSynchronizer(
    stateStore: AndroidAppStateStore,
    hurgeRuntimeLifecycle: HurgeRuntimeLifecycleCoordinator,
) {
    LaunchedEffect(stateStore, hurgeRuntimeLifecycle) {
        stateStore.state
            .collect { appState ->
                hurgeRuntimeLifecycle.updateAppState(appState)
            }
    }
}
