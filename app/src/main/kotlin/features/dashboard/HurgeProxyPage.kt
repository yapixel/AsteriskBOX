// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.AppServices
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalIsWideScreen
import app.LocalNavigator
import app.LocalUpdateAppState
import app.R
import app.collectAppState
import app.currentManagedTagsByIdentity
import app.isManagedHurgeTag
import app.managedOutboundGroupLandingTag
import app.outboundSelectionTag
import app.managedOutboundGroupSelectorTag
import app.resolveRuntimeManagedTag
import app.modes.HurgeProxyGroupLayoutExpandable
import app.modes.HurgeProxyGroupLayoutTabs
import app.modes.HurgeProxyLayoutAuto
import app.modes.HurgeProxyLayoutDouble
import app.modes.HurgeProxyLayoutMultiple
import app.modes.HurgeProxyLayoutSingle
import app.modes.HurgeProxySortDefault
import app.modes.HurgeProxySortDelay
import app.modes.HurgeProxySortName
import app.navigation.Route
import app.selectableManagedOutbounds
import app.withSelectorSelection
import engine.honk.runtime.HonkProbeRequest
import engine.honk.runtime.HonkProbeTarget
import engine.network.APP_GLOBAL_SELECTOR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ui.components.AsteriskDropdownMenuItem
import ui.components.AsteriskExpansionIndicator
import ui.components.AsteriskExpressiveCard
import ui.components.AsteriskFilterChip
import ui.components.AsteriskModalBottomSheet
import ui.components.AsteriskScaffold
import ui.components.AsteriskSearchTopAppBar
import ui.components.AsteriskTopBarControls
import ui.components.localizedLabel
import ui.layout.pageContentPaddingWithCutout
import ui.layout.pageListPadding
import ui.theme.AsteriskMotion
import ui.theme.ExpressiveShapeRole
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import ui.icons.AsteriskIcons as Icons

private data class HurgeDelaySortSnapshot(
    val proxies: HurgeProxiesState,
    val baselines: Map<String, Long>,
    val failedNodes: Set<String>,
)

@Composable
fun HurgeProxyPage(
    padding: PaddingValues,
) {
    val isWideScreen = LocalIsWideScreen.current
    val appState by LocalAppStateStore.current.collectAppState()
    val updateAppState = LocalUpdateAppState.current
    val services = LocalAppServices.current
    val liveStatus by services.honkRuntime.status.collectAsState()
    val liveGroups by services.honkRuntime.groups.collectAsState()
    val liveNodeDelays by services.honkRuntime.nodeDelays.collectAsState()
    val coreRunning = liveStatus.coreRunning
    val scope = rememberCoroutineScope()
    val tipNotifier = services.tipNotifier
    val runtimeUnavailableMessage = stringResource(R.string.sing_box_proxies_runtime_unavailable)
    val selectFailedMessage = stringResource(R.string.sing_box_proxies_select_failed)
    val delayFailedMessage = stringResource(R.string.sing_box_proxies_delay_failed)
    var testingGroupNames by remember { mutableStateOf<Set<String>>(emptySet()) }
    var testingNodeNames by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(services.honkRuntime, appState.proxyRunning, coreRunning) {
        if (appState.proxyRunning && coreRunning) {
            services.honkRuntime.refreshGroups()
            services.honkRuntime.refreshNodes()
        }
    }
    val runtimeProxies = remember(appState, liveGroups, liveNodeDelays, coreRunning) {
        if (coreRunning) buildHurgeProxiesState(appState, liveGroups, liveNodeDelays) else HurgeProxiesState()
    }
    val runtimeHasProxySnapshot = runtimeProxies.groups.isNotEmpty()
    val contentState = resolveHurgeProxyContentState(
        serviceRunning = appState.proxyRunning,
        hasProxyGroups = runtimeHasProxySnapshot,
        refreshing = appState.proxyRunning && !coreRunning,
    )
    val offlineProxies = remember(
        appState.outboundGroups,
        appState.outbounds,
        appState.endpoints,
        appState.selectors,
        appState.selectorSelections,
    ) {
        buildOfflineHurgeProxiesState(appState)
    }
    val offlineAvailable = contentState == HurgeProxyContentState.ServiceStopped &&
        offlineProxies.groups.isNotEmpty()
    val proxies = if (contentState == HurgeProxyContentState.ServiceStopped) {
        offlineProxies
    } else {
        runtimeProxies
    }
    val globalGroupName = stringResource(R.string.routing_global)
    val unavailableLabel = stringResource(R.string.common_unavailable)
    val outboundChoices = remember(
        appState.outboundGroups,
        appState.outbounds,
        appState.endpoints,
        appState.selectors,
    ) {
        selectableManagedOutbounds(appState)
    }
    val landingTagsByMember = remember(appState.outbounds) {
        appState.outbounds.associate { it.tag to managedOutboundGroupLandingTag(it.id) }
    }
    val runtimeTags = remember(proxies.groups) {
        proxies.groups.flatMap { group -> listOf(group.name) + group.all }.distinct()
    }
    val tagsByIdentity = remember(
        appState.outboundGroups,
        appState.outbounds,
        appState.endpoints,
        appState.selectors,
    ) {
        appState.currentManagedTagsByIdentity()
    }
    val editors = remember(appState.outbounds, appState.endpoints, appState.selectors, appState.outboundGroups) {
        buildMap<String, Route> {
            appState.outbounds.forEach { put(it.tag, Route.OutboundEdit(it.id, it.groupId, it.type)) }
            appState.endpoints.forEach { put(it.tag, Route.EndpointEdit(it.id)) }
            appState.selectors.forEach { put(it.tag, Route.SelectorEdit(it.id)) }
            appState.outboundGroups.forEach {
                put(managedOutboundGroupSelectorTag(it.id, it.name), Route.OutboundGroupEdit(it.id))
            }
        }
    }
    fun editRoute(tag: String): Route? {
        return editors[tag] ?: editors[resolveRuntimeManagedTag(appState.outboundSelectionTag(tag), tagsByIdentity)]
    }
    val choicesWithLanding = remember(outboundChoices, landingTagsByMember, runtimeTags, tagsByIdentity, appState.outbounds) {
        val choicesByTag = outboundChoices.associateBy { it.tag }
        outboundChoices + outboundChoices.mapNotNull { choice ->
            landingTagsByMember[choice.tag]?.let { choice.copy(tag = it) }
        } + runtimeTags.mapNotNull { tag ->
            val rawSource = appState.outboundSelectionTag(tag)
            val source = if (rawSource in choicesByTag) {
                rawSource
            } else {
                resolveRuntimeManagedTag(rawSource, tagsByIdentity)
            }
            if (source == tag || landingTagsByMember[source] == tag) null
            else choicesByTag[source]?.copy(tag = tag)
        }
    }
    val outboundProtocolTypes = remember(
        appState.outboundGroups, appState.outbounds, appState.endpoints, appState.selectors, runtimeTags, tagsByIdentity,
    ) {
        val types = appState.outbounds.associate { it.tag to it.type } +
            appState.endpoints.associate { it.tag to it.type } +
            appState.selectors.associate { it.tag to it.type }
        val landings = appState.outboundGroups.associate { it.id to it.landing }
        buildMap {
            putAll(types)
            appState.outbounds.forEach { outbound ->
                types[landings[outbound.groupId]]?.let { type -> put(managedOutboundGroupLandingTag(outbound.id), type) }
            }
            runtimeTags.forEach { tag ->
                val rawSource = appState.outboundSelectionTag(tag)
                val source = if (rawSource in types) rawSource else resolveRuntimeManagedTag(rawSource, tagsByIdentity)
                if (tag != source && landingTagsByMember[source] != tag) {
                    (this[source] ?: types[source])?.let { put(tag, it) }
                }
            }
        }
    }
    val outboundDisplayNames = choicesWithLanding.associate { choice ->
        choice.tag to choice.localizedLabel()
    }
    val outboundDisplayNamesWithoutGroup = choicesWithLanding.associate { choice ->
        choice.tag to choice.localizedLabel(includeGroupName = false)
    }
    val currentManagedGroupNames = remember(appState.outboundGroups) {
        appState.outboundGroups.associate { group ->
            managedOutboundGroupSelectorTag(group.id, group.name) to group.name
        }
    }
    val managedGroupNames = buildMap {
        putAll(currentManagedGroupNames)
        proxies.groups.forEach { group ->
            if (group.name !in this) {
                val resolved = resolveRuntimeManagedTag(group.name, tagsByIdentity)
                currentManagedGroupNames[resolved]?.let { name -> put(group.name, name) }
            }
        }
    }
    fun groupNodeDisplayNames(group: HurgeProxyGroup?) = if (
        group != null && group.name in managedGroupNames
    ) {
        outboundDisplayNamesWithoutGroup
    } else {
        outboundDisplayNames
    }
    val visibleProxies = remember(
        proxies,
        managedGroupNames,
        globalGroupName,
        outboundDisplayNames,
        unavailableLabel,
    ) {
        val prioritized = prioritizeGlobalHurgeProxyGroup(proxies)
        prioritized.copy(
            groups = prioritized.groups.map { group ->
                group.copy(
                    displayName = managedGroupNames[group.name]
                        ?: globalGroupName.takeIf { group.name == APP_GLOBAL_SELECTOR }
                        ?: outboundDisplayNames[group.name]
                        ?: group.name.visibleRuntimeName(unavailableLabel),
                )
            },
        )
    }
    val runtimeAvailable = contentState == HurgeProxyContentState.Ready
    val groupNames = visibleProxies.groups.map(HurgeProxyGroup::name)
    var selectedGroupName by rememberSaveable { mutableStateOf(groupNames.firstOrNull().orEmpty()) }
    val resolvedSelectedGroupName = selectedGroupName.takeIf { groupName -> groupName in groupNames }
        ?: groupNames.firstOrNull().orEmpty()
    val delaySortEnabled = appState.hurgeProxySort == HurgeProxySortDelay
    val refreshDelaySort = delaySortEnabled && (testingGroupNames.isNotEmpty() || testingNodeNames.isNotEmpty())
    val latestDelaySort = rememberUpdatedState(
        HurgeDelaySortSnapshot(visibleProxies, emptyMap(), emptySet()),
    )
    var delaySortSnapshot by remember { mutableStateOf<HurgeDelaySortSnapshot?>(null) }
    LaunchedEffect(refreshDelaySort) {
        if (!refreshDelaySort) {
            delaySortSnapshot = null
            return@LaunchedEffect
        }
        delaySortSnapshot = latestDelaySort.value
        while (true) {
            delay(3_000L.milliseconds)
            delaySortSnapshot = latestDelaySort.value
        }
    }
    val sortSnapshot = if (refreshDelaySort) delaySortSnapshot ?: latestDelaySort.value else latestDelaySort.value
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val selectedGroup = visibleProxies.groups.firstOrNull { group -> group.name == resolvedSelectedGroupName }
    val groupLayout = if (appState.hurgeProxyGroupLayout == HurgeProxyGroupLayoutExpandable) {
        HurgeProxyGroupLayoutExpandable
    } else {
        HurgeProxyGroupLayoutTabs
    }
    val proxyLayout = resolveHurgeProxyLayout(appState.hurgeProxyLayout, isWideScreen)
    var pendingSelections by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val selectionRequests = remember { mutableMapOf<String, Any>() }
    var locateRequestTrigger by remember { mutableIntStateOf(0) }
    var expandedGroupNames by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }
    val keyword = searchQuery.trim()
    var searchCollapsedGroupNames by remember(keyword) { mutableStateOf<Set<String>>(emptySet()) }
    val resolvedSelectedGroupIndex = groupNames.indexOf(resolvedSelectedGroupName).coerceAtLeast(0)
    val groupPagerState = key(groupNames, groupLayout) {
        rememberPagerState(
            initialPage = resolvedSelectedGroupIndex,
            pageCount = { groupNames.size.coerceAtLeast(1) },
        )
    }
    val pagerMotion = AsteriskMotion.spatial<Float>()
    val contentEffectsMotion = AsteriskMotion.effects<Float>()

    LaunchedEffect(groupNames) {
        pendingSelections = pendingSelections.filterKeys { groupName -> groupName in groupNames }
        expandedGroupNames = expandedGroupNames.filter { groupName -> groupName in groupNames }.toSet()
        if (selectedGroupName !in groupNames) {
            selectedGroupName = groupNames.firstOrNull().orEmpty()
        }
        val lastIndex = groupNames.lastIndex
        if (groupLayout == HurgeProxyGroupLayoutTabs && lastIndex >= 0 && groupPagerState.currentPage > lastIndex) {
            groupPagerState.scrollToPage(lastIndex)
        }
    }

    LaunchedEffect(resolvedSelectedGroupName, groupNames, groupLayout) {
        if (groupLayout != HurgeProxyGroupLayoutTabs) return@LaunchedEffect
        val selectedIndex = groupNames.indexOf(resolvedSelectedGroupName)
        if (
            selectedIndex >= 0 &&
            !groupPagerState.isScrollInProgress &&
            groupPagerState.currentPage != selectedIndex
        ) {
            groupPagerState.animateScrollToPage(
                page = selectedIndex,
                animationSpec = pagerMotion,
            )
        }
    }

    LaunchedEffect(groupPagerState, groupNames) {
        if (groupLayout != HurgeProxyGroupLayoutTabs) return@LaunchedEffect
        snapshotFlow { groupPagerState.targetPage }
            .collect { page ->
                groupNames.getOrNull(page)?.let { groupName ->
                    if (selectedGroupName != groupName) {
                        selectedGroupName = groupName
                    }
                }
            }
    }

    fun requireRuntime(): Boolean {
        if (!runtimeAvailable) {
            scope.launch { tipNotifier.show(runtimeUnavailableMessage) }
            return false
        }
        return true
    }

    fun selectProxy(group: HurgeProxyGroup, node: HurgeProxyNode) {
        if (!isHurgeProxyGroupSelectable(group)) return
        if (!runtimeAvailable) {
            if (offlineAvailable && isHurgeProxySelectionPersistent(group)) {
                if (group.now == node.name) return
                updateAppState { state ->
                    state.withSelectorSelection(group.name, node.name)
                }
            } else {
                requireRuntime()
            }
            return
        }
        val pendingProxyName = pendingSelections[group.name]
        if (pendingProxyName == node.name || (pendingProxyName == null && group.now == node.name)) return
        pendingSelections = pendingSelections + (group.name to node.name)
        val request = Any()
        selectionRequests[group.name] = request
        val groupId = group.id.ifBlank { group.name }
        val runtimeNodeId = node.runtimeId.ifBlank { node.name }
        services.appScope.launch(Dispatchers.Main.immediate) {
            services.honkRuntime.selectGroupNode(groupId = groupId, node = runtimeNodeId)
                .onSuccess {
                    if (selectionRequests[group.name] === request) {
                        pendingSelections = pendingSelections - group.name
                        selectionRequests.remove(group.name)
                    }
                    if (isHurgeProxySelectionPersistent(group)) {
                        updateAppState { state ->
                            state.withSelectorSelection(group.name, node.name)
                        }
                    }
                }
                .onFailure { error ->
                    if (selectionRequests[group.name] === request) {
                        pendingSelections = pendingSelections - group.name
                        selectionRequests.remove(group.name)
                    }
                    tipNotifier.showError(error, selectFailedMessage)
                }
        }
    }

    fun testGroup(group: HurgeProxyGroup) {
        if (!requireRuntime() || testingGroupNames.isNotEmpty()) return
        val groupName = group.name
        val groupId = group.id.ifBlank { group.name }
        testingGroupNames = testingGroupNames + groupName
        val timeoutMs = appState.connectionTestTimeoutMillis.toLong()
        services.appScope.launch(Dispatchers.Main.immediate) {
            try {
                services.honkRuntime.probeDelay(
                    HonkProbeRequest(
                        target = HonkProbeTarget.group(groupId),
                        timeoutMs = timeoutMs,
                    ),
                )
                    .onSuccess { services.honkRuntime.refreshGroups() }
                    .onFailure { error -> tipNotifier.showError(error, delayFailedMessage) }
            } finally {
                testingGroupNames = testingGroupNames - groupName
            }
        }
    }

    fun testProxy(node: HurgeProxyNode) {
        if (!requireRuntime() || node.name in testingNodeNames) return
        val proxyName = node.name
        val runtimeNodeId = node.runtimeId.ifBlank { node.name }
        testingNodeNames = testingNodeNames + proxyName
        val timeoutMs = appState.connectionTestTimeoutMillis.toLong()
        services.appScope.launch(Dispatchers.Main.immediate) {
            try {
                services.honkRuntime.probeDelay(
                    HonkProbeRequest(
                        target = HonkProbeTarget.node(runtimeNodeId),
                        timeoutMs = timeoutMs,
                    ),
                )
                    .onSuccess { services.honkRuntime.refreshGroups() }
                    .onFailure { error -> tipNotifier.showError(error, delayFailedMessage) }
            } finally {
                testingNodeNames = testingNodeNames - proxyName
            }
        }
    }

    AsteriskScaffold(
        topBar = {
            Column {
                AsteriskSearchTopAppBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = stringResource(R.string.sing_box_proxies_search),
                    searchAvailable = contentState != HurgeProxyContentState.ServiceStopped || offlineAvailable,
                    title = { Text(stringResource(R.string.sing_box_proxies_title)) },
                    actions = {
                        AnimatedVisibility(
                            visible = contentState != HurgeProxyContentState.ServiceStopped || offlineAvailable,
                            enter = AsteriskMotion.fadeEnter(contentEffectsMotion),
                            exit = AsteriskMotion.fadeExit(contentEffectsMotion),
                        ) {
                            HurgeProxyOptionsMenu(
                                groupLayout = groupLayout,
                                layout = appState.hurgeProxyLayout,
                                sort = resolveHurgeProxySort(appState.hurgeProxySort),
                                onGroupLayoutChange = { layout ->
                                    updateAppState { state -> state.copy(hurgeProxyGroupLayout = layout) }
                                },
                                onLayoutChange = { layout ->
                                    updateAppState { state ->
                                        state.copy(hurgeProxyLayout = layout)
                                    }
                                },
                                onSortChange = { sort ->
                                    updateAppState { state ->
                                        state.copy(hurgeProxySort = sort)
                                    }
                                },
                            )
                        }
                    },
                )
                AnimatedVisibility(
                    visible = groupLayout == HurgeProxyGroupLayoutTabs &&
                        (contentState != HurgeProxyContentState.ServiceStopped || offlineAvailable) &&
                        visibleProxies.groups.size > 1,
                    enter = AsteriskMotion.contentEnter(),
                    exit = AsteriskMotion.contentExit(),
                ) {
                    AsteriskTopBarControls(alignEndToAppBarActions = true) {
                        if (visibleProxies.groups.size > 1) {
                            ProxyGroupTabs(
                                groups = visibleProxies.groups,
                                selectedGroupName = resolvedSelectedGroupName,
                                editRoute = ::editRoute,
                                onSelectedGroupNameChange = { selectedGroupName = it },
                                onReselectCurrentGroup = { locateRequestTrigger++ },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        val contentPadding = pageContentPaddingWithCutout(
            innerPadding = innerPadding,
            outerPadding = padding,
            isWideScreen = isWideScreen,
        )
        val expandable = groupLayout == HurgeProxyGroupLayoutExpandable && visibleProxies.groups.isNotEmpty()
        val listPadding = pageListPadding(contentPadding, bottomExtra = if (expandable) 12.dp else 104.dp)

        AnimatedContent(
            targetState = contentState == HurgeProxyContentState.ServiceStopped && !offlineAvailable,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = AsteriskMotion.fadeThrough(contentEffectsMotion),
            label = "proxy-service-availability",
        ) { serviceStopped ->
            if (serviceStopped) {
                HurgeProxyServiceStoppedState(
                    modifier = Modifier.padding(contentPadding),
                )
            } else {
                BoxWithConstraints {
                    val direction = LocalLayoutDirection.current
                    val gridWidth = maxWidth - listPadding.calculateLeftPadding(direction) - listPadding.calculateRightPadding(direction)
                    val preferredColumns = resolveHurgeProxyColumns(proxyLayout)
                    val columns = if (appState.hurgeProxyLayout == HurgeProxyLayoutAuto) {
                        val minWidth = 150.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                        ((gridWidth + HurgeProxyNodeGridSpacing) / (minWidth + HurgeProxyNodeGridSpacing))
                            .toInt().coerceIn(1, preferredColumns)
                    } else {
                        preferredColumns
                    }
                    if (expandable) {
                        val sections = remember(
                            sortSnapshot,
                            keyword,
                            appState.hurgeProxySort,
                            managedGroupNames,
                            outboundDisplayNames,
                            outboundDisplayNamesWithoutGroup,
                        ) {
                            reduceHurgeProxyGroupSections(
                                proxies = sortSnapshot.proxies,
                                query = keyword,
                                sort = appState.hurgeProxySort,
                                displayNamesForGroup = ::groupNodeDisplayNames,
                                protocolTypes = outboundProtocolTypes,
                                testingBaselines = sortSnapshot.baselines,
                                failedNodes = sortSnapshot.failedNodes,
                            )
                        }
                        fun isExpanded(group: HurgeProxyGroup) = if (keyword.isNotEmpty()) {
                            group.name !in searchCollapsedGroupNames
                        } else {
                            group.name in expandedGroupNames
                        }
                        val gridState = rememberLazyGridState()
                        var previousKeyword by remember { mutableStateOf(keyword) }
                        LaunchedEffect(keyword) {
                            if (previousKeyword != keyword) {
                                previousKeyword = keyword
                                gridState.scrollToItem(0)
                            }
                        }
                        var handledLocateRequest by remember { mutableIntStateOf(locateRequestTrigger) }
                        LaunchedEffect(locateRequestTrigger) {
                            if (handledLocateRequest == locateRequestTrigger) return@LaunchedEffect
                            handledLocateRequest = locateRequestTrigger
                            var itemIndex = 0
                            for ((group, nodes) in sections) {
                                if (group.name == selectedGroupName) {
                                    val currentName = pendingSelections[group.name] ?: group.now
                                    val nodeIndex = nodes.indexOf(currentName)
                                    if (nodeIndex >= 0) {
                                        gridState.animateScrollToItem(itemIndex + 1 + (nodeIndex / columns) * columns)
                                    }
                                    break
                                }
                                itemIndex += 1 + if (isExpanded(group)) nodes.size.coerceAtLeast(1) else 0
                            }
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = listPadding,
                            verticalArrangement = Arrangement.spacedBy(HurgeProxyNodeGridSpacing),
                            horizontalArrangement = Arrangement.spacedBy(HurgeProxyNodeGridSpacing),
                        ) {
                            if (sections.isEmpty()) {
                                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                    HurgeProxyEmptyCard()
                                }
                            }
                            sections.forEach { (sampledGroup, nodes) ->
                                val group = visibleProxies.groups.firstOrNull { it.name == sampledGroup.name } ?: sampledGroup
                                val expanded = isExpanded(group)
                                val currentName = pendingSelections[group.name] ?: group.now
                                val displayNames = groupNodeDisplayNames(group)
                                item(
                                    key = "group:${group.name}",
                                    contentType = "group",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    HurgeProxyGroupCard(
                                        group = group,
                                        editor = editRoute(group.name),
                                        currentDisplayName = displayNames[currentName]
                                            ?: currentName.visibleRuntimeName(unavailableLabel),
                                        expanded = expanded,
                                        testing = group.name in testingGroupNames,
                                        testingCompleted = 0,
                                        testingTotal = 0,
                                        delayTestEnabled = runtimeAvailable && testingGroupNames.isEmpty(),
                                        canLocate = currentName in nodes,
                                        onToggle = {
                                            selectedGroupName = group.name
                                            if (keyword.isNotEmpty()) {
                                                searchCollapsedGroupNames = if (expanded) searchCollapsedGroupNames + group.name
                                                    else searchCollapsedGroupNames - group.name
                                            } else {
                                                expandedGroupNames = if (expanded) expandedGroupNames - group.name
                                                    else expandedGroupNames + group.name
                                            }
                                        },
                                        onLocate = {
                                            selectedGroupName = group.name
                                            expandedGroupNames = expandedGroupNames + group.name
                                            searchCollapsedGroupNames = searchCollapsedGroupNames - group.name
                                            locateRequestTrigger++
                                        },
                                        onDelayTest = { testGroup(group) },
                                        modifier = Modifier.animateItem(
                                            fadeInSpec = AsteriskMotion.contentFade(),
                                            placementSpec = AsteriskMotion.contentPlacement(),
                                            fadeOutSpec = AsteriskMotion.fastEffects(),
                                        ),
                                    )
                                }
                                if (expanded) {
                                    if (nodes.isEmpty()) {
                                        item(key = "empty:${group.name}", span = { GridItemSpan(maxLineSpan) }) {
                                            HurgeProxyEmptyCard(
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = AsteriskMotion.contentFade(),
                                                    placementSpec = AsteriskMotion.contentPlacement(),
                                                    fadeOutSpec = AsteriskMotion.fastEffects(),
                                                ),
                                            )
                                        }
                                    }
                                    itemsIndexed(
                                        items = nodes,
                                        key = { index, name -> hurgeProxyNodeGridItemKey(name, index, delaySortEnabled, group.name) },
                                        contentType = { _, _ -> "node" },
                                    ) { _, nodeName ->
                                        val node = proxies.node(nodeName)
                                        val selectionBehavior = resolveHurgeProxySelectionBehavior(
                                            group = group,
                                            runtimeAvailable = runtimeAvailable,
                                            offlineSelectionAvailable = offlineAvailable,
                                        )
                                        val onSelect: (() -> Unit)? = if (selectionBehavior.canSelect) {
                                            { selectProxy(group, node) }
                                        } else {
                                            null
                                        }
                                        HurgeProxyNodeCard(
                                            node = node,
                                            displayName = displayNames[node.name]
                                                ?: node.name.visibleRuntimeName(unavailableLabel),
                                            protocolType = outboundProtocolTypes[node.name] ?: node.type,
                                            selected = isHurgeProxyNodeCurrent(group, node.name, pendingSelections),
                                            selectionEnabled = selectionBehavior.cardEnabled,
                                            delayTestEnabled = runtimeAvailable,
                                            compact = columns > 1,
                                            delayStatus = resolveHurgeProxyDelayStatus(
                                                nodeName = node.name,
                                                delay = node.delay,
                                                delayUpdatedAtEpochSeconds = node.delayUpdatedAtEpochSeconds,
                                                testingBaselines = sortSnapshot.baselines,
                                                failedNodes = sortSnapshot.failedNodes,
                                            ),
                                            testing = node.name in testingNodeNames,
                                            onSelect = onSelect,
                                            onDelayTest = { testProxy(node) },
                                            modifier = Modifier.animateItem(
                                                fadeInSpec = AsteriskMotion.contentFade(),
                                                placementSpec = AsteriskMotion.contentPlacement(),
                                                fadeOutSpec = AsteriskMotion.fastEffects(),
                                            ).fillMaxWidth().proxyEditor(editRoute(node.name)),
                                        )
                                    }
                                }
                            }
                        }
                    } else HorizontalPager(
                        state = groupPagerState,
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.Top,
                    ) { page ->
                        val group = visibleProxies.groups.getOrNull(page)
                        val sortGroup = sortSnapshot.proxies.groups.firstOrNull { it.name == group?.name }
                        val pageDisplayNames = groupNodeDisplayNames(group)
                        val pageNodes = remember(
                            sortGroup,
                            sortSnapshot,
                            searchQuery,
                            appState.hurgeProxySort,
                            pageDisplayNames,
                        ) {
                            reduceHurgeProxyNodeNames(
                                group = sortGroup,
                                proxies = sortSnapshot.proxies,
                                query = searchQuery,
                                sort = resolveHurgeProxySort(appState.hurgeProxySort),
                                displayNames = pageDisplayNames,
                                testingBaselines = sortSnapshot.baselines,
                                failedNodes = sortSnapshot.failedNodes,
                                protocolTypes = outboundProtocolTypes,
                            )
                        }
                        val selectedNodeName = (pendingSelections[group?.name] ?: group?.now).orEmpty().takeIf(String::isNotBlank)
                        val pageGridState = rememberLazyGridState()
                        val isCurrentPage = groupPagerState.currentPage == page
                        var handledLocateRequest by remember { mutableIntStateOf(locateRequestTrigger) }

                        LaunchedEffect(locateRequestTrigger) {
                            if (handledLocateRequest == locateRequestTrigger) return@LaunchedEffect
                            handledLocateRequest = locateRequestTrigger
                            if (!isCurrentPage) return@LaunchedEffect
                            if (group == null || pageNodes.isEmpty() || selectedNodeName == null) return@LaunchedEffect
                            val selectedIndex = pageNodes.indexOf(selectedNodeName)
                            if (selectedIndex < 0) return@LaunchedEffect
                            val targetItemIndex = (selectedIndex / columns) * columns
                            val firstVisible = pageGridState.firstVisibleItemIndex
                            val distance = kotlin.math.abs(firstVisible - targetItemIndex)
                            if (distance > 12) {
                                val preIndex = if (targetItemIndex > firstVisible) {
                                    (targetItemIndex - columns).coerceAtLeast(0)
                                } else {
                                    (targetItemIndex + columns).coerceAtMost(pageNodes.lastIndex)
                                }
                                pageGridState.scrollToItem(preIndex)
                            }
                            pageGridState.animateScrollToItem(targetItemIndex)
                        }

                        Box(Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(columns),
                                state = pageGridState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = listPadding,
                                verticalArrangement = Arrangement.spacedBy(HurgeProxyNodeGridSpacing),
                                horizontalArrangement = Arrangement.spacedBy(HurgeProxyNodeGridSpacing),
                            ) {
                                if (group == null) {
                                    item(
                                        key = "empty",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        if (contentState == HurgeProxyContentState.Loading) {
                                            HurgeProxyLoadingCard()
                                        } else {
                                            HurgeProxyEmptyCard()
                                        }
                                    }
                                } else if (pageNodes.isEmpty()) {
                                    item(
                                        key = "group_empty:${group.name}",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        HurgeProxyEmptyCard()
                                    }
                                } else {
                                    itemsIndexed(
                                        items = pageNodes,
                                        key = { index, name -> hurgeProxyNodeGridItemKey(name, index, delaySortEnabled, group.name) },
                                    ) { _, nodeName ->
                                        val node = proxies.node(nodeName)
                                        val selectionBehavior =
                                            resolveHurgeProxySelectionBehavior(
                                                group = group,
                                                runtimeAvailable = runtimeAvailable,
                                                offlineSelectionAvailable = offlineAvailable,
                                            )
                                        val onSelect: (() -> Unit)? =
                                            if (selectionBehavior.canSelect) {
                                                { selectProxy(group, node) }
                                            } else {
                                                null
                                            }
                                        HurgeProxyNodeCard(
                                            modifier = Modifier
                                                .animateItem()
                                                .fillMaxWidth()
                                                .proxyEditor(editRoute(node.name)),
                                            node = node,
                                            displayName = pageDisplayNames[node.name]
                                                ?: node.name.visibleRuntimeName(unavailableLabel),
                                            protocolType = outboundProtocolTypes[node.name] ?: node.type,
                                            selected = isHurgeProxyNodeCurrent(
                                                group = group,
                                                nodeName = node.name,
                                                pendingSelections = pendingSelections,
                                            ),
                                            selectionEnabled = selectionBehavior.cardEnabled,
                                            delayTestEnabled = runtimeAvailable,
                                            compact = columns > 1,
                                            delayStatus = resolveHurgeProxyDelayStatus(
                                                nodeName = node.name,
                                                delay = node.delay,
                                                delayUpdatedAtEpochSeconds =
                                                    node.delayUpdatedAtEpochSeconds,
                                                testingBaselines = sortSnapshot.baselines,
                                                failedNodes = sortSnapshot.failedNodes,
                                            ),
                                            testing = node.name in testingNodeNames,
                                            onSelect = onSelect,
                                            onDelayTest = { testProxy(node) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    selectedGroup?.takeIf { !expandable }?.let { group ->
                        ProxyFloatingActions(
                            runtimeAvailable = runtimeAvailable && testingGroupNames.isEmpty(),
                            testing = group.name in testingGroupNames,
                            testingCompleted = 0,
                            testingTotal = 0,
                            canLocate = (pendingSelections[group.name] ?: group.now).isNotBlank(),
                            onLocate = { locateRequestTrigger++ },
                            onDelayTest = { testGroup(group) },
                            bottomPadding = contentPadding.calculateBottomPadding(),
                            modifier = Modifier.align(Alignment.BottomEnd),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.proxyEditor(
    route: Route?,
    requireUnconsumed: Boolean = false,
    beforeEdit: () -> Unit = {},
): Modifier {
    if (route == null) return this
    val navigator = LocalNavigator.current
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.common_edit)
    val edit = {
        beforeEdit()
        navigator.push(route)
    }
    return semantics {
        onLongClick(label) {
            edit()
            true
        }
    }.pointerInput(route) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = requireUnconsumed)
            awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            edit()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

@Composable
private fun HurgeProxyGroupCard(
    group: HurgeProxyGroup,
    editor: Route?,
    currentDisplayName: String,
    expanded: Boolean,
    testing: Boolean,
    testingCompleted: Int,
    testingTotal: Int,
    delayTestEnabled: Boolean,
    canLocate: Boolean,
    onToggle: () -> Unit,
    onLocate: () -> Unit,
    onDelayTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expansionState = stringResource(
        if (expanded) R.string.sing_box_proxies_group_expanded else R.string.sing_box_proxies_group_collapsed,
    )
    AsteriskExpressiveCard(
        expanded = expanded,
        selected = expanded,
        onClick = onToggle,
        modifier = modifier.fillMaxWidth().semantics {
            role = Role.Button
            stateDescription = expansionState
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .proxyEditor(editor, requireUnconsumed = true)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (testing && testingTotal > 0) {
                        stringResource(
                            R.string.sing_box_proxies_delay_testing_progress,
                            testingCompleted.coerceAtMost(testingTotal),
                            testingTotal,
                        )
                    } else {
                        "${group.type.displayHurgeProtocolName()} · ${group.all.size}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (currentDisplayName.isNotBlank()) {
                    Text(
                        text = currentDisplayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onLocate,
                    enabled = canLocate,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.Rounded.MyLocation, stringResource(R.string.sing_box_proxies_locate_selected))
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = onDelayTest, enabled = delayTestEnabled) {
                            Icon(Icons.Rounded.Speed, stringResource(R.string.sing_box_proxies_group_test))
                        }
                    }
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    AsteriskExpansionIndicator(expanded = expanded)
                }
            }
        }
    }
}

@Composable
private fun HurgeProxyServiceStoppedState(
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = ui.theme.AsteriskShapeTokens.Pill,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.sing_box_proxies_service_stopped_title),
            modifier = Modifier.padding(top = 20.dp),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.sing_box_proxies_service_stopped_summary),
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ProxyGroupTabs(
    groups: List<HurgeProxyGroup>,
    selectedGroupName: String,
    editRoute: (String) -> Route?,
    onSelectedGroupNameChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onReselectCurrentGroup: () -> Unit = {},
) {
    if (groups.isEmpty()) return
    val tabScrollState = rememberScrollState()
    var availableWidthPx by remember { mutableIntStateOf(0) }
    var contentWidthPx by remember { mutableIntStateOf(0) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var tabBounds by remember { mutableStateOf<Map<String, ProxyGroupTabBounds>>(emptyMap()) }
    var showGroupPicker by remember { mutableStateOf(false) }
    // Compare with the full row, so reserving button space cannot keep it visible
    // after the groups fit again (for example, after rotating or filtering).
    val hasOverflow = availableWidthPx in 1..<contentWidthPx
    val selectedBounds = tabBounds[selectedGroupName]

    LaunchedEffect(hasOverflow) {
        if (!hasOverflow) showGroupPicker = false
    }

    fun selectGroup(group: HurgeProxyGroup) {
        showGroupPicker = false
        if (group.name == selectedGroupName) {
            onReselectCurrentGroup()
        } else {
            onSelectedGroupNameChange(group.name)
        }
    }

    LaunchedEffect(selectedGroupName, selectedBounds, viewportWidthPx, tabScrollState.maxValue) {
        if (selectedBounds == null || viewportWidthPx <= 0) return@LaunchedEffect
        val targetScroll = resolveProxyTabScrollTarget(
            visibleStart = tabScrollState.value,
            viewportWidth = viewportWidthPx,
            tabStart = selectedBounds.leftPx,
            tabEnd = selectedBounds.leftPx + selectedBounds.widthPx,
            maxScroll = tabScrollState.maxValue,
        )
        if (targetScroll != tabScrollState.value) {
            tabScrollState.animateScrollTo(targetScroll)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { size -> availableWidthPx = size.width },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .onSizeChanged { size -> viewportWidthPx = size.width }
                .horizontalScroll(tabScrollState),
        ) {
            Row(
                modifier = Modifier.onSizeChanged { size -> contentWidthPx = size.width },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                groups.forEach { group ->
                    AsteriskFilterChip(
                        selected = group.name == selectedGroupName,
                        onClick = { selectGroup(group) },
                        label = group.displayName,
                        modifier = Modifier
                            .proxyEditor(editRoute(group.name))
                            .semantics { selected = group.name == selectedGroupName }
                            .onGloballyPositioned { coordinates ->
                                val bounds = ProxyGroupTabBounds(
                                    leftPx = coordinates.positionInParent().x.roundToInt(),
                                    widthPx = coordinates.size.width,
                                )
                                if (tabBounds[group.name] != bounds) {
                                    tabBounds = tabBounds + (group.name to bounds)
                                }
                            },
                    )
                }
            }
        }
        if (hasOverflow) {
            IconButton(
                onClick = { showGroupPicker = true },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(R.string.sing_box_proxies_expand_groups),
                )
            }
        }
    }

    AsteriskModalBottomSheet(
        show = showGroupPicker && hasOverflow,
        onDismissRequest = { showGroupPicker = false },
        title = stringResource(R.string.sing_box_proxies_groups),
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            groups.forEach { group ->
                AsteriskFilterChip(
                    selected = group.name == selectedGroupName,
                    onClick = { selectGroup(group) },
                    label = group.displayName,
                    modifier = Modifier
                        .proxyEditor(editRoute(group.name)) { showGroupPicker = false }
                        .semantics { selected = group.name == selectedGroupName },
                )
            }
        }
    }
}

internal fun resolveProxyTabScrollTarget(
    visibleStart: Int,
    viewportWidth: Int,
    tabStart: Int,
    tabEnd: Int,
    maxScroll: Int,
): Int {
    val visibleEnd = visibleStart + viewportWidth
    return when {
        tabStart < visibleStart -> tabStart
        tabEnd > visibleEnd -> tabEnd - viewportWidth
        else -> visibleStart
    }.coerceIn(0, maxScroll)
}

private data class ProxyGroupTabBounds(
    val leftPx: Int,
    val widthPx: Int,
)

@Composable
private fun HurgeProxyOptionsMenu(
    groupLayout: Int,
    layout: Int,
    sort: Int,
    onGroupLayoutChange: (Int) -> Unit,
    onLayoutChange: (Int) -> Unit,
    onSortChange: (Int) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var level by rememberSaveable { mutableStateOf(ProxyOptionsLevel.Main) }
    val dismissMenu = {
        expanded = false
        level = ProxyOptionsLevel.Main
    }
    val layoutLabel = stringResource(
        when (layout) {
            HurgeProxyLayoutSingle -> R.string.sing_box_proxies_option_layout_single
            HurgeProxyLayoutDouble -> R.string.sing_box_proxies_option_layout_double
            HurgeProxyLayoutMultiple -> R.string.sing_box_proxies_option_layout_multiple
            else -> R.string.sing_box_proxies_option_layout_auto
        },
    )
    val sortLabel = stringResource(
        when (sort) {
            HurgeProxySortName -> R.string.sing_box_proxies_option_sort_name
            HurgeProxySortDelay -> R.string.sing_box_proxies_option_sort_delay
            else -> R.string.common_default
        },
    )
    val groupLayoutLabel = stringResource(
        if (groupLayout == HurgeProxyGroupLayoutExpandable) {
            R.string.sing_box_proxies_option_group_layout_expandable
        } else {
            R.string.sing_box_proxies_option_group_layout_tabs
        },
    )
    val menuSpatialMotion = AsteriskMotion.fastSpatial<IntOffset>()
    val menuSizeMotion = AsteriskMotion.fastSpatial<IntSize>()
    val menuEffectsMotion = AsteriskMotion.fastEffects<Float>()
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.sing_box_proxies_options))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = dismissMenu,
            modifier = Modifier.width(HurgeProxyOptionsMenuWidth),
        ) {
            AnimatedContent(
                targetState = level,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = AsteriskMotion.horizontalSlideFade(
                    spatialSpec = menuSpatialMotion,
                    effectsSpec = menuEffectsMotion,
                    sizeSpec = menuSizeMotion,
                ) {
                    if (targetState == ProxyOptionsLevel.Main) -1 else 1
                },
                contentAlignment = Alignment.TopStart,
                label = "proxy-options-level",
            ) { currentLevel ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (currentLevel) {
                ProxyOptionsLevel.Main -> {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(R.string.sing_box_proxies_option_group_layout))
                                Text(
                                    groupLayoutLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { level = ProxyOptionsLevel.GroupLayout },
                        leadingIcon = { Icon(Icons.Rounded.ViewAgenda, contentDescription = null) },
                        trailingIcon = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                    )
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(R.string.sing_box_proxies_option_layout))
                                Text(
                                    layoutLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { level = ProxyOptionsLevel.Layout },
                        leadingIcon = { Icon(Icons.Rounded.ViewModule, contentDescription = null) },
                        trailingIcon = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                    )
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(R.string.sing_box_proxies_option_sort))
                                Text(
                                    sortLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { level = ProxyOptionsLevel.Sort },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null) },
                        trailingIcon = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                    )
                }

                ProxyOptionsLevel.GroupLayout -> {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sing_box_proxies_option_group_layout)) },
                        onClick = { level = ProxyOptionsLevel.Main },
                        leadingIcon = { Icon(Icons.Rounded.ChevronLeft, contentDescription = null) },
                    )
                    HorizontalDivider()
                    listOf(
                        HurgeProxyGroupLayoutTabs to R.string.sing_box_proxies_option_group_layout_tabs,
                        HurgeProxyGroupLayoutExpandable to R.string.sing_box_proxies_option_group_layout_expandable,
                    ).forEach { (value, label) ->
                        AsteriskDropdownMenuItem(
                            text = stringResource(label),
                            selected = groupLayout == value,
                            onClick = {
                                dismissMenu()
                                onGroupLayoutChange(value)
                            },
                        )
                    }
                }

                ProxyOptionsLevel.Layout -> {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sing_box_proxies_option_layout)) },
                        onClick = { level = ProxyOptionsLevel.Main },
                        leadingIcon = { Icon(Icons.Rounded.ChevronLeft, contentDescription = null) },
                    )
                    HorizontalDivider()
                    listOf(
                        Triple(
                            HurgeProxyLayoutAuto,
                            R.string.sing_box_proxies_option_layout_auto,
                            Icons.Rounded.AutoAwesome,
                        ),
                        Triple(
                            HurgeProxyLayoutSingle,
                            R.string.sing_box_proxies_option_layout_single,
                            Icons.Rounded.ViewAgenda,
                        ),
                        Triple(
                            HurgeProxyLayoutDouble,
                            R.string.sing_box_proxies_option_layout_double,
                            Icons.Rounded.ViewColumn,
                        ),
                        Triple(
                            HurgeProxyLayoutMultiple,
                            R.string.sing_box_proxies_option_layout_multiple,
                            Icons.Rounded.GridView,
                        ),
                    ).forEach { (value, label, _) ->
                        AsteriskDropdownMenuItem(
                            text = stringResource(label),
                            selected = layout == value,
                            onClick = {
                                dismissMenu()
                                onLayoutChange(value)
                            },
                        )
                    }
                }

                ProxyOptionsLevel.Sort -> {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sing_box_proxies_option_sort)) },
                        onClick = { level = ProxyOptionsLevel.Main },
                        leadingIcon = { Icon(Icons.Rounded.ChevronLeft, contentDescription = null) },
                    )
                    HorizontalDivider()
                    listOf(
                        Triple(
                            HurgeProxySortDefault,
                            R.string.common_default,
                            Icons.AutoMirrored.Rounded.Sort,
                        ),
                        Triple(
                            HurgeProxySortName,
                            R.string.sing_box_proxies_option_sort_name,
                            Icons.Rounded.SortByAlpha,
                        ),
                        Triple(
                            HurgeProxySortDelay,
                            R.string.sing_box_proxies_option_sort_delay,
                            Icons.Rounded.Speed,
                        ),
                    ).forEach { (value, label, _) ->
                        AsteriskDropdownMenuItem(
                            text = stringResource(label),
                            selected = sort == value,
                            onClick = {
                                dismissMenu()
                                onSortChange(value)
                            },
                        )
                    }
                }
                    }
                }
            }
        }
    }
}

private enum class ProxyOptionsLevel {
    Main,
    GroupLayout,
    Layout,
    Sort,
}

private val HurgeProxyOptionsMenuWidth = 224.dp

@Composable
private fun HurgeProxyNodeCard(
    node: HurgeProxyNode,
    displayName: String,
    protocolType: String,
    selected: Boolean,
    selectionEnabled: Boolean,
    delayTestEnabled: Boolean,
    compact: Boolean,
    delayStatus: HurgeProxyDelayStatus,
    testing: Boolean,
    onSelect: (() -> Unit)?,
    onDelayTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AsteriskExpressiveCard(
        role = if (compact) ExpressiveShapeRole.DenseContainer else ExpressiveShapeRole.NestedContainer,
        selected = selected,
        enabled = selectionEnabled,
        onClick = onSelect,
        modifier = modifier.semantics { this.selected = selected },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    ) {
        val delayInteractions = remember { MutableInteractionSource() }
        Column(
            Modifier.fillMaxWidth()
                .indication(delayInteractions, ripple(bounded = false))
                .padding(HurgeProxyNodeCardPadding),
        ) {
            val titleStyle = if (compact) {
                MaterialTheme.typography.titleSmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                )
            } else {
                MaterialTheme.typography.titleMedium
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = displayName,
                    modifier = Modifier.weight(1f),
                    style = titleStyle,
                    minLines = 2,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected) {
                    val titleLineHeight = with(LocalDensity.current) { titleStyle.lineHeight.toDp() }
                    // Center the icon on the title's first line.
                    Box(
                        modifier = Modifier
                            .padding(end = hurgeProxyNodeSelectedIconEndInset(titleLineHeight))
                            .height(titleLineHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.requiredSize(HurgeProxyNodeSelectedIconSize),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            ProtocolDelayLine(
                interactions = delayInteractions,
                protocol = protocolType,
                delay = node.delay,
                delayStatus = delayStatus,
                selected = selected,
                testing = testing,
                enabled = delayTestEnabled,
                compact = compact,
                onClick = onDelayTest,
            )
        }
    }
}

@Composable
private fun ProtocolDelayLine(
    interactions: MutableInteractionSource,
    protocol: String,
    delay: Int?,
    delayStatus: HurgeProxyDelayStatus,
    selected: Boolean,
    testing: Boolean,
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val delayText = when (delayStatus) {
        HurgeProxyDelayStatus.NotTested ->
            stringResource(R.string.sing_box_proxies_delay_not_tested)
        HurgeProxyDelayStatus.Testing ->
            stringResource(R.string.sing_box_proxies_delay_testing)
        HurgeProxyDelayStatus.Measured -> delay?.let { measuredDelay ->
            stringResource(R.string.monitor_milliseconds, measuredDelay)
        } ?: stringResource(R.string.sing_box_proxies_delay_not_tested)
        HurgeProxyDelayStatus.Failed ->
            stringResource(R.string.sing_box_proxies_delay_status_failed)
    }.trim()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = interactions,
                        indication = null,
                        enabled = !testing,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else Modifier,
            ),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = protocol.displayHurgeProtocolName(compact = compact),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (testing) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp).semantics { stateDescription = delayText },
                strokeWidth = 2.dp,
            )
        } else {
            Text(
                text = buildAnnotatedString {
                    append(delayText)
                    if (delayStatus == HurgeProxyDelayStatus.Measured && delay != null) {
                        val unitStart = delayText.indexOfLast { it.isDigit() } + 1
                        addStyle(SpanStyle(fontSize = 0.85.em, fontWeight = FontWeight.Normal), unitStart, length)
                    }
                },
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = delayColor(delayStatus, delay),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun String.visibleRuntimeName(unavailableLabel: String): String {
    return if (isManagedHurgeTag(this)) {
        unavailableLabel
    } else {
        this
    }
}

@Composable
private fun ProxyFloatingActions(
    runtimeAvailable: Boolean,
    testing: Boolean,
    testingCompleted: Int,
    testingTotal: Int,
    canLocate: Boolean,
    onLocate: () -> Unit,
    onDelayTest: () -> Unit,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(
            end = 20.dp,
            bottom = bottomPadding + HurgeFloatingToolbarBottomSpacing,
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canLocate) {
            FloatingActionButton(
                onClick = onLocate,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = stringResource(R.string.sing_box_proxies_locate_selected),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        ExtendedFloatingActionButton(
            onClick = { if (runtimeAvailable && !testing) onDelayTest() },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(
                alpha = if (runtimeAvailable && !testing) 1f else 0.45f,
            ),
            icon = {
                // Fixed 24.dp slot: the spinner (20.dp) and the glyph (24.dp)
                // must occupy the same footprint, or the button length
                // changes when the test starts/stops.
                Box(
                    modifier = Modifier.size(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        DelayToolbarGlyph()
                    }
                }
            },
            text = {
                // The text slot is pinned to a fixed width — the wider of
                // "整组测试" and the widest progress value ("total/total") —
                // and centered, so the button length is IDENTICAL whether
                // it shows the label or the ticking progress. softWrap off:
                // the numbers must never fold onto a second line.
                val labelText = stringResource(R.string.sing_box_proxies_group_test)
                val testingInProgress = testing && testingTotal > 0
                val progressText = if (testingInProgress) {
                    stringResource(
                        R.string.sing_box_proxies_delay_testing_progress,
                        testingCompleted.coerceAtMost(testingTotal),
                        testingTotal,
                    )
                } else {
                    null
                }
                val widestProgressText = if (testingInProgress) {
                    stringResource(
                        R.string.sing_box_proxies_delay_testing_progress,
                        testingTotal,
                        testingTotal,
                    )
                } else {
                    null
                }
                val textMeasurer = rememberTextMeasurer()
                val textStyle = LocalTextStyle.current
                val slotWidthPx = remember(textMeasurer, labelText, widestProgressText, textStyle) {
                    val labelWidth = textMeasurer.measure(labelText, textStyle).size.width
                    val progressWidth = widestProgressText?.let { widest ->
                        textMeasurer.measure(widest, textStyle).size.width
                    } ?: 0
                    maxOf(labelWidth, progressWidth)
                }
                val density = LocalDensity.current
                Text(
                    text = progressText ?: labelText,
                    modifier = Modifier.width(with(density) { slotWidthPx.toDp() }),
                    textAlign = TextAlign.Center,
                    softWrap = false,
                    maxLines = 1,
                )
            },
        )
    }
}

@Composable
private fun DelayToolbarGlyph() {
    Icon(
        imageVector = Icons.Rounded.Speed,
        contentDescription = stringResource(R.string.sing_box_proxies_group_test),
    )
}

@Composable
private fun HurgeProxyEmptyCard(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.AltRoute,
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.common_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HurgeProxyLoadingCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(32.dp),
            strokeWidth = 2.dp,
        )
        Text(
            text = stringResource(R.string.sing_box_proxies_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun delayColor(
    delayStatus: HurgeProxyDelayStatus,
    delay: Int?,
): Color {
    return when (delayStatus) {
        HurgeProxyDelayStatus.NotTested, HurgeProxyDelayStatus.Testing -> MaterialTheme.colorScheme.onSurfaceVariant
        HurgeProxyDelayStatus.Failed -> MaterialTheme.colorScheme.error
        HurgeProxyDelayStatus.Measured -> hurgeDelayTint(delay)
    }
}

private val HurgeProxyNodeCardTopPadding = 12.dp
private val HurgeProxyNodeCardHorizontalPadding = 12.dp
private val HurgeProxyNodeCardPadding = PaddingValues(
    start = HurgeProxyNodeCardHorizontalPadding,
    top = HurgeProxyNodeCardTopPadding,
    end = HurgeProxyNodeCardHorizontalPadding,
    bottom = 0.dp,
)
private val HurgeProxyNodeSelectedIconSize = 20.dp

// The selected icon is centered on the title's first line; this end inset keeps it
// as far from the card's end edge as from its top edge.
private fun hurgeProxyNodeSelectedIconEndInset(titleLineHeight: Dp): Dp =
    (HurgeProxyNodeCardTopPadding - HurgeProxyNodeCardHorizontalPadding +
        (titleLineHeight - HurgeProxyNodeSelectedIconSize) / 2).coerceAtLeast(0.dp)
private val HurgeProxyNodeGridSpacing = 10.dp
private val HurgeFloatingToolbarBottomSpacing = 16.dp
