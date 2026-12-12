// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.dashboard

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.HomeServiceControl
import app.LocalAppServices
import app.R
import app.modes.RunModeEbpf
import app.modes.RunModeTproxy
import app.modes.RunModeTun
import features.home.HomeCompactValue
import features.home.HomeMonitoringOverviewState
import features.home.HomeServiceOperation
import features.home.HomeSparklineMinScale
import features.home.HomeSystemVpnMode
import features.home.HomeUnavailableValue
import features.home.HomeUptimeParts
import features.home.homeServiceUptimeParts
import features.home.nextHomeSparklineScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import midori.radar.ui.MidoriRadarField
import midori.radar.ui.MidoriRadarFlowLocations
import midori.radar.ui.rememberMidoriRadarState
import ui.icons.AsteriskIcons as Icons
import ui.isInDarkTheme
import ui.theme.LocalReduceMotion
import ui.theme.AsteriskShapeTokens
import utils.toReadableBytes
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun HomeHeroBackground(
    running: Boolean,
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()

    val stoppedFraction by animateFloatAsState(
        targetValue = if (running) 0f else 1f,
        animationSpec = tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroStoppedFraction",
    )
    val vpnTintColor by animateColorAsState(
        targetValue = when {
            !running || systemVpnMode == HomeSystemVpnMode.None -> Color.Transparent
            systemVpnMode == HomeSystemVpnMode.EndpointBypass ->
                if (!darkTheme) Color(0xFF0E9F8E) else Color(0xFF14B8A6)
            systemVpnMode == HomeSystemVpnMode.VpnExit ->
                if (!darkTheme) Color(0xFF2563EB) else Color(0xFF3B82F6)
            else ->
                if (!darkTheme) Color(0xFF7C3AED) else Color(0xFF8B5CF6)
        },
        animationSpec = tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroVpnTintColor",
    )

    Spacer(
        modifier = modifier.drawWithCache {
            val width = size.width
            val height = size.height

            // Stay within the primary hue: mixing in tertiary (often a distant hue such as green next to purple)
            // turns the gradient muddy grey. The text-bearing top stays around tone 40-50 (light) / 30 (dark).
            val rawStops = if (!darkTheme) {
                arrayOf(
                    colorScheme.primary,
                    lerp(colorScheme.primary, colorScheme.inversePrimary, 0.25f),
                    lerp(colorScheme.primaryContainer, colorScheme.surfaceContainerLow, 0.35f),
                    colorScheme.surfaceContainerLow,
                )
            } else {
                arrayOf(
                    colorScheme.primaryContainer,
                    lerp(colorScheme.primaryContainer, colorScheme.primary, 0.12f),
                    lerp(colorScheme.primaryContainer, colorScheme.surfaceContainer, 0.6f),
                    colorScheme.surface,
                )
            }

            fun applyVpnAtmosphere(base: Color, strength: Float): Color {
                val alpha = vpnTintColor.alpha
                if (alpha <= 0.001f) return base
                val opaqueTint = vpnTintColor.copy(alpha = 1f)
                return lerp(base, opaqueTint, strength * alpha)
            }

            val c0 = desaturate(applyVpnAtmosphere(rawStops[0], if (darkTheme) 0.24f else 0.22f), stoppedFraction)
            val c1 = desaturate(applyVpnAtmosphere(rawStops[1], if (darkTheme) 0.18f else 0.16f), stoppedFraction)
            val c2 = desaturate(applyVpnAtmosphere(rawStops[2], 0.08f), stoppedFraction)
            val c3 = desaturate(rawStops[3], stoppedFraction)

            val verticalBrush = Brush.verticalGradient(
                0.00f to c0,
                0.38f to c1,
                0.70f to c2,
                1.00f to c3,
                startY = 0f,
                endY = height,
            )

            val rawHighlight = if (!darkTheme) {
                colorScheme.inversePrimary.copy(alpha = 0.30f)
            } else {
                colorScheme.primary.copy(alpha = 0.16f)
            }
            val tintedHighlight = applyVpnAtmosphere(rawHighlight.copy(alpha = 1f), 0.28f)
                .copy(alpha = rawHighlight.alpha)
            val highlightColor = desaturate(tintedHighlight, stoppedFraction)
            val radialCenter = Offset(width * 0.84f, height * 0.09f)
            val radialRadius = (width * 0.90f).coerceAtLeast(1f)
            val radialBrush = Brush.radialGradient(
                colors = listOf(highlightColor, Color.Transparent),
                center = radialCenter,
                radius = radialRadius,
            )

            // Secondary organic aurora light pool sweeping behind the mid-hero for atmospheric depth.
            val rawAurora = if (!darkTheme) {
                lerp(colorScheme.primary, colorScheme.inversePrimary, 0.55f).copy(alpha = 0.24f)
            } else {
                lerp(colorScheme.primary, colorScheme.inversePrimary, 0.25f).copy(alpha = 0.17f)
            }
            val tintedAurora = applyVpnAtmosphere(rawAurora.copy(alpha = 1f), 0.30f)
                .copy(alpha = rawAurora.alpha)
            val auroraColor = desaturate(tintedAurora, stoppedFraction)
            val auroraCenter = Offset(width * 0.88f, height * 0.40f)
            val auroraRadius = (width * 0.88f).coerceAtLeast(1f)
            val auroraBrush = Brush.radialGradient(
                colors = listOf(auroraColor, auroraColor.copy(alpha = auroraColor.alpha * 0.35f), Color.Transparent),
                center = auroraCenter,
                radius = auroraRadius,
            )

            val vignetteBrush = if (darkTheme) {
                Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(width * 0.08f, height * 0.04f),
                    radius = (width * 0.72f).coerceAtLeast(1f),
                )
            } else {
                null
            }

            onDrawBehind {
                drawRect(brush = verticalBrush)
                drawRect(brush = radialBrush)
                drawRect(brush = auroraBrush)
                if (vignetteBrush != null) drawRect(brush = vignetteBrush)
            }
        },
    )
}

private fun grayOf(c: Color): Color {
    val lum = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
    return Color(red = lum, green = lum, blue = lum, alpha = c.alpha)
}

private fun desaturate(c: Color, fraction: Float): Color {
    return lerp(c, grayOf(c), fraction * 0.85f)
}

@Composable
internal fun HomePowerHero(
    running: Boolean,
    serviceControl: HomeServiceControl,
    availableHeight: Dp,
    modifier: Modifier = Modifier,
    isWidePane: Boolean = false,
    throughputBytesPerSec: () -> Long = { 0L },
    activeConnectionCount: () -> Int = { 0 },
    flowLocations: () -> MidoriRadarFlowLocations = { MidoriRadarFlowLocations() },
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    selectedMode: Int = 0,
    modeOptions: List<HomeModeOption> = emptyList(),
    modeSwitchEnabled: Boolean = false,
    onSelectMode: (Int) -> Unit = {},
    onRadarGeometryChange: (Offset, Float, Float) -> Unit = { _, _, _ -> },
    radarGestureModifier: Modifier = Modifier,
    radarDimFraction: () -> Float = { 0f },
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val reduceMotion = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val latestOnRadarGeometryChange by rememberUpdatedState(onRadarGeometryChange)

    // Only a fresh failure vibrates; re-entering the page with a stale failure flag stays silent.
    LaunchedEffect(serviceControl) {
        snapshotFlow { serviceControl.lastOperationFailed }
            .drop(1)
            .collect { failed ->
                if (failed) haptic.performHapticFeedback(HapticFeedbackType.Reject)
            }
    }

    val hintText = stringResource(
        when (serviceControl.operation) {
            HomeServiceOperation.Starting -> R.string.home_service_starting
            HomeServiceOperation.Stopping -> R.string.home_service_stopping
            HomeServiceOperation.Applying -> R.string.home_service_applying
            HomeServiceOperation.Idle -> when {
                serviceControl.lastOperationFailed && !running -> R.string.home_hero_start_failed
                running && systemVpnMode == HomeSystemVpnMode.EndpointBypass -> R.string.home_hero_endpoint_bypass
                running && systemVpnMode == HomeSystemVpnMode.VpnExit -> R.string.home_hero_vpn_exit
                running && systemVpnMode == HomeSystemVpnMode.VpnUpstream -> R.string.home_hero_vpn_upstream
                running -> R.string.home_hero_running
                else -> R.string.home_hero_not_running
            }
        },
    )

    // Anchor the status pill and clock cleanly near the top of the hero slot so there is no dead void at the top,
    // while giving the power core a sleek jewel proportion and letting the concentric light field radiate freely
    // behind both the upper HUD and the lower glass controls.
    val textBlockHeight = heroTextBlockHeight()
    val heroTopInset = if (isWidePane) {
        ((availableHeight - 250.dp) * 0.06f).coerceIn(2.dp, 12.dp)
    } else {
        0.dp
    }
    val stageBottomBias = ((availableHeight - 280.dp) * 0.08f).coerceIn(0.dp, 16.dp)
    val stageHeight = (availableHeight - heroTopInset - textBlockHeight - stageBottomBias)
        .coerceAtLeast(HeroMinButtonDiameter + 16.dp)
    val buttonDiameter = (stageHeight / 2.25f).coerceIn(HeroMinButtonDiameter, HeroMaxButtonDiameter)
    val buttonRadius = buttonDiameter / 2

    val busy = serviceControl.serviceOperationInProgress
    val endpointBypassActive = systemVpnMode == HomeSystemVpnMode.EndpointBypass
    var zoneCenter by remember { mutableStateOf(Offset.Unspecified) }
    val radarState = rememberMidoriRadarState(
        running = running,
        busy = busy,
        reduceMotion = reduceMotion,
        throughputBytesPerSec = throughputBytesPerSec,
        activeConnectionCount = activeConnectionCount,
        flowLocations = flowLocations,
        isVpnBypass = endpointBypassActive,
    )
    val blipTint = when (systemVpnMode) {
        HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color(0xFFCCFBF1) else Color(0xFF7CE8E6)
        HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color(0xFFDBEAFE) else Color(0xFF93C5FD)
        HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color(0xFFEDE9FE) else Color(0xFFC4B5FD)
        HomeSystemVpnMode.None -> if (!darkTheme) Color(0xFFD8FFF0) else Color(0xFF9DF7D2)
    }

    Box(modifier = modifier) {
        MidoriRadarField(
            running = running,
            centerOffset = zoneCenter,
            buttonRadius = buttonRadius,
            busy = busy,
            darkTheme = darkTheme,
            reduceMotion = reduceMotion,
            isWidePane = isWidePane,
            throughputBytesPerSec = throughputBytesPerSec,
            activeConnectionCount = activeConnectionCount,
            flowLocations = flowLocations,
            isVpnBypass = endpointBypassActive,
            radarDimFraction = radarDimFraction,
            blipTint = blipTint,
            state = radarState,
            modifier = Modifier.matchParentSize(),
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        if (heroTopInset > 0.dp) Spacer(Modifier.height(heroTopInset))
        val statusStyle = when {
            serviceControl.lastOperationFailed && !running && !busy -> HeroStatusStyle.Failed
            busy -> HeroStatusStyle.Busy
            running && systemVpnMode == HomeSystemVpnMode.EndpointBypass -> HeroStatusStyle.EndpointBypass
            running && systemVpnMode == HomeSystemVpnMode.VpnExit -> HeroStatusStyle.VpnExit
            running && systemVpnMode == HomeSystemVpnMode.VpnUpstream -> HeroStatusStyle.VpnUpstream
            running -> HeroStatusStyle.Running
            else -> HeroStatusStyle.Stopped
        }
        val selectedModeLabel = modeOptions.firstOrNull { it.mode == selectedMode }?.label
        val canOpenModeMenu = modeSwitchEnabled && modeOptions.isNotEmpty() && statusStyle != HeroStatusStyle.Busy
        var modeMenuExpanded by remember { mutableStateOf(false) }
        var showErrorDetailDialog by remember { mutableStateOf(false) }
        val errorDetail = serviceControl.lastOperationError
        if (showErrorDetailDialog && !errorDetail.isNullOrBlank()) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showErrorDetailDialog = false },
                title = { Text(stringResource(R.string.home_hero_start_failed)) },
                text = {
                    Text(
                        text = errorDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { showErrorDetailDialog = false }) {
                        Text(stringResource(R.string.common_close))
                    }
                },
            )
        }
        val capsuleText = when (statusStyle) {
            HeroStatusStyle.Running,
            HeroStatusStyle.VpnExit,
            HeroStatusStyle.VpnUpstream,
            HeroStatusStyle.Stopped,
            -> if (!selectedModeLabel.isNullOrBlank()) "$hintText · $selectedModeLabel" else hintText
            HeroStatusStyle.EndpointBypass, HeroStatusStyle.Busy, HeroStatusStyle.Failed -> hintText
        }
        Box(contentAlignment = Alignment.Center) {
            Crossfade(
                targetState = capsuleText to statusStyle,
                animationSpec = tween(220),
                label = "heroHint",
            ) { (text, style) ->
                val pillClickable = if (canOpenModeMenu) {
                    Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.DropdownList) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            modeMenuExpanded = true
                        }
                } else {
                    Modifier
                }
                when (style) {
                    HeroStatusStyle.Failed -> {
                        // A start failure must not read like an ordinary hint.
                        val failedClickable = if (!errorDetail.isNullOrBlank()) {
                            Modifier
                                .clip(CircleShape)
                                .clickable { showErrorDetailDialog = true }
                        } else {
                            pillClickable
                        }
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge,
                            color = colorScheme.onErrorContainer,
                            maxLines = 1,
                            modifier = Modifier
                                .then(failedClickable)
                                .background(colorScheme.errorContainer, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }

                    HeroStatusStyle.Running,
                    HeroStatusStyle.EndpointBypass,
                    HeroStatusStyle.VpnExit,
                    HeroStatusStyle.VpnUpstream,
                    HeroStatusStyle.Busy,
                    -> {
                        val dotColor = when (style) {
                            HeroStatusStyle.EndpointBypass -> if (!darkTheme) Color(0xFF5EEAD4) else Color(0xFF5CE1E6)
                            HeroStatusStyle.VpnExit -> if (!darkTheme) Color(0xFF60A5FA) else Color(0xFF93C5FD)
                            HeroStatusStyle.VpnUpstream -> if (!darkTheme) Color(0xFFA78BFA) else Color(0xFFC4B5FD)
                            HeroStatusStyle.Running -> if (!darkTheme) Color(0xFF7CF29C) else Color(0xFF6BD58A)
                            else -> Color.White.copy(alpha = 0.85f)
                        }
                        val pillFill = when (style) {
                            HeroStatusStyle.EndpointBypass -> Color(0xFF5CE1E6).copy(alpha = 0.16f)
                            HeroStatusStyle.VpnExit -> Color(0xFF60A5FA).copy(alpha = 0.16f)
                            HeroStatusStyle.VpnUpstream -> Color(0xFFA78BFA).copy(alpha = 0.16f)
                            else -> Color.White.copy(alpha = 0.14f)
                        }
                        val pillBorder = when (style) {
                            HeroStatusStyle.EndpointBypass -> Color(0xFF5CE1E6).copy(alpha = 0.30f)
                            HeroStatusStyle.VpnExit -> Color(0xFF60A5FA).copy(alpha = 0.30f)
                            HeroStatusStyle.VpnUpstream -> Color(0xFFA78BFA).copy(alpha = 0.30f)
                            else -> Color.White.copy(alpha = 0.18f)
                        }
                        val showChevron = style != HeroStatusStyle.Busy && modeOptions.isNotEmpty()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .then(pillClickable)
                                .background(pillFill, CircleShape)
                                .border(0.8.dp, pillBorder, CircleShape)
                                .padding(
                                    start = 12.dp,
                                    end = if (showChevron) 8.dp else 12.dp,
                                    top = 4.dp,
                                    bottom = 4.dp,
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .graphicsLayer {
                                        val pulse = if (reduceMotion) 1f else 0.65f + 0.35f * (0.5f - 0.5f * cos(2.0 * PI * radarState.phase).toFloat())
                                        alpha = pulse
                                    }
                                    .background(dotColor, CircleShape),
                            )
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                            )
                            if (showChevron) {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.72f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    HeroStatusStyle.Stopped -> {
                        val showChevron = modeOptions.isNotEmpty()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .then(pillClickable)
                                .background(Color.White.copy(alpha = 0.11f), CircleShape)
                                .border(0.8.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                .padding(
                                    start = 12.dp,
                                    end = if (showChevron) 8.dp else 12.dp,
                                    top = 4.dp,
                                    bottom = 4.dp,
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(Color.White.copy(alpha = 0.45f), CircleShape),
                            )
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                            )
                            if (showChevron) {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.66f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
            DropdownMenu(
                expanded = modeMenuExpanded,
                onDismissRequest = { modeMenuExpanded = false },
                shape = RoundedCornerShape(16.dp),
            ) {
                modeOptions.forEach { option ->
                    val isSelected = option.mode == selectedMode
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = option.label,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            modeMenuExpanded = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(option.mode)
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        HomeHeroUptimeClock(running = running, busy = busy)

        Spacer(Modifier.height(8.dp))

        val density = LocalDensity.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(radarGestureModifier)
                .onPlaced { coordinates ->
                    zoneCenter = coordinates.positionInParent() +
                        Offset(coordinates.size.width / 2f, coordinates.size.height * 0.48f)
                }
                .onGloballyPositioned { coordinates ->
                    val centerInRoot = coordinates.positionInRoot() +
                        Offset(coordinates.size.width / 2f, coordinates.size.height * 0.48f)
                    val buttonRadiusPx = with(density) { buttonRadius.toPx() }
                    val gutterPx = with(density) { 22.dp.toPx() }
                    val computedOuter = if (isWidePane) {
                        minOf(buttonRadiusPx * 4.70f, coordinates.size.width * 0.54f + gutterPx)
                    } else {
                        minOf(buttonRadiusPx * 4.90f, coordinates.size.width * 0.63f)
                    }.coerceAtLeast(buttonRadiusPx * 2.4f)
                    // The clock sits right above this stage, separated by the 8 dp spacer.
                    val hudBottomInRoot = coordinates.positionInRoot().y - with(density) { 8.dp.toPx() }
                    latestOnRadarGeometryChange(centerInRoot, computedOuter, hudBottomInRoot)
                },
        )
        if (stageBottomBias > 0.dp) Spacer(Modifier.height(stageBottomBias))
        }
    }
}

private const val HeroStateTransitionMillis = 800
private val HeroClockFontSize = 46.sp
private val HeroMinButtonDiameter = 72.dp
private val HeroMaxButtonDiameter = 112.dp
private val HeroVerticalMargin = 16.dp

@Composable
private fun heroHintHeight(): Dp = with(LocalDensity.current) { 20.sp.toDp() } + 8.dp

// Hint (label line + capsule padding), gap, fixed-height clock, gap: everything above the button zone.
@Composable
private fun heroTextBlockHeight(): Dp = heroHintHeight() + with(LocalDensity.current) {
    (HeroClockFontSize * 1.25f).toDp()
} + 4.dp + 8.dp

/** The smallest hero that still shows the hint, the clock, and a minimum-size power button. */
@Composable
internal fun homeHeroMinHeight(): Dp = heroTextBlockHeight() + HeroMinButtonDiameter + 16.dp + HeroVerticalMargin

private enum class HeroStatusStyle { Failed, Busy, Running, EndpointBypass, VpnExit, VpnUpstream, Stopped }

@Composable
private fun HomeHeroUptimeClock(
    running: Boolean,
    busy: Boolean,
) {
    val services = LocalAppServices.current
    val runtimeStatus by services.honkRuntime.status.collectAsState()
    val statusUptimeMillis = remember(runtimeStatus.coreRunning, runtimeStatus.uptimeSec) {
        if (runtimeStatus.coreRunning && runtimeStatus.uptimeSec > 0L) {
            runtimeStatus.uptimeSec * 1_000L
        } else {
            null
        }
    }
    val uptimeBaseElapsedMillis = remember(runtimeStatus.coreRunning, runtimeStatus.uptimeSec) {
        if (statusUptimeMillis != null) SystemClock.elapsedRealtime() else 0L
    }
    val uptimeMillis by produceState(
        initialValue = statusUptimeMillis,
        running,
        statusUptimeMillis,
        uptimeBaseElapsedMillis,
    ) {
        if (!running || statusUptimeMillis == null) {
            value = null
            return@produceState
        }
        while (true) {
            val elapsed = statusUptimeMillis + (SystemClock.elapsedRealtime() - uptimeBaseElapsedMillis).coerceAtLeast(0L)
            value = elapsed
            val nextTickDelay = 1_000L - (elapsed % 1_000L)
            delay(nextTickDelay.coerceAtLeast(50L).milliseconds)
        }
    }

    // Fixed height (scaled with the font size) so swapping the uptime and "Not running" never moves the button.
    val clockHeight = with(LocalDensity.current) { (HeroClockFontSize * 1.25f).toDp() }
    val clockState = when {
        running -> HeroClockState.Running
        busy -> HeroClockState.Pending
        else -> HeroClockState.Stopped
    }
    Crossfade(
        targetState = clockState,
        animationSpec = tween(HeroStateTransitionMillis / 2),
        modifier = Modifier.height(clockHeight),
        label = "heroClock",
    ) { state ->
        Box(modifier = Modifier.height(clockHeight), contentAlignment = Alignment.Center) {
            if (state == HeroClockState.Running) {
                val parts = homeServiceUptimeParts(uptimeMillis) ?: HomeUptimeParts(0L, HomeUnavailableValue)
                val daysText = if (parts.days > 0L) {
                    pluralStringResource(R.plurals.home_uptime_days, parts.days.toInt(), parts.days.toInt())
                } else {
                    null
                }
                val uptimeSemantics = stringResource(
                    R.string.home_service_uptime,
                    if (daysText != null) "$daysText ${parts.clock}" else parts.clock,
                )
                BasicText(
                    text = buildAnnotatedString {
                        if (daysText != null) {
                            withStyle(SpanStyle(fontSize = 20.sp, color = Color.White.copy(alpha = 0.85f))) {
                                append(daysText)
                                append("  ")
                            }
                        }
                        append(parts.clock)
                    },
                    style = heroClockStyle(Color.White),
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = uptimeSemantics },
                )
            } else {
                BasicText(
                    text = "00:00:00",
                    style = heroClockStyle(Color.White.copy(alpha = if (state == HeroClockState.Pending) 0.55f else 0.42f)),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Measures [controls] first at their natural height and gives [hero] exactly the viewport height left above them,
 * so the page fills one screen without clipping. Only when even a minimum-size hero does not fit does the content
 * grow taller than the viewport, and the enclosing scroll container takes over.
 */
@Composable
internal fun HomeHeroAboveControls(
    viewportHeight: Dp,
    modifier: Modifier = Modifier,
    hero: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    val minHeroHeight = homeHeroMinHeight()
    Layout(contents = listOf(hero, controls), modifier = modifier) { (heroMeasurables, controlMeasurables), constraints ->
        val width = constraints.maxWidth
        val controlConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val controlPlaceables = controlMeasurables.map { measurable -> measurable.measure(controlConstraints) }
        val controlsHeight = controlPlaceables.sumOf { placeable -> placeable.height }
        val heroHeight = maxOf(viewportHeight.roundToPx() - controlsHeight, minHeroHeight.roundToPx())
        val heroPlaceables = heroMeasurables.map { measurable -> measurable.measure(Constraints.fixed(width, heroHeight)) }
        layout(width, heroHeight + controlsHeight) {
            heroPlaceables.forEach { placeable -> placeable.place(0, 0) }
            var y = heroHeight
            controlPlaceables.forEach { placeable ->
                placeable.place((width - placeable.width) / 2, y)
                y += placeable.height
            }
        }
    }
}

private enum class HeroClockState { Running, Pending, Stopped }

// Proportional face with tabular figures and slightly tightened tracking: digits stay put without the wide gaps a
// monospace font leaves around the colons.
private fun heroClockStyle(color: Color) = TextStyle(
    color = color,
    fontSize = HeroClockFontSize,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-1.0).sp,
)
private const val HomeSparklineWindow = 40

internal data class HomeGlassCardColors(
    val container: Color,
    val border: Brush,
)

@Composable
internal fun homeGlassCardColors(): HomeGlassCardColors {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    return HomeGlassCardColors(
        container = if (!darkTheme) {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.72f)
        } else {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.60f)
        },
        border = Brush.verticalGradient(
            if (!darkTheme) {
                listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.35f))
            } else {
                listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
            },
        ),
    )
}

@Composable
internal fun HomeStatCard(
    title: String,
    icon: ImageVector,
    badgeColor: Color,
    value: String?,
    unit: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sparkline: (@Composable BoxScope.() -> Unit)? = null,
    footer: (@Composable BoxScope.() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = AsteriskShapeTokens.PageCard
    val hasBottomSlot = sparkline != null || footer != null
    // On the near-white light card the saturated badge hue is too weak for 14 sp text; darken it for the title only.
    val titleColor = colorScheme.onSurfaceVariant
    val glass = homeGlassCardColors()

    // Surface(onClick) merges its descendants, so TalkBack reads "title value unit" exactly once.
    Surface(
        onClick = onClick,
        modifier = modifier
            .border(width = 1.dp, brush = glass.border, shape = shape)
            .semantics { role = Role.Button },
        shape = shape,
        color = glass.container,
    ) {
        // Fill the whole card so the sparkline or footer always sits on the bottom edge of equal-height cards.
        Box(modifier = Modifier.fillMaxSize()) {
            // Without a bottom slot the value sinks to the bottom of the equal-height card (title top, number bottom)
            // instead of hugging the title and leaving the lower half empty.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!hasBottomSlot) Modifier.fillMaxHeight() else Modifier)
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = when {
                            sparkline != null -> 42.dp
                            footer != null -> 34.dp
                            else -> 16.dp
                        },
                    ),
                verticalArrangement = if (!hasBottomSlot) Arrangement.SpaceBetween else Arrangement.Top,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(22.dp),
                        shape = RoundedCornerShape(7.dp),
                        color = badgeColor,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = Color.White,
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(8.dp))

                if (value != null) {
                    val annotated = buildAnnotatedString {
                        append(value)
                        if (!unit.isNullOrEmpty()) {
                            append(" ")
                            withStyle(
                                SpanStyle(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colorScheme.onSurfaceVariant,
                                ),
                            ) {
                                append(unit)
                            }
                        }
                    }
                    BasicText(
                        text = annotated,
                        autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 28.sp),
                        maxLines = 1,
                        style = TextStyle(
                            color = colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                } else {
                    BasicText(
                        text = HomeUnavailableValue,
                        autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 28.sp),
                        maxLines = 1,
                        style = TextStyle(
                            color = colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            sparkline?.invoke(this)
            footer?.invoke(this)
        }
    }
}

@Composable
internal fun HomeStatCardFooter(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
    )
}

@Composable
internal fun HomeStatCard(
    title: String,
    icon: ImageVector,
    badgeColor: Color,
    compactValue: HomeCompactValue?,
    unitSuffix: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sparkline: (@Composable BoxScope.() -> Unit)? = null,
    footer: (@Composable BoxScope.() -> Unit)? = null,
) {
    HomeStatCard(
        title = title,
        icon = icon,
        badgeColor = badgeColor,
        value = compactValue?.number,
        unit = compactValue?.unit?.let { if (unitSuffix != null) "$it$unitSuffix" else it },
        onClick = onClick,
        modifier = modifier,
        sparkline = sparkline,
        footer = footer,
    )
}

@Composable
internal fun HomeSparkline(
    samples: List<Long>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val bufferSize = HomeSparklineWindow + 1
    val visibleSamples = remember(samples) {
        val tail = samples.takeLast(bufferSize)
        if (tail.isEmpty() || tail.size >= bufferSize) {
            tail
        } else {
            List(bufferSize - tail.size) { 0L } + tail
        }
    }
    val windowMax = remember(visibleSamples) { visibleSamples.maxOrNull() ?: 0L }

    val scaleState = remember { mutableLongStateOf(HomeSparklineMinScale) }
    // Glide continuously at constant speed across the measured sample cadence so the curve
    // flows smoothly instead of accelerating, braking, and pausing on every 1s tick.
    val slide = remember { Animatable(0f) }
    var hasInitialSamples by remember { mutableStateOf(false) }
    var lastSampleElapsedMillis by remember { mutableLongStateOf(0L) }
    LaunchedEffect(samples) {
        scaleState.longValue = nextHomeSparklineScale(scaleState.longValue, windowMax)
        val now = SystemClock.elapsedRealtime()
        val measuredDuration = if (lastSampleElapsedMillis > 0L) {
            (now - lastSampleElapsedMillis).toInt().coerceIn(850, 1150)
        } else {
            1000
        }
        lastSampleElapsedMillis = now
        if (!hasInitialSamples) {
            hasInitialSamples = true
            return@LaunchedEffect
        }
        if (!reduceMotion && visibleSamples.size >= 2) {
            slide.snapTo(1f)
            slide.animateTo(0f, tween(measuredDuration, easing = LinearEasing))
        }
    }

    val animatedScale by animateFloatAsState(
        targetValue = scaleState.longValue.toFloat(),
        animationSpec = tween(650, easing = FastOutSlowInEasing),
        label = "sparklineScale",
    )

    val strokePath = remember { Path() }
    val fillPath = remember { Path() }
    val xs = remember { FloatArray(bufferSize) }
    val ys = remember { FloatArray(bufferSize) }
    val secants = remember { FloatArray(bufferSize) }
    val tangents = remember { FloatArray(bufferSize) }

    Canvas(modifier = modifier) {
        val top = 6.dp.toPx()
        // Keep the end dot (6dp radius) clear of the card's bottom border and its 24dp rounded corner.
        val base = size.height - 11.dp.toPx()
        val xStart = 12.dp.toPx()
        val xEnd = size.width - 20.dp.toPx()

        val count = visibleSamples.size.coerceAtMost(bufferSize)
        if (count < 2 || xEnd <= xStart) {
            drawLine(
                color = color.copy(alpha = 0.35f),
                start = Offset(xStart, base),
                end = Offset(xEnd, base),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val currentScale = animatedScale.coerceAtLeast(1f)
        val stepX = (xEnd - xStart) / (HomeSparklineWindow - 1)
        val slideProgress = slide.value.coerceIn(0f, 1f)
        val shift = slideProgress * stepX
        val lastIndex = count - 1
        val spanY = base - top

        for (i in 0 until count) {
            val fraction = (visibleSamples[i].toFloat() / currentScale).coerceIn(0f, 1f)
            xs[i] = xEnd - (lastIndex - i) * stepX + shift
            ys[i] = base - fraction * spanY
        }

        // Fritsch-Carlson monotone cubic Hermite tangents prevent overshoot below the baseline
        // while removing the staircase kinks of horizontal-tangent S-curves.
        for (i in 0 until lastIndex) {
            secants[i] = (ys[i + 1] - ys[i]) / stepX
        }
        tangents[0] = secants[0]
        tangents[lastIndex] = secants[lastIndex - 1]
        for (i in 1 until lastIndex) {
            val dPrev = secants[i - 1]
            val dNext = secants[i]
            tangents[i] = if (dPrev * dNext <= 0f) {
                0f
            } else {
                2f / (1f / dPrev + 1f / dNext)
            }
        }
        for (i in 0 until lastIndex) {
            val d = secants[i]
            if (d == 0f) {
                tangents[i] = 0f
                tangents[i + 1] = 0f
            } else {
                val a = tangents[i] / d
                val b = tangents[i + 1] / d
                val normSq = a * a + b * b
                if (normSq > 9f) {
                    val scale = 3f / kotlin.math.sqrt(normSq)
                    tangents[i] = scale * a * d
                    tangents[i + 1] = scale * b * d
                }
            }
        }

        val thirdStep = stepX / 3f
        strokePath.reset()
        strokePath.moveTo(xs[0], ys[0])
        for (i in 0 until lastIndex) {
            strokePath.cubicTo(
                xs[i] + thirdStep,
                ys[i] + tangents[i] * thirdStep,
                xs[i + 1] - thirdStep,
                ys[i + 1] - tangents[i + 1] * thirdStep,
                xs[i + 1],
                ys[i + 1],
            )
        }

        fillPath.reset()
        fillPath.addPath(strokePath)
        fillPath.lineTo(xs[lastIndex], size.height)
        fillPath.lineTo(xs[0], size.height)
        fillPath.close()

        clipRect(left = xStart, top = 0f, right = xEnd, bottom = size.height) {
            // Fade the area fill towards the card edge so it does not end in a hard block.
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0f)),
                    startY = top,
                    endY = size.height,
                ),
            )
            drawPath(
                path = strokePath,
                color = color,
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // Anchor the glowing endpoint dot horizontally at xEnd and evaluate the exact cubic
        // Hermite height at t = 1 - slideProgress so the dot rides the curve without twitching.
        val t = 1f - slideProgress
        val t2 = t * t
        val t3 = t2 * t
        val h00 = 2f * t3 - 3f * t2 + 1f
        val h10 = t3 - 2f * t2 + t
        val h01 = -2f * t3 + 3f * t2
        val h11 = t3 - t2
        val dotY = (
            h00 * ys[lastIndex - 1] +
                h10 * stepX * tangents[lastIndex - 1] +
                h01 * ys[lastIndex] +
                h11 * stepX * tangents[lastIndex]
            ).coerceIn(top, base)
        val anchorPoint = Offset(xEnd, dotY)
        drawCircle(
            color = Color.White,
            radius = 6.dp.toPx(),
            center = anchorPoint,
        )
        drawCircle(
            color = color,
            radius = 4.2.dp.toPx(),
            center = anchorPoint,
        )
    }
}

@Composable
internal fun HomeActiveOutboundCard(
    label: String,
    protocolLabel: String?,
    exitLocationLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    running: Boolean = true,
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    systemVpnInterface: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()
    val badgeColor by animateColorAsState(
        targetValue = when {
            !running -> colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.16f else 0.12f)
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color(0xFF0E9F8E) else Color(0xFF4FD1C5)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color(0xFF2563EB) else Color(0xFF60A5FA)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color(0xFF7C3AED) else Color(0xFFA78BFA)
            else -> if (!darkTheme) colorScheme.primary else colorScheme.primary.copy(alpha = 0.88f)
        },
        animationSpec = tween(350, easing = FastOutSlowInEasing),
        label = "activeOutboundBadgeColor",
    )
    val badgeIconTint by animateColorAsState(
        targetValue = when {
            !running -> colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color.White else Color(0xFF042F2E)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color.White else Color(0xFF0F172A)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color.White else Color(0xFF1E1B4B)
            else -> if (!darkTheme) Color.White else colorScheme.onPrimary
        },
        animationSpec = tween(350, easing = FastOutSlowInEasing),
        label = "activeOutboundBadgeIconTint",
    )
    val primaryTitle = when (systemVpnMode) {
        HomeSystemVpnMode.EndpointBypass -> if (!systemVpnInterface.isNullOrBlank()) {
            stringResource(R.string.home_vpn_bypass_with_interface, systemVpnInterface)
        } else {
            stringResource(R.string.home_vpn_bypass)
        }
        HomeSystemVpnMode.VpnExit -> if (!systemVpnInterface.isNullOrBlank()) {
            stringResource(R.string.home_vpn_exit_with_interface, systemVpnInterface)
        } else {
            stringResource(R.string.home_vpn_exit)
        }
        HomeSystemVpnMode.VpnUpstream, HomeSystemVpnMode.None -> label
    }
    val baseHeader = stringResource(R.string.home_active_outbound)
    val subtitleText = when (systemVpnMode) {
        HomeSystemVpnMode.EndpointBypass -> if (label != HomeUnavailableValue) {
            "$baseHeader · ${stringResource(R.string.home_vpn_bypass_standby, label)}"
        } else {
            stringResource(R.string.home_active_outbound_bypassed)
        }
        HomeSystemVpnMode.VpnExit -> if (label != HomeUnavailableValue) {
            "$baseHeader · ${stringResource(R.string.home_vpn_exit_via, label)}"
        } else {
            stringResource(R.string.home_active_outbound_vpn_exit)
        }
        HomeSystemVpnMode.VpnUpstream -> {
            val upstreamTag = systemVpnInterface?.takeIf { it.isNotBlank() }?.let {
                stringResource(R.string.home_vpn_upstream_tag, it)
            }
            listOfNotNull(
                baseHeader,
                upstreamTag,
                protocolLabel?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        }
        HomeSystemVpnMode.None -> if (!protocolLabel.isNullOrBlank()) {
            "$baseHeader · $protocolLabel"
        } else {
            baseHeader
        }
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .border(width = 1.dp, brush = glass.border, shape = shape)
            .semantics { role = Role.Button },
        shape = shape,
        color = glass.container,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 50.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(26.dp),
                shape = RoundedCornerShape(8.dp),
                color = badgeColor,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (systemVpnMode != HomeSystemVpnMode.None) Icons.Rounded.VpnLock else Icons.Rounded.Public,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = badgeIconTint,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = primaryTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface.copy(alpha = if (running) 1f else 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AnimatedContent(
                    targetState = exitLocationLabel?.takeIf { it.isNotBlank() },
                    transitionSpec = {
                        fadeIn(tween(220, easing = FastOutSlowInEasing)) togetherWith
                            fadeOut(tween(180, easing = FastOutSlowInEasing))
                    },
                    contentAlignment = Alignment.CenterEnd,
                    label = "activeOutboundExitLocation",
                ) { location ->
                    if (location != null) {
                        Text(
                            text = location,
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
                )
            }
        }
    }
}

@Composable
internal fun HomeInfoStrip(
    resourceText: String,
    runModeText: String,
    runModeDetail: String?,
    onResourceClick: () -> Unit,
    onRunModeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()

    Surface(
        modifier = modifier
            .border(width = 1.dp, brush = glass.border, shape = shape),
        shape = shape,
        color = glass.container,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val resourceLabel = stringResource(R.string.home_monitor_resource)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClick = onResourceClick)
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = resourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = resourceText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp)
                    .background(colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.65f else 0.55f)),
            )

            val runModeTitle = stringResource(R.string.settings_run_mode)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClick = onRunModeClick)
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = runModeTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val runModeDetailStyle = MaterialTheme.typography.labelMedium
                        Text(
                            // The eBPF local data_plane trails the mode in a smaller, muted span and wraps onto the
                            // second line on narrow cells or large font scales.
                            text = buildAnnotatedString {
                                append(runModeText)
                                if (runModeDetail != null) {
                                    withStyle(
                                        SpanStyle(
                                            fontSize = runModeDetailStyle.fontSize,
                                            fontWeight = FontWeight.Normal,
                                            color = colorScheme.onSurfaceVariant,
                                        ),
                                    ) {
                                        append(" · ")
                                        append(runModeDetail)
                                    }
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
                    )
                }
            }
        }
    }
}

@Composable
internal fun homeResourceSummary(monitoringState: HomeMonitoringOverviewState): String {
    if (!monitoringState.serviceRunning) return stringResource(R.string.home_value_unavailable)
    val cpu = monitoringState.resourceCpuPercent
        ?.let { value -> String.format(Locale.ROOT, "%.1f%%", value) }
        ?: stringResource(R.string.home_value_unavailable)
    val memory = monitoringState.resourceMemoryBytes
        ?.toReadableBytes()
        ?: stringResource(R.string.home_value_unavailable)
    return stringResource(R.string.home_resource_summary, cpu, memory)
}

@Composable
internal fun runModeLabel(runMode: Int): String {
    return stringResource(
        when (runMode) {
            RunModeTproxy -> R.string.settings_run_mode_tproxy
            RunModeTun -> R.string.settings_run_mode_tun
            RunModeEbpf -> R.string.settings_run_mode_ebpf
            else -> R.string.settings_run_mode_ebpf
        },
    )
}

// Mirrors runModeLabel: anything that is not TPROXY or TUN runs the eBPF inbound, whose local data_plane is shown.
internal fun runModeDataPlane(runMode: Int, ebpfLocalDataPlane: String): String? =
    if (runMode == RunModeTproxy || runMode == RunModeTun) null else ebpfLocalDataPlane.trim().takeIf(String::isNotEmpty)
