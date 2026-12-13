// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.network

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.LocalAppServices
import app.LocalAppStateStore
import app.R
import app.collectAppState
import engine.honk.runtime.HonkDatapathDiagnostics
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringScaffold
import features.monitoring.MonitoringSectionCard
import features.monitoring.MonitoringValueRow
import features.monitoring.ObserveMonitoring
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch
import ui.icons.AsteriskIcons as Icons
import ui.layout.LocalAdaptiveWindow
import ui.layout.rememberPageGutter

@Composable
internal fun NetworkMonitorPage(padding: PaddingValues) {
    val horizontalPadding = rememberPageGutter()
    val services = LocalAppServices.current
    val monitoring by services.monitoring.state.collectAsState()
    val network = monitoring.network
    val appState by LocalAppStateStore.current.collectAppState()
    val runtimeStatus by services.honkRuntime.status.collectAsState()
    val datapathDiagnostics by services.honkRuntime.datapathDiagnostics.collectAsState()
    val tailscaleStatus by services.honkRuntime.tailscaleStatus.collectAsState()
    val statusGeneration by services.proxyEngine.statusWatchGeneration.collectAsState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val pageSessionId = rememberSaveable { UUID.randomUUID().toString() }
    val copiedMessage = stringResource(R.string.common_copied)
    ObserveMonitoring(MonitoringIntent.Network, pageSessionId)

    LaunchedEffect(appState.proxyRunning, runtimeStatus.coreRunning, runtimeStatus.apiReady, statusGeneration) {
        if (appState.proxyRunning && runtimeStatus.coreRunning && runtimeStatus.apiReady) {
            services.honkRuntime.refreshDatapathDiagnostics(detail = "deep")
            services.honkRuntime.refreshTailscaleStatus()
        }
    }

    fun copy(label: String, value: String) {
        if (value.isBlank()) return
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
            services.tipNotifier.show(copiedMessage)
        }
    }

    val refreshing = network.publicProbe.refreshing
    MonitoringScaffold(
        title = stringResource(R.string.monitor_network_title),
        outerPadding = padding,
        actions = {
            IconButton(
                onClick = {
                    services.monitoring.refreshNetworkStatus()
                    if (appState.proxyRunning && runtimeStatus.coreRunning) {
                        scope.launch {
                            services.honkRuntime.refreshDatapathDiagnostics(detail = "deep")
                            services.honkRuntime.refreshTailscaleStatus()
                        }
                    }
                },
                enabled = !refreshing,
            ) {
                if (refreshing) {
                    NetworkRefreshIndicator()
                } else {
                    Icon(Icons.Rounded.Refresh, stringResource(R.string.monitor_refresh))
                }
            }
        },
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                top = contentPadding.calculateTopPadding() + 8.dp,
                end = horizontalPadding,
                bottom = contentPadding.calculateBottomPadding() + 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item("public") {
                MonitoringSectionCard(stringResource(R.string.monitor_network_public), NetworkContentModifier) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val sideBySide = LocalAdaptiveWindow.current.supportsWideContent &&
                            maxWidth >= 620.dp * LocalDensity.current.fontScale
                        PublicAddressFamilyLayout(sideBySide) { family, cardModifier ->
                            val isIpv4 = family == AddressFamily.Ipv4
                            val familyRefreshing = family in network.publicProbe.refreshingFamilies
                            Box(cardModifier) {
                                PublicAddressFamilyCard(
                                    family = family,
                                    generalResult = if (isIpv4) network.publicProbe.ipv4 else network.publicProbe.ipv6,
                                    cloudflareResult = if (isIpv4) network.publicProbe.cloudflareIpv4 else network.publicProbe.cloudflareIpv6,
                                    refreshing = familyRefreshing,
                                    retryEnabled = !network.publicProbe.refreshing,
                                    onCopy = ::copy,
                                    onRetry = { services.monitoring.refreshPublicNetworkProbe(family) },
                                )
                            }
                        }
                    }
                }
            }
            item("local") {
                MonitoringSectionCard(stringResource(R.string.monitor_network_local), NetworkContentModifier) {
                    Column {
                        CopyableRows(
                            label = stringResource(R.string.monitor_network_local_ipv4),
                            values = network.local.ipv4Addresses,
                            onCopy = ::copy,
                        )
                        CopyableRows(
                            label = stringResource(R.string.monitor_network_local_ipv6),
                            values = network.local.ipv6Addresses,
                            onCopy = ::copy,
                        )
                        CopyableRows(
                            label = stringResource(R.string.monitor_network_gateway),
                            values = network.local.gateways,
                            onCopy = ::copy,
                        )
                        CopyableRows(
                            label = stringResource(R.string.monitor_network_dns),
                            values = network.local.dnsServers,
                            onCopy = ::copy,
                        )
                        CopyableRows(
                            label = stringResource(R.string.monitor_network_interface),
                            values = listOfNotNull(network.local.interfaceName.takeIf { it.isNotBlank() }),
                            onCopy = ::copy,
                        )
                    }
                }
            }
            item("datapath") {
                DatapathDiagnosticsCard(
                    running = appState.proxyRunning && runtimeStatus.coreRunning,
                    diagnostics = datapathDiagnostics,
                    onRefresh = {
                        scope.launch {
                            services.honkRuntime.refreshDatapathDiagnostics(detail = "deep")
                        }
                    },
                )
            }
            item("tailscale") {
                TailscaleStatusCard(
                    running = appState.proxyRunning && runtimeStatus.coreRunning,
                    status = tailscaleStatus,
                    onCopy = ::copy,
                    onRefresh = {
                        scope.launch {
                            services.honkRuntime.refreshTailscaleStatus()
                        }
                    },
                    onSelectExitNode = { instanceName, exitNode ->
                        scope.launch {
                            services.honkRuntime.setTailscaleExitNode(instanceName, exitNode)
                                .onFailure { error ->
                                    services.tipNotifier.showError(error)
                                }
                        }
                    },
                )
            }
            item("privacy") {
                MonitoringSectionCard(stringResource(R.string.monitor_network_privacy), NetworkContentModifier) {
                    Text(
                        stringResource(
                            R.string.monitor_network_privacy_body,
                            DefaultPublicProbeEndpoints.joinToString { it.host },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TailscaleStatusCard(
    running: Boolean,
    status: engine.honk.runtime.HonkTailscaleStatusResponse?,
    onCopy: (String, String) -> Unit,
    onRefresh: () -> Unit,
    onSelectExitNode: (String, String?) -> Unit,
) {
    val instances = status?.instances.orEmpty()
    MonitoringSectionCard(stringResource(R.string.monitor_tailscale_title), NetworkContentModifier) {
        when {
            !running -> Text(
                text = stringResource(R.string.monitor_tailscale_stopped),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            instances.isEmpty() -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.monitor_tailscale_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRefresh) {
                    Text(stringResource(R.string.common_retry))
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                instances.forEach { instance ->
                    val name = (instance["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                        .ifBlank { "Tailscale" }
                    val ready = (instance["ready"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
                    val selfIps = (instance["self_ips"] as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        .orEmpty()
                    val exitNode = (instance["exit_node"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    val peers = (instance["peers"] as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                        .orEmpty()
                    val onlinePeers = peers.filter {
                        (it["online"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${if (ready) stringResource(R.string.monitor_tailscale_ready) else stringResource(R.string.monitor_tailscale_connecting)} · ${onlinePeers.size}/${peers.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onRefresh) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                    if (selfIps.isNotEmpty()) {
                        CopyableRows(
                            label = stringResource(R.string.monitor_tailscale_self_ips),
                            values = selfIps,
                            onCopy = onCopy,
                        )
                    }
                    var exitNodeMenuExpanded by remember(name) { mutableStateOf(false) }
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { exitNodeMenuExpanded = true }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.monitor_tailscale_exit_node),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = exitNode ?: stringResource(R.string.monitor_tailscale_exit_node_off),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (exitNode != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        androidx.compose.material3.DropdownMenu(
                            expanded = exitNodeMenuExpanded,
                            onDismissRequest = { exitNodeMenuExpanded = false },
                        ) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.monitor_tailscale_exit_node_off)) },
                                onClick = {
                                    exitNodeMenuExpanded = false
                                    onSelectExitNode(name, null)
                                },
                            )
                            onlinePeers.forEach { peer ->
                                val peerName = (peer["name"] as? kotlinx.serialization.json.JsonPrimitive)
                                    ?.content
                                    ?.takeIf { it.isNotBlank() }
                                    ?: return@forEach
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(peerName) },
                                    onClick = {
                                        exitNodeMenuExpanded = false
                                        onSelectExitNode(name, peerName)
                                    },
                                )
                            }
                        }
                    }
                    if (onlinePeers.isNotEmpty()) {
                        androidx.compose.material3.HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            onlinePeers.take(12).forEach { peer ->
                                val peerName = (peer["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                                    .ifBlank { "peer" }
                                val peerIp = (peer["addresses"] as? kotlinx.serialization.json.JsonArray)
                                    ?.firstOrNull()
                                    ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                                    .orEmpty()
                                val route = (peer["route"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                    ?.takeIf { it.isNotBlank() && it != "null" }
                                val rtt = (peer["direct_rtt_ms"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                                    ?.takeIf { it.isNotBlank() && it != "null" }
                                val routeLabel = listOfNotNull(
                                    route,
                                    rtt?.let { "${it}ms" },
                                ).joinToString(" · ")
                                val isDirect = route?.equals("direct", ignoreCase = true) == true
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = peerName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                        if (peerIp.isNotEmpty()) {
                                            Text(
                                                text = peerIp,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (routeLabel.isNotEmpty()) {
                                        Text(
                                            text = routeLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isDirect) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DatapathDiagnosticsCard(
    running: Boolean,
    diagnostics: HonkDatapathDiagnostics?,
    onRefresh: () -> Unit,
) {
    MonitoringSectionCard(stringResource(R.string.monitor_network_datapath), NetworkContentModifier) {
        if (!running) {
            Text(
                text = stringResource(R.string.monitor_service_not_enabled),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (diagnostics == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.monitor_network_datapath_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRefresh) {
                    Text(stringResource(R.string.common_retry))
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MonitoringValueRow(
                    label = stringResource(R.string.monitor_network_datapath_kind),
                    value = diagnostics.kind.ifBlank { "ebpf" },
                )
                MonitoringValueRow(
                    label = stringResource(R.string.monitor_network_datapath_state),
                    value = diagnostics.state.ifBlank { "—" },
                )
                diagnostics.routingGenerationId?.takeIf { it.isNotBlank() }?.let { generationId ->
                    MonitoringValueRow(
                        label = stringResource(R.string.monitor_network_datapath_generation),
                        value = generationId,
                    )
                }
                val admissionText = when {
                    diagnostics.admissionPressure == true -> "pressure"
                    diagnostics.retireActive == true -> "retiring"
                    diagnostics.admissionEnabled == true -> "enabled"
                    diagnostics.admissionEnabled == false -> "disabled"
                    else -> "—"
                }
                MonitoringValueRow(
                    label = stringResource(R.string.monitor_network_datapath_admission),
                    value = admissionText,
                )
                val degradationsText = if (diagnostics.degradations.isEmpty()) {
                    stringResource(R.string.monitor_network_datapath_healthy)
                } else {
                    diagnostics.degradations.joinToString("; ") { item ->
                        item.message.ifBlank { item.code.ifBlank { item.component } }
                    }
                }
                MonitoringValueRow(
                    label = stringResource(R.string.monitor_network_datapath_degradations),
                    value = degradationsText,
                )
            }
        }
    }
}

@Composable
private fun PublicAddressFamilyLayout(
    sideBySide: Boolean,
    content: @Composable (AddressFamily, Modifier) -> Unit,
) {
    if (sideBySide) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AddressFamily.entries.forEach { family -> content(family, Modifier.weight(1f)) }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AddressFamily.entries.forEach { family -> content(family, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun NetworkRefreshIndicator() {
    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
}

private data class AddressFamilyPairResults(
    val general: PublicAddressProbeResult,
    val cloudflare: PublicAddressProbeResult,
) {
    val hasRetryableError: Boolean
        get() = general.hasRetryableError || cloudflare.hasRetryableError
}

@Composable
private fun PublicAddressFamilyCard(
    family: AddressFamily,
    generalResult: PublicAddressProbeResult,
    cloudflareResult: PublicAddressProbeResult,
    refreshing: Boolean,
    retryEnabled: Boolean,
    onCopy: (String, String) -> Unit,
    onRetry: () -> Unit,
) {
    val familyLabel = stringResource(
        if (family == AddressFamily.Ipv4) R.string.common_ipv4 else R.string.common_ipv6
    )
    val results = AddressFamilyPairResults(general = generalResult, cloudflare = cloudflareResult)
    var settledResults by remember { mutableStateOf(results) }
    if (!refreshing) SideEffect { settledResults = results }
    val retrying = refreshing && settledResults.hasRetryableError
    val displayed = if (retrying) settledResults else results
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = familyLabel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (displayed.hasRetryableError) {
                    Box(
                        modifier = Modifier.matchParentSize()
                            .wrapContentSize(Alignment.CenterEnd, unbounded = true),
                    ) {
                        if (retrying) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                NetworkRefreshIndicator()
                            }
                        } else {
                            TextButton(onClick = onRetry, enabled = retryEnabled && !refreshing) {
                                Text(stringResource(R.string.common_retry))
                            }
                        }
                    }
                }
            }

            PublicAddressSection(
                title = stringResource(R.string.monitor_network_probe_general),
                result = displayed.general,
                family = family,
                onCopy = { onCopy(familyLabel, it) },
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(vertical = 2.dp),
            )
            PublicAddressSection(
                title = stringResource(R.string.monitor_network_probe_cloudflare),
                result = displayed.cloudflare,
                family = family,
                onCopy = { onCopy(familyLabel, it) },
            )
        }
    }
}

private val PublicAddressProbeResult.hasRetryableError: Boolean
    get() = error != null && error != PublicProbeError.Unavailable

@Composable
private fun PublicAddressSection(
    title: String,
    result: PublicAddressProbeResult,
    family: AddressFamily,
    onCopy: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ProbeSectionTitle(title)
        PublicAddressValues(result, family, onCopy)
    }
}

@Composable
private fun ProbeSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PublicAddressValues(
    result: PublicAddressProbeResult,
    family: AddressFamily,
    onCopy: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (result.error == PublicProbeError.Unavailable || result.address.isBlank()) {
            val unavailable = if (family == AddressFamily.Ipv6) {
                R.string.monitor_network_probe_unallocated_ipv6
            } else {
                R.string.monitor_network_probe_unallocated_ipv4
            }
            Text(
                text = if (result.error == PublicProbeError.Unavailable) stringResource(unavailable) else "—",
                style = typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        } else {
            CopyableProbeText(
                result.address,
                typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, color = scheme.onSurface),
                onCopy,
            )
        }
        val location = result.locationSummary(formatCloudflareColo(result.colo)).ifBlank { result.countryCode }
        val flag = countryCodeToEmoji(result.countryCode)
        CopyableProbeText(
            location,
            typography.bodyMedium.copy(color = scheme.primary),
            onCopy,
            label = listOf(flag, location).filter(String::isNotBlank).joinToString(" "),
        )
        val detailStyle = typography.bodyMedium.copy(color = scheme.onSurfaceVariant)
        CopyableProbeText(result.asn, detailStyle, onCopy)
        CopyableProbeText(result.isp, detailStyle, onCopy)
        if (result.warp.equals("on", ignoreCase = true)) {
            Text("WARP", style = detailStyle)
        }
        result.durationMillis?.let { duration ->
            Text(
                stringResource(R.string.monitor_network_request_duration_value, duration),
                style = typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (result.error != null && result.error != PublicProbeError.Unavailable) {
            Text(
                result.errorMessage.ifBlank { publicProbeErrorLabel(result.error) },
                style = typography.bodySmall,
                color = scheme.error,
            )
        }
    }
}

@Composable
private fun CopyableProbeText(
    value: String,
    style: TextStyle,
    onCopy: (String) -> Unit,
    label: String = value,
) {
    if (value.isBlank()) return
    Text(
        text = label,
        modifier = Modifier.clickable(
            onClickLabel = stringResource(R.string.monitor_copy_value),
            onClick = { onCopy(value) },
        ),
        style = style,
    )
}

@Composable
private fun CopyableRows(label: String, values: List<String>, onCopy: (String, String) -> Unit) {
    if (values.isEmpty()) {
        MonitoringValueRow(
            label = label,
            value = "—",
            verticalAlignment = Alignment.CenterVertically,
            trailing = { Spacer(Modifier.size(48.dp)) },
        )
    } else {
        values.forEach { value ->
            MonitoringValueRow(
                label = label,
                value = value,
                monospace = true,
                valueMaxLines = Int.MAX_VALUE,
                verticalAlignment = Alignment.CenterVertically,
                trailing = {
                    IconButton(onClick = { onCopy(label, value) }) {
                        Icon(Icons.Rounded.ContentCopy, stringResource(R.string.monitor_copy_value))
                    }
                },
            )
        }
    }
}

@Composable
private fun publicProbeErrorLabel(error: PublicProbeError): String = stringResource(
    when (error) {
        PublicProbeError.Timeout -> R.string.monitor_network_error_timeout
        PublicProbeError.Network -> R.string.monitor_network_error_request
        PublicProbeError.InvalidResponse -> R.string.monitor_network_error_response
        PublicProbeError.Unavailable -> R.string.monitor_network_error_unavailable
    },
)

private val NetworkContentModifier = Modifier.widthIn(max = 960.dp).fillMaxWidth()

@Composable
internal fun formatCloudflareColo(colo: String): String {
    val code = colo.trim().uppercase(Locale.ROOT)
    if (code.isEmpty()) return ""
    val cityResource = when (code) {
        "AMS" -> R.string.monitor_network_colo_ams
        "CDG" -> R.string.monitor_network_colo_cdg
        "DFW" -> R.string.monitor_network_colo_dfw
        "EWR" -> R.string.monitor_network_colo_ewr
        "FRA" -> R.string.monitor_network_colo_fra
        "HKG" -> R.string.monitor_network_colo_hkg
        "IAD" -> R.string.monitor_network_colo_iad
        "ICN" -> R.string.monitor_network_colo_icn
        "KHH" -> R.string.monitor_network_colo_khh
        "KIX" -> R.string.monitor_network_colo_kix
        "LAX" -> R.string.monitor_network_colo_lax
        "LHR" -> R.string.monitor_network_colo_lhr
        "MEL" -> R.string.monitor_network_colo_mel
        "NRT" -> R.string.monitor_network_colo_nrt
        "ORD" -> R.string.monitor_network_colo_ord
        "SEA" -> R.string.monitor_network_colo_sea
        "SFO" -> R.string.monitor_network_colo_sfo
        "SIN" -> R.string.monitor_network_colo_sin
        "SJC" -> R.string.monitor_network_colo_sjc
        "SYD" -> R.string.monitor_network_colo_syd
        "TPE" -> R.string.monitor_network_colo_tpe
        else -> null
    }
    return if (cityResource != null) {
        stringResource(R.string.monitor_network_colo_named, stringResource(cityResource), code)
    } else {
        stringResource(R.string.monitor_network_colo_unknown, code)
    }
}
