// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.monitoring.connections

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.LocalAppServices
import app.LocalAppStateStore
import app.R
import app.collectAppState
import app.managedReferenceRemarks
import app.navigation.Route
import app.visibleManagedReference
import coil3.compose.AsyncImage
import features.home.destinationGeo
import features.home.formatHomeCompactBytes
import features.monitoring.ConnectionMonitorStatus
import features.monitoring.ConnectionRouteKind
import features.monitoring.ConnectionSort
import features.monitoring.HurgeConnection
import features.monitoring.MonitoringConnectionsFocusState
import features.monitoring.overlay.ConnectionOverlayToggle
import features.monitoring.MonitoringDnsSummary
import features.monitoring.MonitoringIntent
import features.monitoring.MonitoringScaffold
import features.monitoring.MonitoringMenuGroupHeader
import features.monitoring.MonitoringPauseButton
import features.monitoring.MonitoringStatusHeader
import features.monitoring.MonitoringStatusMenu
import features.monitoring.formatMonitoringRatePair
import features.monitoring.totalBytes
import features.monitoring.totalRate
import features.monitoring.ObserveMonitoring
import features.monitoring.buildMonitoringConnectionsFocusState
import features.monitoring.clearDisplayedConnections
import features.monitoring.discardDisplayedConnection
import features.monitoring.filterConnections
import features.monitoring.network.countryCodeToEmoji
import features.monitoring.dns.DnsRecord
import features.monitoring.dns.DnsRecordFilter
import features.monitoring.dns.filterDnsRecords
import features.monitoring.reduceConnections
import features.monitoring.resolveDisplayedConnections
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import system.ProxyAppIconRequest
import ui.components.AsteriskActionButton
import ui.components.AsteriskCancelButton
import ui.components.AsteriskDropdownMenuItem
import ui.components.AsteriskExpansionIndicator
import ui.components.AsteriskFilterChip
import ui.components.AsteriskTopBarControls
import ui.layout.rememberPageGutter
import ui.theme.AsteriskMotion
import ui.theme.AsteriskShapeTokens
import ui.theme.asteriskSurfaceStyle
import utils.toReadableBytes
import ui.icons.AsteriskIcons as Icons

internal enum class ConnectionMonitorTab(val routeFilter: ConnectionRouteKind? = null) {
    All,
    Proxy(ConnectionRouteKind.Proxy),
    Direct(ConnectionRouteKind.Direct),
    App,
    Dns;

    val replacesConnections: Boolean
        get() = this == Dns
}

internal const val ConnectionIconSizeDp = 36
private val ConnectionAppLookupDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun ConnectionsMonitorPage(
    padding: PaddingValues,
    route: Route.ConnectionsMonitor = Route.ConnectionsMonitor(),
) {
    val horizontalPadding = rememberPageGutter()
    val services = LocalAppServices.current
    val appState by LocalAppStateStore.current.collectAppState()
    val monitoring by services.monitoring.state.collectAsState()
    val connections = monitoring.connections
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val iconSizePx = with(LocalDensity.current) { ConnectionIconSizeDp.dp.roundToPx() }
    var query by rememberSaveable { mutableStateOf("") }
    var countryScope by rememberSaveable(route.country) { mutableStateOf(route.country) }
    var cityScope by rememberSaveable(route.city) { mutableStateOf(route.city) }
    var domainScope by rememberSaveable(route.domain) { mutableStateOf(route.domain) }
    var dnsQuery by rememberSaveable { mutableStateOf("") }
    var dnsFilters by rememberSaveable { mutableStateOf(arrayListOf<DnsRecordFilter>()) }
    var dnsSlowestFirst by rememberSaveable { mutableStateOf(false) }
    var selectedDnsUpstream by rememberSaveable { mutableStateOf<String?>(null) }
    val dnsListState = key(dnsFilters, dnsSlowestFirst, dnsQuery, selectedDnsUpstream) { rememberLazyListState() }
    val dnsAvailable by services.monitoring.dnsAvailable.collectAsState(initial = null)
    val tabs = remember(dnsAvailable) {
        ConnectionMonitorTab.entries.filter { it != ConnectionMonitorTab.Dns || dnsAvailable == true }
    }
    var selectedTab by rememberSaveable(route) {
        mutableStateOf(
            if (route.country != null || route.domain != null) ConnectionMonitorTab.All
            else ConnectionMonitorTab.App,
        )
    }
    val tab = selectedTab.takeIf { it in tabs } ?: ConnectionMonitorTab.App
    LaunchedEffect(dnsAvailable) {
        if (dnsAvailable == false && selectedTab == ConnectionMonitorTab.Dns) {
            selectedTab = ConnectionMonitorTab.App
        }
    }
    val showDns = tab == ConnectionMonitorTab.Dns
    var sort by rememberSaveable(route.sort) { mutableStateOf(route.sort) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    var expandedAppKeys by remember { mutableStateOf(emptySet<String>()) }
    var showCloseAllConfirmation by rememberSaveable { mutableStateOf(false) }
    var operationInProgress by rememberSaveable { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var frozenDns by remember { mutableStateOf<MonitoringDnsSummary?>(null) }
    var frozenConnections by remember { mutableStateOf(connections) }
    val history = remember { ConnectionPageHistory(HurgeConnection::id) }
    var pageSnapshot by remember { mutableStateOf(ConnectionPageSnapshot<HurgeConnection>()) }
    var frozenPageSnapshot by remember { mutableStateOf(pageSnapshot) }
    var showClosed by remember { mutableStateOf(false) }
    var previousServiceRunning by remember { mutableStateOf(appState.proxyRunning) }
    LaunchedEffect(appState.proxyRunning, connections) {
        val restarted = !previousServiceRunning && appState.proxyRunning
        previousServiceRunning = appState.proxyRunning
        pageSnapshot = history.update(
            running = appState.proxyRunning,
            successful = connections.status == ConnectionMonitorStatus.Available && !connections.stale,
            snapshotMillis = connections.snapshot.updatedAtMillis,
            connections = connections.snapshot.connections,
            nowMillis = System.currentTimeMillis(),
        )
        if (restarted || !appState.proxyRunning) {
            showCloseAllConfirmation = false
            paused = false
            frozenDns = null
            selectedId = null
            frozenPageSnapshot = pageSnapshot
            frozenConnections = connections
        }
    }
    val displayedHistory = if (paused) frozenPageSnapshot else pageSnapshot
    val listedConnections = if (showClosed) {
        displayedHistory.closed.values.toList().asReversed().map {
            it.connection.copy(uploadBytesPerSecond = 0L, downloadBytesPerSecond = 0L)
        }
    } else displayedHistory.active
    val liveIds = remember(pageSnapshot.active) { pageSnapshot.active.mapTo(HashSet(), HurgeConnection::id) }
    val closeFailed = stringResource(R.string.monitor_connections_close_failed)
    val closeAllFailed = stringResource(R.string.monitor_connections_close_all_failed)
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val globalSelectorLabel = stringResource(R.string.routing_global)
    val directLabel = stringResource(R.string.routing_direct)
    val referenceLabels = remember(appState, globalSelectorLabel, directLabel) {
        connectionPolicyChainReferenceLabels(
            managedLabels = appState.managedReferenceRemarks(),
            globalSelectorLabel = globalSelectorLabel,
            directLabel = directLabel,
        )
    }
    ObserveMonitoring(if (showDns) MonitoringIntent.Dns else MonitoringIntent.Connections)
    val dnsState = if (showDns && appState.proxyRunning) {
        val dns = frozenDns ?: services.monitoring.dns.collectAsStateWithLifecycle().value
        if (dns.status == ConnectionMonitorStatus.ServiceStopped) {
            MonitoringDnsSummary(status = ConnectionMonitorStatus.Loading)
        } else dns
    } else MonitoringDnsSummary()
    val filteredDnsRecords = when {
        !showDns -> emptyList()
        dnsFilters.isEmpty() && !dnsSlowestFirst && dnsQuery.isBlank() && selectedDnsUpstream == null ->
            remember(dnsState.records) { dnsState.records.asReversed() }
        else -> {
            val filters = dnsFilters
            val slowest = dnsSlowestFirst
            val queryText = dnsQuery
            val upstream = selectedDnsUpstream
            val records = dnsState.records
            key(filters, slowest, queryText, upstream) {
                val filtered by produceState<List<DnsRecord>?>(null, records) {
                    value = withContext(Dispatchers.Default) {
                        filterDnsRecords(records, filters, slowest, queryText, upstream)
                    }
                }
                filtered
            }
        }
    }

    val displayedConnections = resolveDisplayedConnections(
        latest = connections,
        frozen = frozenConnections,
        paused = paused,
    )
    val connectionRefreshMillis = displayedConnections.snapshot.updatedAtMillis
    val appResolver = remember(context) { ConnectionAppResolver(context) }
    val hasScopeOrQuery = query.isNotBlank() || countryScope != null || domainScope != null
    val scopedConnections = if (tab.replacesConnections) {
        emptyList()
    } else if (!hasScopeOrQuery) {
        listedConnections
    } else {
        val filtered by produceState(
            initialValue = listedConnections,
            listedConnections,
            query,
            countryScope,
            cityScope,
            domainScope,
            locale,
            referenceLabels,
            appResolver,
        ) {
            value = withContext(Dispatchers.Default) {
                filterConnections(
                    connections = listedConnections,
                    query = query,
                    country = countryScope,
                    city = cityScope,
                    domain = domainScope,
                    locale = locale,
                    labels = referenceLabels,
                    resolver = appResolver,
                )
            }
        }
        filtered
    }
    val visibleConnections = remember(scopedConnections, tab, sort, showClosed, displayedHistory) {
        if (tab.replacesConnections) emptyList() else reduceConnections(
            connections = scopedConnections,
            route = tab.routeFilter,
            sort = sort,
            closedAt = { id -> displayedHistory.closed[id]?.detectedAtMillis },
        )
    }
    val appGroups = if (tab == ConnectionMonitorTab.App) {
        val groups by produceState(emptyList<ConnectionAppGroup>(), visibleConnections, appResolver) {
            value = withContext(ConnectionAppLookupDispatcher) {
                groupConnectionsByApp(visibleConnections, appResolver::resolve)
            }
        }
        groups
    } else emptyList()
    val appRows = remember(appGroups, expandedAppKeys) {
        buildConnectionAppRows(appGroups, expandedAppKeys)
    }

    fun closeConnection(connection: HurgeConnection) {
        if (operationInProgress || !appState.proxyRunning || connection.id !in liveIds) return
        if (selectedId == connection.id) selectedId = null
        operationInProgress = true
        scope.launch {
            services.monitoring.closeConnection(connection.id)
                .onSuccess {
                    frozenConnections = discardDisplayedConnection(frozenConnections, connection.id)
                    frozenPageSnapshot = frozenPageSnapshot.copy(
                        active = frozenPageSnapshot.active.filterNot { it.id == connection.id },
                    )
                }
                .onFailure { error -> services.tipNotifier.showError(error, closeFailed) }
            operationInProgress = false
        }
    }

    @Composable
    fun ConnectionCardItem(
        connection: HurgeConnection,
        first: Boolean,
        last: Boolean,
        modifier: Modifier = Modifier,
    ) {
        val app = if (tab != ConnectionMonitorTab.App) {
            key(connection.uid, connection.process, connection.processPath) {
                val identity by produceState<ConnectionAppIdentity?>(null, appResolver) {
                    value = withContext(ConnectionAppLookupDispatcher) { appResolver.resolve(connection) }
                }
                identity
            }
        } else null
        ConnectionCard(
            connection = connection,
            connectionRefreshMillis = connectionRefreshMillis,
            app = app,
            first = first,
            last = last,
            iconSizePx = iconSizePx,
            selected = selectedId == connection.id,
            onOpen = {
                selectedId = if (selectedId == connection.id) null else connection.id
            },
            onClose = { closeConnection(connection) },
            closeEnabled = !showClosed && appState.proxyRunning &&
                connection.id in liveIds && !operationInProgress,
            detectedClosedAt = if (showClosed) displayedHistory.closed[connection.id]?.detectedAtMillis else null,
            modifier = modifier,
            referenceLabels = referenceLabels,
            unavailableLabel = unavailableLabel,
        )
    }

    MonitoringScaffold(
        searchQuery = if (showDns) dnsQuery else query,
        onSearchQueryChange = { if (showDns) dnsQuery = it else query = it },
        searchPlaceholder = stringResource(
            if (showDns) R.string.monitor_dns_search else R.string.monitor_connections_search,
        ),
        title = stringResource(R.string.monitor_connections_title),
        beforeSearch = { ConnectionOverlayToggle(appState.proxyRunning) },
        outerPadding = padding,
        toolbar = {
            AsteriskTopBarControls {
                ConnectionControls(
                    tabs = tabs,
                    tab = tab,
                    onTabChange = { next ->
                        selectedTab = next
                        if (next == ConnectionMonitorTab.Dns) {
                            showCloseAllConfirmation = false
                        }
                    },
                )
            }
        },
    ) { contentPadding ->
        if (showDns) {
            DnsMonitorContent(
                status = dnsState.status,
                records = dnsState.records,
                filteredRecords = filteredDnsRecords,
                paused = frozenDns != null,
                onTogglePaused = { frozenDns = dnsState.takeIf { frozenDns == null } },
                error = if (dnsState.unsupported) stringResource(R.string.monitor_dns_unsupported) else "",
                hasActiveFilter = dnsFilters.isNotEmpty() || dnsQuery.isNotBlank() || selectedDnsUpstream != null,
                filters = dnsFilters,
                onFilterChange = { dnsFilters = ArrayList(it) },
                slowestFirst = dnsSlowestFirst,
                onSortChange = { dnsSlowestFirst = it },
                selectedUpstream = selectedDnsUpstream,
                onUpstreamSelect = { selectedDnsUpstream = it },
                onDomainClick = { domain ->
                    domainScope = domain
                    countryScope = null
                    cityScope = null
                    selectedTab = ConnectionMonitorTab.All
                },
                iconSizePx = iconSizePx,
                listState = dnsListState,
                contentPadding = contentPadding,
            )
            return@MonitoringScaffold
        }
        val selectedConnection = selectedId?.let { id -> visibleConnections.firstOrNull { it.id == id } }
        ConnectionMonitorLayout(
            contentPadding = contentPadding,
            selection = selectedConnection,
            title = stringResource(R.string.monitor_connections_details),
            selectionKey = HurgeConnection::id,
            onDismiss = { selectedId = null },
            list = { modifier ->
                LazyColumn(
                    state = listState,
                    modifier = modifier,
                    contentPadding = PaddingValues(
                        start = horizontalPadding,
                        top = contentPadding.calculateTopPadding() + 8.dp,
                        end = horizontalPadding,
                        bottom = contentPadding.calculateBottomPadding() + 20.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    item("status") {
                        ConnectionsMonitorStatus(
                            state = buildMonitoringConnectionsFocusState(
                                displayedConnections.copy(
                                    status = if (showClosed) ConnectionMonitorStatus.Available else displayedConnections.status,
                                    activeCount = if (showClosed) listedConnections.size else displayedConnections.activeCount,
                                    snapshot = displayedConnections.snapshot.copy(connections = listedConnections),
                                ),
                            ),
                            sort = sort,
                            onSortChange = { sort = it },
                            closeAllEnabled = appState.proxyRunning && liveIds.isNotEmpty() && !operationInProgress,
                            onCloseAll = { showCloseAllConfirmation = true },
                            paused = paused,
                            onTogglePaused = {
                                if (!paused) {
                                    frozenConnections = connections
                                    frozenPageSnapshot = pageSnapshot
                                }
                                paused = !paused
                            },
                            showClosed = showClosed,
                            onShowClosedChange = { closed ->
                                showClosed = closed
                                selectedId = null
                                if (closed && sort == ConnectionSort.StartedAt) {
                                    sort = ConnectionSort.ClosedAt
                                } else if (!closed && sort == ConnectionSort.ClosedAt) {
                                    sort = ConnectionSort.Traffic
                                }
                            },
                        )
                    }
                    if (countryScope != null || domainScope != null) {
                        item("scope") {
                            Row(
                                modifier = ContentWidthModifier.padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                countryScope?.let { code ->
                                    val label = formatConnectionDetailLocation(code, cityScope, locale)
                                    AsteriskFilterChip(
                                        selected = true,
                                        onClick = {
                                            countryScope = null
                                            cityScope = null
                                        },
                                        label = label,
                                        trailingIcon = {
                                            Icon(
                                                Icons.Rounded.Clear,
                                                contentDescription = stringResource(R.string.monitor_dns_filter_clear),
                                            )
                                        },
                                    )
                                }
                                domainScope?.let { domain ->
                                    AsteriskFilterChip(
                                        selected = true,
                                        onClick = { domainScope = null },
                                        label = domain,
                                        trailingIcon = {
                                            Icon(
                                                Icons.Rounded.Clear,
                                                contentDescription = stringResource(R.string.monitor_dns_filter_clear),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                    when {
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.ServiceStopped -> item("stopped") {
                            StatusCard(stringResource(R.string.monitor_service_not_enabled))
                        }
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.Loading -> item("loading") {
                            StatusCard(stringResource(R.string.monitor_loading), loading = true)
                        }
                        !showClosed && displayedConnections.status == ConnectionMonitorStatus.Error &&
                            displayedConnections.snapshot.updatedAtMillis == 0L -> item("error") {
                            StatusCard(displayedConnections.error.ifBlank { stringResource(R.string.monitor_data_unavailable) })
                        }
                        visibleConnections.isEmpty() -> item("empty") {
                            StatusCard(
                                empty = true,
                                message = if (!hasScopeOrQuery && tab.routeFilter == null) {
                                    stringResource(
                                        if (showClosed) R.string.monitor_connections_closed_empty
                                        else R.string.monitor_connections_empty,
                                    )
                                } else {
                                    stringResource(R.string.monitor_connections_no_match)
                                },
                            )
                        }
                        else -> {
                            if (displayedConnections.stale) item("stale") {
                                StatusCard(stringResource(R.string.monitor_data_stale))
                                Spacer(Modifier.size(8.dp))
                            }
                            if (tab == ConnectionMonitorTab.App) {
                                itemsIndexed(appRows, key = { _, row -> row.key }) { index, row ->
                                    val modifier = Modifier.animateItem(
                                        fadeInSpec = AsteriskMotion.effects(),
                                        placementSpec = AsteriskMotion.spatial(),
                                        fadeOutSpec = AsteriskMotion.effects(),
                                    )
                                    when (row) {
                                        is ConnectionAppRow.Group -> ConnectionAppGroupCard(
                                            group = row.group,
                                            expanded = row.group.key in expandedAppKeys,
                                            iconSizePx = iconSizePx,
                                            modifier = modifier,
                                            onToggle = {
                                                expandedAppKeys = expandedAppKeys.toggleAppGroup(row.group.key)
                                            },
                                        )
                                        is ConnectionAppRow.Link -> ConnectionCardItem(
                                            connection = row.connection,
                                            first = appRows.getOrNull(index - 1) !is ConnectionAppRow.Link,
                                            last = appRows.getOrNull(index + 1) !is ConnectionAppRow.Link,
                                            modifier = modifier,
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(visibleConnections, key = { _, connection -> connection.id }) { index, connection ->
                                    ConnectionCardItem(connection, first = index == 0, last = index == visibleConnections.lastIndex)
                                }
                            }
                        }
                    }
                }
            },
            details = { connection ->
                val closedAt = if (showClosed) {
                    displayedHistory.closed[connection.id]?.detectedAtMillis
                } else null
                if (closedAt == null) {
                    MonitoringDetailRow(
                        stringResource(R.string.monitor_connections_rate),
                        formatConnectionTraffic(connection, showRate = true),
                    )
                }
                ConnectionDetails(
                    connection = connection,
                    connectionRefreshMillis = connectionRefreshMillis,
                    policyChain = connectionPolicyChain(connection, referenceLabels, unavailableLabel),
                    detectedClosedAt = closedAt,
                )
            },
        )
    }

    if (!showDns && showCloseAllConfirmation) {
        AlertDialog(
            onDismissRequest = { showCloseAllConfirmation = false },
            title = { Text(stringResource(R.string.monitor_connections_close_all)) },
            text = {
                val activeCount = displayedConnections.activeCount ?: 0
                Text(
                    pluralStringResource(
                        R.plurals.monitor_connections_close_all_message,
                        activeCount,
                        activeCount,
                    ),
                )
            },
            confirmButton = {
                AsteriskActionButton(
                    text = stringResource(R.string.monitor_connections_close_all_confirm),
                    icon = Icons.Rounded.LinkOff,
                    enabled = appState.proxyRunning && liveIds.isNotEmpty() && !operationInProgress,
                    onClick = {
                        showCloseAllConfirmation = false
                        operationInProgress = true
                        scope.launch {
                            services.monitoring.closeAllConnections()
                                .onSuccess {
                                    frozenConnections = clearDisplayedConnections(frozenConnections)
                                    frozenPageSnapshot = frozenPageSnapshot.copy(active = emptyList())
                                }
                                .onFailure { error -> services.tipNotifier.showError(error, closeAllFailed) }
                            operationInProgress = false
                        }
                    },
                )
            },
            dismissButton = {
                AsteriskCancelButton(
                    onClick = { showCloseAllConfirmation = false },
                )
            },
        )
    }
}

@Composable
private fun ConnectionsMonitorStatus(
    state: MonitoringConnectionsFocusState,
    sort: ConnectionSort,
    onSortChange: (ConnectionSort) -> Unit,
    closeAllEnabled: Boolean,
    onCloseAll: () -> Unit,
    paused: Boolean,
    onTogglePaused: () -> Unit,
    showClosed: Boolean,
    onShowClosedChange: (Boolean) -> Unit,
) {
    var showOptionsMenu by remember { mutableStateOf(false) }
    val activeLabel = stringResource(R.string.monitor_connections_active)
    val closedLabel = stringResource(R.string.monitor_connections_closed)
    val summary = when (state.status) {
        ConnectionMonitorStatus.ServiceStopped -> stringResource(R.string.monitor_service_not_enabled)
        ConnectionMonitorStatus.Loading -> stringResource(R.string.monitor_loading)
        ConnectionMonitorStatus.Error -> state.error.ifBlank { stringResource(R.string.monitor_data_unavailable) }
        ConnectionMonitorStatus.Available -> stringResource(
            R.string.monitor_connections_focus_routes,
            state.proxyCount,
            state.directCount,
        )
    }
    MonitoringStatusHeader(
        title = stringResource(R.string.monitor_connections_total),
        value = state.activeCount?.toString() ?: "—",
        summary = summary,
        modifier = ContentWidthModifier.padding(bottom = 8.dp),
        statusRowOffset = 4.dp,
        titleActionWidth = 96.dp,
        titleAction = { actionsModifier ->
            Row(actionsModifier) {
                IconButton(onClick = onCloseAll, enabled = closeAllEnabled) {
                    Icon(
                        imageVector = Icons.Rounded.LinkOff,
                        contentDescription = stringResource(R.string.monitor_connections_close_all),
                        modifier = Modifier.size(20.dp),
                    )
                }
                MonitoringPauseButton(
                    paused = paused,
                    contentDescription = stringResource(
                        if (paused) R.string.monitor_connections_resume else R.string.monitor_connections_pause,
                    ),
                    onClick = onTogglePaused,
                )
            }
        },
        controls = {
            val stateLabel = if (showClosed) closedLabel else activeLabel
            MonitoringStatusMenu(
                label = "$stateLabel · ${connectionSortLabel(sort, showClosed)}",
                expanded = showOptionsMenu,
                onExpandedChange = { showOptionsMenu = it },
            ) {
                MonitoringMenuGroupHeader(stringResource(R.string.monitor_connections_menu_state))
                listOf(false, true).forEach { closed ->
                    AsteriskDropdownMenuItem(
                        text = if (closed) closedLabel else activeLabel,
                        selected = closed == showClosed,
                        onClick = {
                            showOptionsMenu = false
                            onShowClosedChange(closed)
                        },
                    )
                }
                MonitoringMenuGroupHeader(stringResource(R.string.monitor_connections_menu_sort))
                ConnectionSort.entries
                    .filter { it != ConnectionSort.ClosedAt || showClosed }
                    .forEach { option ->
                        AsteriskDropdownMenuItem(
                            text = connectionSortLabel(option, showClosed),
                            selected = sort == option,
                            onClick = {
                                showOptionsMenu = false
                                onSortChange(option)
                            },
                        )
                    }
            }
        },
    )
}

@Composable
private fun ConnectionControls(
    tabs: List<ConnectionMonitorTab>,
    tab: ConnectionMonitorTab,
    onTabChange: (ConnectionMonitorTab) -> Unit,
) {
    Row(
        modifier = ContentWidthModifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { option ->
            AsteriskFilterChip(
                selected = tab == option,
                onClick = { onTabChange(option) },
                label = connectionMonitorTabLabel(option),
            )
        }
    }
}

@Composable
private fun ConnectionAppGroupCard(
    group: ConnectionAppGroup,
    expanded: Boolean,
    iconSizePx: Int,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val label = group.label.ifBlank { stringResource(R.string.monitor_connections_unknown_source) }
    val packageName = group.packageName
    val connectionCountDescription = pluralStringResource(
        R.plurals.monitor_connections_app_count,
        group.connectionCount,
        group.connectionCount,
    )
    Card(
        onClick = onToggle,
        modifier = ContentWidthModifier.then(modifier).padding(vertical = 4.dp),
        // One step above the connection cards so a group header reads as their parent.
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ConnectionAppIcon(
                packageName = packageName,
                label = label,
                iconSizePx = iconSizePx,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (packageName != null && packageName != label) {
                    Text(
                        text = packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = group.connectionCount.toString(),
                modifier = Modifier.clearAndSetSemantics { contentDescription = connectionCountDescription },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(6.dp))
            AsteriskExpansionIndicator(
                expanded = expanded,
                contentDescription = stringResource(R.string.monitor_connections_app_details),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ConnectionAppIcon(
    packageName: String?,
    label: String,
    iconSizePx: Int,
) {
    Box(
        modifier = Modifier
            .size(ConnectionIconSizeDp.dp)
            .clip(AsteriskShapeTokens.SmallContainer)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (packageName == null) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        } else {
            AsyncImage(
                model = ProxyAppIconRequest(packageName = packageName, sizePx = iconSizePx),
                contentDescription = label,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

@Composable
private fun ConnectionCard(
    connection: HurgeConnection,
    connectionRefreshMillis: Long,
    app: ConnectionAppIdentity?,
    first: Boolean,
    last: Boolean,
    iconSizePx: Int,
    selected: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    closeEnabled: Boolean,
    modifier: Modifier = Modifier,
    detectedClosedAt: Long? = null,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
) {
    val policyChain = connectionPolicyChain(connection, referenceLabels, unavailableLabel)
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    val colors = MaterialTheme.colorScheme
    val closed = detectedClosedAt != null
    val activeRate = !closed && (connection.totalRate() ?: 0L) > 0L
    MonitoringRecordCard(
        first = first,
        last = last,
        selected = selected,
        onClick = onOpen,
        modifier = ContentWidthModifier.then(modifier),
        dividerStart = if (app == null) 16.dp else (28 + ConnectionIconSizeDp).dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = if (closed) 16.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (app != null) {
                ConnectionAppIcon(
                    packageName = app.packageName,
                    label = app.label,
                    iconSizePx = iconSizePx,
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = connection.destinationAddress.ifBlank { stringResource(R.string.common_unknown) },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (closed) colors.onSurfaceVariant else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = listOfNotNull(
                            connection.inboundType.takeIf { it.isNotBlank() },
                            connection.network.uppercase().ifBlank { stringResource(R.string.common_unknown) },
                            formatDuration(connection.startedAtMillis, detectedClosedAt),
                        ).joinToString(" · "),
                        modifier = Modifier.padding(end = 8.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (geo != null) {
                        Text(
                            text = geo.label(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = policyChain.ifBlank { connection.rule },
                        modifier = Modifier.padding(end = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatConnectionTraffic(connection, activeRate),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (activeRate) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
            if (!closed) {
                IconButton(onClick = onClose, enabled = closeEnabled) {
                    Icon(Icons.Rounded.LinkOff, stringResource(R.string.monitor_connections_close_one), Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun ConnectionDetails(
    connection: HurgeConnection,
    connectionRefreshMillis: Long,
    policyChain: String,
    detectedClosedAt: Long?,
) {
    detectedClosedAt?.let { time ->
        MonitoringDetailRow(
            stringResource(R.string.monitor_connections_closed_time),
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time)),
        )
    }
    MonitoringDetailRow(stringResource(R.string.monitor_connections_source), connection.sourceAddress, address = true)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_inbound), connection.inboundType)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_target), connection.destinationAddress, address = true)
    val locale = LocalConfiguration.current.locales[0]
    val geo = remember(connection.id, connection.destinationIp, connection.destinationAddress, connectionRefreshMillis) {
        connection.destinationGeo()
    }
    geo?.let {
        MonitoringDetailRow(
            stringResource(R.string.monitor_connections_location),
            formatConnectionDetailLocation(it.countryCode, it.city, locale),
        )
    }
    MonitoringDetailRow(stringResource(R.string.monitor_connections_process), connection.process)
    MonitoringDetailRow(stringResource(R.string.monitor_connections_network), connection.network.uppercase())
    MonitoringDetailRow(
        stringResource(R.string.monitor_connections_rule),
        connection.rule,
    )
    MonitoringDetailRow(
        stringResource(R.string.monitor_connections_chain),
        policyChain,
    )
    MonitoringDetailRow(stringResource(R.string.monitor_connections_download), connection.downloadBytes.toReadableBytes())
    MonitoringDetailRow(stringResource(R.string.monitor_connections_upload), connection.uploadBytes.toReadableBytes())
}

// The core reports the final outbound first, followed by its enclosing groups.
private fun connectionPolicyChain(
    connection: HurgeConnection,
    referenceLabels: Map<String, String>,
    unavailableLabel: String,
): String = connection.chains.asReversed().joinToString(" → ") { chain ->
    visibleManagedReference(chain, referenceLabels, unavailableLabel)
}

@Composable
internal fun StatusCard(message: String, loading: Boolean = false, empty: Boolean = false) {
    val style = asteriskSurfaceStyle()
    Card(
        modifier = ContentWidthModifier,
        border = style.cardBorder,
        colors = CardDefaults.cardColors(
            containerColor = style.cardColor(false, MaterialTheme.colorScheme.surfaceContainerLow),
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (empty) {
                Icon(Icons.AutoMirrored.Rounded.AltRoute, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
            } else if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
            }
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun connectionMonitorTabLabel(tab: ConnectionMonitorTab): String = stringResource(
    when (tab) {
        ConnectionMonitorTab.All -> R.string.monitor_filter_all
        ConnectionMonitorTab.App -> R.string.monitor_filter_app
        ConnectionMonitorTab.Proxy -> R.string.monitor_filter_proxy
        ConnectionMonitorTab.Direct -> R.string.monitor_filter_direct
        ConnectionMonitorTab.Dns -> R.string.monitor_filter_dns
    },
)

@Composable
private fun connectionSortLabel(sort: ConnectionSort, showClosed: Boolean): String = stringResource(
    when (sort) {
        ConnectionSort.ClosedAt -> R.string.monitor_connections_closed_time
        ConnectionSort.Traffic -> if (showClosed) R.string.monitor_sort_total else R.string.monitor_sort_rate
        ConnectionSort.Download -> if (showClosed) R.string.monitor_connections_download else R.string.monitor_sort_download
        ConnectionSort.Upload -> if (showClosed) R.string.monitor_connections_upload else R.string.monitor_sort_upload
        ConnectionSort.StartedAt -> R.string.monitor_sort_started
        ConnectionSort.Target -> R.string.monitor_sort_target
    },
)

@Composable
internal fun formatConnectionTraffic(connection: HurgeConnection, showRate: Boolean): String {
    if (showRate) return formatMonitoringRatePair(connection.uploadBytesPerSecond, connection.downloadBytesPerSecond)
    val total = formatHomeCompactBytes(connection.totalBytes()) ?: return "—"
    return "${total.number} ${total.unit}"
}

private fun formatConnectionDetailLocation(
    countryCode: String,
    city: String?,
    locale: Locale,
): String {
    val countryName = Locale.forLanguageTag("und-$countryCode")
        .getDisplayCountry(locale)
        .takeIf { it.isNotBlank() && !it.equals(countryCode, ignoreCase = true) }
        ?: countryCode
    val place = city?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it, $countryName" } ?: countryName
    return "$place ${countryCodeToEmoji(countryCode)}"
}

private fun formatDuration(startedAtMillis: Long?, endedAtMillis: Long? = null): String {
    val start = startedAtMillis ?: return "—"
    val elapsed = ((endedAtMillis ?: System.currentTimeMillis()) - start).coerceAtLeast(0L)
    return DateUtils.formatElapsedTime(elapsed / 1_000L)
}

private val ContentWidthModifier = Modifier.widthIn(max = ConnectionMonitorContentMaxWidth).fillMaxWidth()

private fun Set<String>.toggleAppGroup(key: String): Set<String> =
    if (key in this) this - key else this + key
