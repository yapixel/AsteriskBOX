// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

@file:OptIn(
    kotlinx.coroutines.FlowPreview::class,
)

package features.singbox

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.AppServices
import app.LocalAppServices
import app.LocalAppStateStore
import app.LocalHomeServiceControl
import app.LocalIsWideScreen
import app.LocalMainDestinationState
import app.LocalNavigator
import app.LocalUpdateAppState
import app.R
import app.collectAppState
import app.modes.SingBoxModeDirect
import app.modes.SingBoxModeGlobal
import app.modes.SingBoxModeRule
import app.navigation.MainDestination
import app.navigation.Navigator
import app.navigation.Route as AppRoute
import engine.singbox.config.APP_DIRECT_OUTBOUND
import engine.singbox.config.APP_GLOBAL_SELECTOR
import engine.singbox.runtime.SingBoxProxiesState
import engine.singbox.runtime.SingBoxTrafficSample
import engine.singbox.runtime.SingBoxTrafficState
import features.home.HomeModeRuntimeAction
import features.home.HomeNetworkActivityState
import features.home.HomeUnavailableValue
import features.home.buildHomeControllerState
import features.home.buildHomeModeChange
import features.home.buildHomeModeOperationState
import features.home.buildHomeMonitoringOverviewState
import features.home.buildHomeNetworkActivityState
import features.home.formatHomeCompactBytes
import features.home.HomeSystemVpnMode
import features.home.LocalHomeSystemVpnState
import features.monitoring.MonitoringIntent
import features.monitoring.ObserveMonitoring
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ui.LocalSystemBarOverride
import ui.components.AsteriskScaffold
import ui.icons.AsteriskIcons as Icons
import ui.isInDarkTheme
import ui.layout.pageContentPaddingWithCutout
import ui.layout.pageListPadding
import kotlin.time.Duration.Companion.milliseconds

private data class HomeTrafficPresentation(
    val traffic: SingBoxTrafficState,
    val samples: List<SingBoxTrafficSample>,
)

private data class HomeActiveOutboundPresentation(
    val running: Boolean,
    val proxies: SingBoxProxiesState,
)

private fun AppServices.homeTrafficPresentationSnapshot(): HomeTrafficPresentation {
    val runtimeState = singBoxRuntime.state.value
    return HomeTrafficPresentation(
        traffic = runtimeState.traffic,
        samples = singBoxRuntime.trafficHistorySnapshot(HomeNetworkHistoryLimit),
    )
}

private fun AppServices.homeActiveOutboundSnapshot(): HomeActiveOutboundPresentation {
    val runtimeState = singBoxRuntime.state.value
    return HomeActiveOutboundPresentation(
        running = runtimeState.running,
        proxies = runtimeState.proxies,
    )
}

private fun AppServices.homeMonitoringOverviewSnapshot() =
    buildHomeMonitoringOverviewState(monitoring.state.value)

private const val HomeOverviewSampleIntervalMillis = 350L
private const val HomeNetworkHistoryLimit = 60

private fun <T> Flow<T>.throttleLatestImmediate(intervalMillis: Long): Flow<T> = flow {
    var hasInitialReplay = false
    var lastEmittedAt = 0L
    conflate().collect { value ->
        if (!hasInitialReplay) {
            hasInitialReplay = true
            emit(value)
            return@collect
        }
        val now = SystemClock.elapsedRealtime()
        val wait = intervalMillis - (now - lastEmittedAt)
        if (lastEmittedAt > 0L && wait > 0L) {
            delay(wait.milliseconds)
        }
        emit(value)
        lastEmittedAt = SystemClock.elapsedRealtime()
    }
}

@Composable
fun SingBoxDashboardPage(
    padding: PaddingValues,
    drawBackground: Boolean = true,
) {
    val override = LocalSystemBarOverride.current
    DisposableEffect(override) {
        override.lightStatusBars = false
        onDispose { override.lightStatusBars = null }
    }

    val appState by LocalAppStateStore.current.collectAppState()
    val updateAppState = LocalUpdateAppState.current
    val services = LocalAppServices.current
    val trafficPresentation by remember(services.singBoxRuntime) {
        services.singBoxRuntime.state
            .map { state -> state.traffic }
            .distinctUntilChanged()
            .map { traffic ->
                HomeTrafficPresentation(
                    traffic = traffic,
                    samples = services.singBoxRuntime.trafficHistorySnapshot(HomeNetworkHistoryLimit),
                )
            }
            .distinctUntilChanged()
    }.collectAsState(initial = services.homeTrafficPresentationSnapshot())
    val activeOutboundPresentation by remember(services.singBoxRuntime) {
        services.singBoxRuntime.state
            .map { state -> HomeActiveOutboundPresentation(running = state.running, proxies = state.proxies) }
            .distinctUntilChanged()
    }.collectAsState(initial = services.homeActiveOutboundSnapshot())
    val monitoringOverviewState by remember(services.monitoring) {
        services.monitoring.state
            .map(::buildHomeMonitoringOverviewState)
            .distinctUntilChanged()
            .throttleLatestImmediate(HomeOverviewSampleIntervalMillis)
    }.collectAsState(initial = services.homeMonitoringOverviewSnapshot())
    val navigator = LocalNavigator.current
    val mainDestinationState = LocalMainDestinationState.current
    val isWideScreen = LocalIsWideScreen.current
    ObserveMonitoring(MonitoringIntent.Home)
    val serviceControl = LocalHomeServiceControl.current
    val serviceOperationInProgress = serviceControl.serviceOperationInProgress
    val modeOperationInProgress = serviceControl.modeOperationInProgress
    val controllerState = remember(appState.proxyRunning, appState.runMode, appState.singBoxMode) {
        buildHomeControllerState(appState)
    }
    val offlineProxiesState = remember(appState, activeOutboundPresentation.running) {
        if (activeOutboundPresentation.running) null else buildOfflineSingBoxProxiesState(appState)
    }
    val activeNodeTag = remember(
        appState.singBoxMode,
        appState.selectorSelections,
        activeOutboundPresentation,
        offlineProxiesState,
    ) {
        if (appState.singBoxMode == SingBoxModeDirect) {
            null
        } else {
            val live = if (activeOutboundPresentation.running) {
                activeSingBoxNodeTag(activeOutboundPresentation.proxies)
            } else {
                offlineProxiesState?.let(::activeSingBoxNodeTag)
            }
            live ?: appState.selectorSelections[APP_GLOBAL_SELECTOR]?.takeIf { tag -> tag.isNotBlank() }
        }
    }
    val activeNodeLabel = when {
        appState.singBoxMode == SingBoxModeDirect || activeNodeTag == APP_DIRECT_OUTBOUND ->
            stringResource(R.string.sing_box_mode_direct)
        activeNodeTag == APP_GLOBAL_SELECTOR ->
            stringResource(R.string.sing_box_mode_global)
        activeNodeTag != null ->
            managedOutboundAlias(appState, activeNodeTag) ?: activeNodeTag
        else ->
            HomeUnavailableValue
    }
    val activeNodeProtocol = remember(
        appState.singBoxMode,
        activeNodeTag,
        activeOutboundPresentation,
        offlineProxiesState,
    ) {
        if (
            appState.singBoxMode == SingBoxModeDirect ||
            activeNodeTag == null ||
            activeNodeTag == APP_DIRECT_OUTBOUND ||
            activeNodeTag == APP_GLOBAL_SELECTOR
        ) {
            null
        } else {
            val liveType = activeOutboundPresentation.proxies.nodeByName[activeNodeTag]?.type
            val rawType = liveType?.takeIf { it.isNotBlank() }
                ?: offlineProxiesState?.nodeByName?.get(activeNodeTag)?.type
            rawType?.takeIf { it.isNotBlank() }?.displaySingBoxProtocolName()
        }
    }
    val exitLocationLabel = remember(
        appState.proxyRunning,
        monitoringOverviewState.exitCity,
        monitoringOverviewState.exitCountryCode,
    ) {
        if (!appState.proxyRunning) {
            null
        } else {
            val city = monitoringOverviewState.exitCity?.takeIf { it.isNotBlank() }
            val country = monitoringOverviewState.exitCountryCode?.takeIf { it.isNotBlank() }
            when {
                city != null && country != null -> "$city, $country"
                city != null -> city
                country != null -> country
                else -> null
            }
        }
    }
    val networkActivityState = remember(appState.proxyRunning, trafficPresentation) {
        buildHomeNetworkActivityState(
            appState = appState,
            traffic = trafficPresentation.traffic,
            networkSamples = trafficPresentation.samples,
        )
    }
    val latestAppState = rememberUpdatedState(appState)
    val latestThroughput = rememberUpdatedState(
        (networkActivityState.downloadBytesPerSecond ?: 0L) + (networkActivityState.uploadBytesPerSecond ?: 0L),
    )
    val latestConnectionCount = rememberUpdatedState(monitoringOverviewState.activeConnectionCount ?: 0)
    val throughputBytesPerSec = remember { { latestThroughput.value } }
    val activeConnectionCount = remember { { latestConnectionCount.value } }

    val modeFailedMessage = stringResource(R.string.home_mode_change_failed)

    fun changeMode(mode: Int) {
        if (serviceControl.busy) return
        val stateSnapshot = latestAppState.value
        val modeChange = buildHomeModeChange(
            appState = stateSnapshot,
            currentMode = stateSnapshot.singBoxMode,
            requestedMode = mode,
        ) ?: return
        val previousMode = stateSnapshot.singBoxMode
        if (modeChange.persistSelection) {
            updateAppState { state -> state.copy(singBoxMode = mode) }
        }
        if (modeChange.runtimeAction != HomeModeRuntimeAction.None) {
            val operationState = buildHomeModeOperationState(modeChange.runtimeAction)
            serviceControl.modeOperationInProgress = operationState.modeOperationInProgress
            services.appScope.launch {
                try {
                    val failure = when (modeChange.runtimeAction) {
                        HomeModeRuntimeAction.None -> null
                        HomeModeRuntimeAction.PatchRuntime ->
                            services.singBoxRuntime.patchMode(modeChange.runtimeAppState).exceptionOrNull()
                    }
                    failure?.let { error ->
                        if (modeChange.persistSelection) {
                            updateAppState { state ->
                                if (state.singBoxMode == mode) {
                                    state.copy(singBoxMode = previousMode)
                                } else {
                                    state
                                }
                            }
                        }
                        services.tipNotifier.showError(error, modeFailedMessage)
                    }
                } finally {
                    serviceControl.modeOperationInProgress = false
                }
            }
        }
    }
    val onSelectMode = remember(services, serviceControl, updateAppState, modeFailedMessage) { ::changeMode }

    val statusBarHeightPx = WindowInsets.statusBars.getTop(LocalDensity.current)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val narrowScrollState = rememberScrollState()
    val heroScrollState = rememberScrollState()
    // The status bar scrim only fades in once content scrolls under it, so at rest the rings reach the top edge.
    val contentScrolled by remember {
        derivedStateOf { narrowScrollState.value > 0 || heroScrollState.value > 0 }
    }
    val systemVpnState = LocalHomeSystemVpnState.current
    val exitProbeKey = remember(
        appState.proxyRunning,
        activeOutboundPresentation.running,
        appState.singBoxMode,
        activeNodeTag,
        systemVpnState.mode,
        systemVpnState.interfaceName,
    ) {
        when {
            !appState.proxyRunning -> "stopped"
            systemVpnState.mode == HomeSystemVpnMode.EndpointBypass ->
                "bypass:${systemVpnState.interfaceName.orEmpty()}"
            systemVpnState.mode == HomeSystemVpnMode.VpnExit ->
                "vpn_exit:${systemVpnState.interfaceName.orEmpty()}:${appState.singBoxMode}:${activeNodeTag.orEmpty()}"
            !activeOutboundPresentation.running -> null
            systemVpnState.mode == HomeSystemVpnMode.VpnUpstream ->
                "vpn_upstream:${systemVpnState.interfaceName.orEmpty()}:${appState.singBoxMode}:${activeNodeTag.orEmpty()}"
            else -> "running:${appState.singBoxMode}:${activeNodeTag.orEmpty()}"
        }
    }
    LaunchedEffect(exitProbeKey) {
        val key = exitProbeKey ?: return@LaunchedEffect
        if (key != "stopped") delay(350.milliseconds)
        val useDirectSystemNetwork = key.startsWith("bypass:") || key.startsWith("vpn_exit:")
        services.monitoring.refreshHomeExitProbe(key, useDirectSystemNetwork = useDirectSystemNetwork)
    }
    val modeOptions = homeModeOptions()
    // Stats recede while the service is stopped (they only show "—") or slightly while bypassed.
    val statsAlpha by animateFloatAsState(
        targetValue = when {
            !appState.proxyRunning -> 0.6f
            systemVpnState.isEndpointBypass -> 0.74f
            else -> 1f
        },
        animationSpec = tween(550, easing = FastOutSlowInEasing),
        label = "homeStatsAlpha",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = if (contentScrolled) 1f else 0f,
        animationSpec = tween(200),
        label = "homeStatusBarScrim",
    )
    var rootOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var radarCenterInRoot by remember { mutableStateOf(Offset.Unspecified) }
    var radarOuterRadiusPx by remember { mutableFloatStateOf(0f) }
    var radarHudBottomInRoot by remember { mutableFloatStateOf(Float.NaN) }
    val radarCamera = rememberHomeRadarMapCameraController()
    val onRadarGeometryChange: (Offset, Float, Float) -> Unit = remember {
        { center, radius, hudBottom ->
            radarCenterInRoot = center
            radarOuterRadiusPx = radius
            radarHudBottomInRoot = hudBottom
        }
    }
    val radarGestureModifier = remember(radarCamera) {
        Modifier.pointerInput(radarCamera) {
            detectDragGestures(
                onDragStart = { radarCamera.startDrag() },
                onDragEnd = { radarCamera.endDrag() },
                onDragCancel = { radarCamera.endDrag() },
                onDrag = { change, dragAmount ->
                    change.consume()
                    radarCamera.dragBy(dragAmount.x, dragAmount.y)
                },
            )
        }
    }
    val cardsExploreAlpha by animateFloatAsState(
        targetValue = if (radarCamera.isDragging) 0.10f else 1f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "homeCardsExploreAlpha",
    )
    val radarDimFraction by animateFloatAsState(
        targetValue = if (radarCamera.isDragging) 1f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "homeRadarDimFraction",
    )
    val visibleProxyFlows = remember(
        appState.proxyRunning,
        systemVpnState.usesSystemVpnExit,
        monitoringOverviewState.proxyFlows,
    ) {
        if (appState.proxyRunning && !systemVpnState.usesSystemVpnExit) {
            monitoringOverviewState.proxyFlows
        } else {
            emptyList()
        }
    }
    val latestRadarFlowLocations = rememberUpdatedState(
        HomeRadarFlowLocations(
            visibleProxyFlows,
            monitoringOverviewState.exitLatitude,
            monitoringOverviewState.exitLongitude,
        ),
    )
    val radarFlowLocations = remember { { latestRadarFlowLocations.value } }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                rootOriginInRoot = coordinates.positionInRoot()
            },
    ) {
        if (drawBackground) {
            HomeHeroBackground(
                running = appState.proxyRunning,
                systemVpnMode = systemVpnState.mode,
                modifier = Modifier.matchParentSize(),
            )
        }
        HomeRadarMapBackdrop(
            centerOffset = {
                if (radarCenterInRoot.isUnspecified) {
                    Offset.Unspecified
                } else {
                    radarCenterInRoot - rootOriginInRoot
                }
            },
            outerRadiusPx = { radarOuterRadiusPx },
            hudBottomY = { radarHudBottomInRoot - rootOriginInRoot.y },
            running = appState.proxyRunning,
            systemVpnMode = systemVpnState.mode,
            exitCountryCode = monitoringOverviewState.exitCountryCode,
            exitLatitude = monitoringOverviewState.exitLatitude,
            exitLongitude = monitoringOverviewState.exitLongitude,
            proxyFlows = visibleProxyFlows,
            cameraController = radarCamera,
            modifier = Modifier.matchParentSize(),
        )
        AsteriskScaffold(
            containerColor = Color.Transparent,
        ) { innerPadding ->
            val contentPadding = pageContentPaddingWithCutout(
                innerPadding = innerPadding,
                outerPadding = padding,
                isWideScreen = isWideScreen,
            )
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // Without a top app bar nothing else reserves the status bar, so add whatever part of it the
                // scaffold padding does not already cover. The small bottom extra plus the navigation bar's own
                // 10 dp inset leaves a ~16 dp gap, matching the page's spacing rhythm.
                val isWide = LocalIsWideScreen.current || (maxWidth > maxHeight && maxWidth >= 600.dp)
                val statusBarExtra = (statusBarTop - contentPadding.calculateTopPadding()).coerceAtLeast(0.dp)
                val listPadding = pageListPadding(
                    contentPadding,
                    bottomExtra = 6.dp,
                    topExtra = statusBarExtra + if (isWide) 8.dp else 0.dp,
                )
                val availableHeight = (
                    this@BoxWithConstraints.maxHeight -
                        listPadding.calculateTopPadding() -
                        listPadding.calculateBottomPadding()
                    ).coerceAtLeast(0.dp)

                @Composable
                fun HomePortraitDashboardColumn(
                    scrollState: ScrollState,
                    modifier: Modifier = Modifier,
                    isWidePane: Boolean = false,
                    contentPadding: PaddingValues = PaddingValues(0.dp),
                ) {
                    Column(
                        modifier = modifier
                            .fillMaxHeight()
                            .verticalScroll(scrollState)
                            .padding(contentPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // The controls and cards are measured first and keep their natural height just above the
                        // navigation bar; the power hero takes exactly the space left, so the page fits one screen.
                        HomeHeroAboveControls(
                            viewportHeight = availableHeight,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 560.dp),
                            hero = {
                                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                    HomePowerHero(
                                        running = appState.proxyRunning,
                                        serviceControl = serviceControl,
                                        availableHeight = maxHeight,
                                        isWidePane = isWidePane,
                                        throughputBytesPerSec = throughputBytesPerSec,
                                        activeConnectionCount = activeConnectionCount,
                                        flowLocations = radarFlowLocations,
                                        systemVpnMode = systemVpnState.mode,
                                        selectedMode = controllerState.singBoxMode,
                                        modeOptions = modeOptions,
                                        modeSwitchEnabled = !serviceOperationInProgress && !modeOperationInProgress,
                                        onSelectMode = onSelectMode,
                                        onRadarGeometryChange = onRadarGeometryChange,
                                        radarGestureModifier = radarGestureModifier,
                                        radarDimFraction = radarDimFraction,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            },
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.graphicsLayer { alpha = cardsExploreAlpha },
                            ) {
                                Spacer(Modifier.height(12.dp))
                                HomeActiveOutboundCard(
                                    label = activeNodeLabel,
                                    protocolLabel = activeNodeProtocol,
                                    exitLocationLabel = exitLocationLabel,
                                    running = appState.proxyRunning,
                                    systemVpnMode = systemVpnState.mode,
                                    systemVpnInterface = systemVpnState.interfaceName,
                                    onClick = { mainDestinationState?.select(MainDestination.Proxies) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(12.dp))
                                DashboardCards(
                                    appStateRunning = appState.proxyRunning,
                                    activeConnectionCount = monitoringOverviewState.activeConnectionCount,
                                    proxyConnectionCount = monitoringOverviewState.proxyConnectionCount,
                                    directConnectionCount = monitoringOverviewState.directConnectionCount,
                                    networkActivityState = networkActivityState,
                                    navigator = navigator,
                                    modifier = Modifier.graphicsLayer { alpha = statsAlpha },
                                )
                                Spacer(Modifier.height(10.dp))
                                HomeInfoStrip(
                                    resourceText = homeResourceSummary(monitoringOverviewState),
                                    runModeText = runModeLabel(controllerState.runMode),
                                    runModeDetail = runModeDataPlane(controllerState.runMode, appState.ebpfLocalDataPlane),
                                    onResourceClick = { navigator.push(AppRoute.ResourceMonitor) },
                                    onRunModeClick = { navigator.push(AppRoute.NetworkMonitor) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer { alpha = statsAlpha },
                                )
                            }
                        }
                    }
                }

                val layoutDirection = LocalLayoutDirection.current
                val railStartPadding = padding.calculateStartPadding(layoutDirection)
                if (isWide) {
                    val wideVerticalPadding = PaddingValues(
                        top = listPadding.calculateTopPadding(),
                        bottom = listPadding.calculateBottomPadding(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = listPadding.calculateStartPadding(layoutDirection) + railStartPadding,
                                end = listPadding.calculateEndPadding(layoutDirection),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 1160.dp)
                                .fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            HomePortraitDashboardColumn(
                                scrollState = heroScrollState,
                                isWidePane = true,
                                modifier = Modifier.weight(1f),
                                contentPadding = wideVerticalPadding,
                            )
                            HomeRequestsPane(
                                appState = appState,
                                onOpenFullMonitor = { navigator.push(AppRoute.ConnectionsMonitor) },
                                endpointBypassActive = systemVpnState.isEndpointBypass,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .padding(wideVerticalPadding),
                            )
                        }
                    }
                } else {
                    HomePortraitDashboardColumn(
                        scrollState = narrowScrollState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = listPadding.calculateStartPadding(layoutDirection) + railStartPadding,
                            top = listPadding.calculateTopPadding(),
                            end = listPadding.calculateEndPadding(layoutDirection),
                            bottom = listPadding.calculateBottomPadding(),
                        ),
                    )
                }
            }
        }
        // Repaint the background over the status bar band once content scrolls, so cards never sit under the
        // white status bar icons; same composable, so the band matches the gradient seamlessly.
        HomeHeroBackground(
            running = appState.proxyRunning,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { alpha = scrimAlpha }
                .drawWithContent {
                    clipRect(bottom = statusBarHeightPx.toFloat()) {
                        this@drawWithContent.drawContent()
                    }
                },
        )
    }
}

@Composable
private fun DashboardCards(
    appStateRunning: Boolean,
    activeConnectionCount: Int?,
    proxyConnectionCount: Int?,
    directConnectionCount: Int?,
    networkActivityState: HomeNetworkActivityState,
    navigator: Navigator,
    modifier: Modifier = Modifier,
) {
    val darkTheme = isInDarkTheme()
    val connectionsBadgeColor = if (darkTheme) Color(0xFFE86A6E) else Color(0xFFE5484D)
    val sessionTrafficBadgeColor = if (darkTheme) Color(0xFF4BB870) else Color(0xFF2FA55A)
    // Fixed blue rather than the dynamic primary: with warm wallpapers primary turns amber and download
    // became indistinguishable from the orange upload card.
    val downloadBadgeColor = if (darkTheme) Color(0xFF6BA2F2) else Color(0xFF2F7CF6)
    val uploadBadgeColor = if (darkTheme) Color(0xFFF09A4F) else Color(0xFFF08A24)

    val sessionTotalBytes = if (networkActivityState.accumulatedUploadBytes == null && networkActivityState.accumulatedDownloadBytes == null) {
        null
    } else {
        (networkActivityState.accumulatedUploadBytes ?: 0L) + (networkActivityState.accumulatedDownloadBytes ?: 0L)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            HomeStatCard(
                title = stringResource(R.string.home_monitor_connections),
                icon = Icons.Rounded.Lan,
                badgeColor = connectionsBadgeColor,
                value = if (appStateRunning) activeConnectionCount?.toString() else null,
                onClick = { navigator.push(AppRoute.ConnectionsMonitor) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = HomeStatCardMinHeight),
                footer = {
                    val breakdown = if (
                        appStateRunning &&
                        proxyConnectionCount != null &&
                        directConnectionCount != null
                    ) {
                        stringResource(
                            R.string.home_connections_breakdown,
                            proxyConnectionCount,
                            directConnectionCount,
                        )
                    } else {
                        null
                    }
                    HomeStatCardFooter(
                        text = breakdown ?: HomeUnavailableValue,
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                },
            )
            HomeStatCard(
                title = stringResource(R.string.home_stat_session_traffic),
                icon = Icons.Rounded.DataUsage,
                badgeColor = sessionTrafficBadgeColor,
                compactValue = formatHomeCompactBytes(sessionTotalBytes),
                onClick = { navigator.push(AppRoute.TrafficMonitor) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = HomeStatCardMinHeight),
                footer = {
                    val down = formatHomeCompactBytes(networkActivityState.accumulatedDownloadBytes)
                    val up = formatHomeCompactBytes(networkActivityState.accumulatedUploadBytes)
                    val breakdown = if (down != null && up != null) {
                        stringResource(
                            R.string.monitor_rate_pair,
                            "${up.number} ${up.unit}",
                            "${down.number} ${down.unit}",
                        )
                    } else {
                        null
                    }
                    HomeStatCardFooter(
                        text = breakdown ?: HomeUnavailableValue,
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                },
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            HomeStatCard(
                title = stringResource(R.string.monitor_connections_download),
                icon = Icons.Rounded.Download,
                badgeColor = downloadBadgeColor,
                compactValue = formatHomeCompactBytes(networkActivityState.downloadBytesPerSecond),
                unitSuffix = "/s",
                onClick = { navigator.push(AppRoute.TrafficMonitor) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = HomeStatCardMinHeight),
                sparkline = {
                    HomeSparkline(
                        samples = networkActivityState.networkSamples.map { it.down },
                        color = downloadBadgeColor,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(34.dp),
                    )
                },
            )
            HomeStatCard(
                title = stringResource(R.string.monitor_connections_upload),
                icon = Icons.Rounded.Upload,
                badgeColor = uploadBadgeColor,
                compactValue = formatHomeCompactBytes(networkActivityState.uploadBytesPerSecond),
                unitSuffix = "/s",
                onClick = { navigator.push(AppRoute.TrafficMonitor) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = HomeStatCardMinHeight),
                sparkline = {
                    HomeSparkline(
                        samples = networkActivityState.networkSamples.map { it.up },
                        color = uploadBadgeColor,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(34.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun homeModeOptions(): List<HomeModeOption> {
    val rule = stringResource(R.string.sing_box_mode_rule)
    val global = stringResource(R.string.sing_box_mode_global)
    val direct = stringResource(R.string.sing_box_mode_direct)
    return remember(rule, global, direct) {
        listOf(
            HomeModeOption(SingBoxModeRule, rule),
            HomeModeOption(SingBoxModeGlobal, global),
            HomeModeOption(SingBoxModeDirect, direct),
        )
    }
}

// All four stat cards share one height: the height of a card with a sparkline (header, value, curve clearance).
private val HomeStatCardMinHeight = 118.dp

internal data class HomeModeOption(
    val mode: Int,
    val label: String,
)
