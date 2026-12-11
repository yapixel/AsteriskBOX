// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package features.settings.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.DefaultHonkWanInterface
import app.R
import ui.components.AsteriskCancelButton
import ui.components.AsteriskFilterChip
import ui.components.AsteriskSaveButton
import ui.components.StringListEditor
import ui.components.StringListStatusText
import ui.text.formatTemplate
import utils.toTrimmedNonEmptyDistinctList

private const val MaxAtpdVpnBypassRoutes = 16
private const val MaxAtpdVpnBypassRoutesJoinedLength = 1003
private const val UnsafeControlAndShellChars = "`\$\"';\\|&<>(){}"
private val Ipv4BypassCidrRegex = Regex("^(\\d{1,3}\\.){3}\\d{1,3}/(\\d{1,2})$")
private val Ipv6BypassCidrRegex = Regex("^[0-9A-Fa-f:]+/(\\d{1,3})$")

internal fun isValidAtpdBypassRouteCidr(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || hasUnsafeAtpdOrHonkChars(trimmed)) return false
    val ipv4Match = Ipv4BypassCidrRegex.matchEntire(trimmed)
    if (ipv4Match != null) {
        val parts = trimmed.substringBefore('/').split('.')
        val validOctets = parts.size == 4 && parts.all { octet ->
            octet.toIntOrNull()?.let { it in 0..255 } == true
        }
        val prefix = ipv4Match.groupValues[2].toIntOrNull() ?: return false
        return validOctets && prefix in 1..32
    }
    val ipv6Match = Ipv6BypassCidrRegex.matchEntire(trimmed)
    if (ipv6Match != null) {
        val addr = trimmed.substringBefore('/')
        val prefix = ipv6Match.groupValues[1].toIntOrNull() ?: return false
        return addr.contains(':') && prefix in 1..128
    }
    return false
}

internal fun List<String>.sanitizeAtpdBypassRoutes(): List<String> =
    toTrimmedNonEmptyDistinctList()
        .filter(::isValidAtpdBypassRouteCidr)
        .take(MaxAtpdVpnBypassRoutes)

internal fun isValidWanInterface(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.isNotEmpty() &&
        trimmed.length < 128 &&
        !hasUnsafeAtpdOrHonkChars(trimmed)
}

private fun hasUnsafeAtpdOrHonkChars(value: String): Boolean =
    value.any { ch -> ch.code < 0x20 || ch.code == 0x7F || ch in UnsafeControlAndShellChars }

@Composable
internal fun vpnBypassRoutesSummary(routes: List<String>): String {
    val sanitized = routes.sanitizeAtpdBypassRoutes()
    if (sanitized.isEmpty()) {
        return stringResource(R.string.settings_atpd_vpn_bypass_routes_none)
    }
    return stringResource(R.string.settings_atpd_vpn_bypass_routes_selected)
        .formatTemplate("count" to sanitized.size)
}

@Composable
internal fun VpnBypassRoutesBottomSheet(
    show: Boolean,
    saving: Boolean,
    routes: List<String>,
    onRoutesChange: (List<String>) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var editorPending by remember(show) { mutableStateOf(false) }
    val rawCleaned = routes.toTrimmedNonEmptyDistinctList()
    val sanitized = routes.sanitizeAtpdBypassRoutes()
    val invalidCidrMessage = stringResource(R.string.settings_atpd_vpn_bypass_routes_invalid)
    val countExceededError = if (rawCleaned.size > MaxAtpdVpnBypassRoutes) {
        stringResource(R.string.settings_atpd_vpn_bypass_routes_limit, MaxAtpdVpnBypassRoutes)
    } else {
        null
    }
    val lengthExceededError = if (sanitized.joinToString(",").length > MaxAtpdVpnBypassRoutesJoinedLength) {
        stringResource(R.string.settings_atpd_vpn_bypass_routes_too_long)
    } else {
        null
    }
    val limitError = countExceededError ?: lengthExceededError
    val canSave = !saving && !editorPending && limitError == null

    SettingsModalBottomSheet(
        show = show,
        dismissEnabled = !saving,
        title = stringResource(R.string.settings_atpd_vpn_bypass_routes),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = canSave,
                onClick = {
                    if (canSave) onSave(sanitized)
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        key(show) {
            SettingsSheetContent {
                StringListEditor(
                    editorKey = "atpd-vpn-bypass-routes:$show",
                    title = stringResource(R.string.settings_atpd_vpn_bypass_routes_input),
                    description = stringResource(R.string.settings_atpd_vpn_bypass_routes_summary),
                    values = sanitized,
                    onValuesChange = { next ->
                        onRoutesChange(next.toTrimmedNonEmptyDistinctList().filter(::isValidAtpdBypassRouteCidr))
                    },
                    emptyText = stringResource(R.string.settings_atpd_vpn_bypass_routes_empty),
                    validateInput = { value ->
                        if (isValidAtpdBypassRouteCidr(value)) null else invalidCidrMessage
                    },
                    onPendingChange = { editorPending = it },
                )
                limitError?.let { message ->
                    StringListStatusText(
                        text = message,
                        error = true,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun WanInterfaceBottomSheet(
    show: Boolean,
    saving: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String) -> Unit,
) {
    var fieldResetGeneration by remember(show) { mutableIntStateOf(0) }
    val valid = isValidWanInterface(value)
    val errorText = if (valid) null else stringResource(R.string.settings_honk_wan_interface_invalid)
    val canSave = valid && !saving

    SettingsModalBottomSheet(
        show = show,
        dismissEnabled = !saving,
        title = stringResource(R.string.settings_honk_wan_interface),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = canSave,
                onClick = {
                    if (canSave) onSave(value.trim())
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        key(show) {
            SettingsSheetContent {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_honk_wan_interface_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    key(fieldResetGeneration) {
                        SettingsTextField(
                            value = value,
                            onValueChange = onValueChange,
                            label = stringResource(R.string.settings_honk_wan_interface),
                            errorText = errorText,
                            enabled = !saving,
                        )
                    }
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(DefaultHonkWanInterface, "wlan0", "rmnet_data0", "eth0").forEach { preset ->
                            AsteriskFilterChip(
                                selected = value.trim() == preset,
                                enabled = !saving,
                                label = preset,
                                onClick = {
                                    onValueChange(preset)
                                    fieldResetGeneration += 1
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LanInterfaceBottomSheet(
    show: Boolean,
    saving: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (String) -> Unit,
) {
    var fieldResetGeneration by remember(show) { mutableIntStateOf(0) }
    val trimmed = value.trim()
    val valid = trimmed.isEmpty() || trimmed.split(',').all { entry -> isValidWanInterface(entry.trim()) }
    val errorText = if (valid) null else stringResource(R.string.settings_honk_wan_interface_invalid)
    val canSave = valid && !saving

    SettingsModalBottomSheet(
        show = show,
        dismissEnabled = !saving,
        title = stringResource(R.string.settings_honk_lan_interface),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = canSave,
                onClick = {
                    if (canSave) onSave(trimmed)
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        key(show) {
            SettingsSheetContent {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_honk_lan_interface_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    key(fieldResetGeneration) {
                        SettingsTextField(
                            value = value,
                            onValueChange = onValueChange,
                            label = stringResource(R.string.settings_honk_lan_interface),
                            errorText = errorText,
                            enabled = !saving,
                        )
                    }
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("", "ap0", "wlan1", "rndis0").forEach { preset ->
                            AsteriskFilterChip(
                                selected = trimmed == preset,
                                enabled = !saving,
                                label = preset.ifEmpty { stringResource(R.string.settings_honk_lan_interface_disabled) },
                                onClick = {
                                    onValueChange(preset)
                                    fieldResetGeneration += 1
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NativeApiPortBottomSheet(
    show: Boolean,
    saving: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onSave: (Int) -> Unit,
) {
    val portError = if (isPort(value)) null else stringResource(R.string.settings_local_proxy_port_invalid)
    val canSave = portError == null && !saving

    SettingsModalBottomSheet(
        show = show,
        dismissEnabled = !saving,
        title = stringResource(R.string.settings_honk_native_api_port),
        startAction = {
            AsteriskCancelButton(
                enabled = !saving,
                onClick = onDismissRequest,
            )
        },
        endAction = {
            AsteriskSaveButton(
                enabled = canSave,
                onClick = {
                    value.trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let(onSave)
                },
            )
        },
        onDismissRequest = onDismissRequest,
    ) {
        key(show) {
            SettingsSheetContent {
                Text(
                    text = stringResource(R.string.settings_honk_native_api_port_summary),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                SettingsTextField(
                    value = value,
                    onValueChange = onValueChange,
                    label = stringResource(R.string.settings_honk_native_api_port),
                    errorText = portError,
                    enabled = !saving,
                    keyboardOptions = fiveDigitKeyboardOptions(),
                    sanitizeInput = ::sanitizeFiveDigitInput,
                )
            }
        }
    }
}
