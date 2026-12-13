// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings

import app.AppState

internal data class ConnectionTestSettingsDraft(
    val url: String = DefaultConnectionTestUrl,
    val timeoutMillis: Int = DefaultConnectionTestTimeoutMillis,
)

internal fun AppState.toConnectionTestSettingsDraft() = ConnectionTestSettingsDraft(
    url = connectionTestUrl,
    timeoutMillis = connectionTestTimeoutMillis,
)

internal fun AppState.withConnectionTestSettings(draft: ConnectionTestSettingsDraft): AppState {
    require(isValidConnectionTestUrl(draft.url))
    return copy(
        connectionTestUrl = draft.url,
        connectionTestTimeoutMillis = draft.timeoutMillis,
    ).withNormalizedConnectionTestSettings()
}
