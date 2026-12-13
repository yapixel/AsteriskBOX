// Copyright 2026, Midori contributors
// SPDX-License-Identifier: GPL-3.0

package midori.radar.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal const val RadarStateTransitionMillis = 800

/**
 * Curated open-sky radar echo slots (degrees, 0 = 3 o'clock clockwise) avoiding the 12 o'clock HUD cone.
 */
val HeroRadarBlipAngles: FloatArray = floatArrayOf(322f, 146f, 214f, 36f, 190f)

/**
 * Radial placement fractions (0..1 from core start radius to outer track radius) for each radar echo blip slot.
 */
val HeroRadarBlipFractions: FloatArray = floatArrayOf(0.72f, 0.64f, 0.78f, 0.58f, 0.52f)
private const val HeroRadarBlipAfterglow: Float = 0.24f

/**
 * Sweep angle in degrees for each of the dual counter-rotating orbital tracking arcs.
 */
const val heroRadarArcSweep: Float = 52f

/**
 * Smooth 0.28..1.00 dimming curve centered at 12 o'clock (-90 deg / 270 deg) so bright radar strokes yield
 * cleanly behind an upper HUD status pill and clock.
 */
fun heroRadarHudYield(deg: Float): Float {
    val norm = ((deg + 90f) % 360f + 360f) % 360f
    val dist = minOf(norm, 360f - norm)
    val t = (dist / 44f).coerceIn(0f, 1f)
    val smooth = t * t * (3f - 2f * t)
    return 0.28f + 0.72f * smooth
}

@Stable
data class MidoriRadarFlowLocations(
    val proxyFlows: List<RadarCountryFlow> = emptyList(),
    val exitLatitude: Double? = null,
    val exitLongitude: Double? = null,
)

internal class MidoriRadarFlowBlip(
    val degrees: Float,
    val fraction: Float,
    val haloStrength: Float,
    var visibility: Float,
    var present: Boolean = true,
)

/**
 * Holds animated state for [MidoriRadarField], allowing host HUD elements (such as a pulsing status dot)
 * to synchronize with the radar sweep [phase] without triggering per-frame recompositions.
 */
@Stable
class MidoriRadarState internal constructor(
    internal val activeGlowState: State<Float>,
    internal val ampState: State<Float>,
    internal val burstAnimatable: Animatable<Float, *>,
    internal val tapWaveAnimatable: Animatable<Float, *>,
    private val phaseState: MutableFloatState,
    private val trafficIntensityState: MutableFloatState,
) {
    /** Normalized sweep phase in `[0f, 1f)`. Read inside draw/graphicsLayer scopes to avoid recomposition. */
    var phase: Float
        get() = phaseState.floatValue
        internal set(value) { phaseState.floatValue = value }

    var trafficIntensity: Float
        get() = trafficIntensityState.floatValue
        internal set(value) { trafficIntensityState.floatValue = value }

    internal val flowBlips = LinkedHashMap<Pair<String, String?>, MidoriRadarFlowBlip>()
    internal val fixedBlipVisibility = FloatArray(HeroRadarBlipAngles.size)

    val activeGlow: Float get() = activeGlowState.value
    val amp: Float get() = ampState.value
    val burst: Float get() = burstAnimatable.value
    val tapWave: Float get() = tapWaveAnimatable.value
}

/**
 * Creates and remembers a [MidoriRadarState] driven by connection, traffic, and motion preferences.
 */
@Composable
fun rememberMidoriRadarState(
    running: Boolean,
    busy: Boolean = false,
    reduceMotion: Boolean = false,
    visible: Boolean = true,
    throughputBytesPerSec: () -> Long = { 0L },
    activeConnectionCount: () -> Int = { 0 },
    flowLocations: () -> MidoriRadarFlowLocations = { MidoriRadarFlowLocations() },
    isVpnBypass: Boolean = false,
): MidoriRadarState {
    val activeGlowState = animateFloatAsState(
        targetValue = if (running) 1f else if (busy) 0.72f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(RadarStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroActiveGlow",
    )

    val targetAmp = if (reduceMotion) {
        0f
    } else if (busy) {
        1.35f
    } else if (running && isVpnBypass) {
        0.78f
    } else if (running) {
        1f
    } else {
        0f
    }
    val ampState = animateFloatAsState(
        targetValue = targetAmp,
        animationSpec = if (reduceMotion) snap() else tween(RadarStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "ringAmp",
    )

    val phaseState = rememberSaveable { mutableFloatStateOf(0f) }
    val trafficIntensityState = rememberSaveable { mutableFloatStateOf(0f) }
    var speed by rememberSaveable {
        val idleCycleSeconds = if (isVpnBypass) 4.4f else 3.4f
        mutableFloatStateOf(if (busy) 1f else 1f / idleCycleSeconds)
    }
    val burst = remember { Animatable(0f) }
    val tapWave = remember { Animatable(1f) }
    val state = remember(activeGlowState, ampState, burst, tapWave, phaseState, trafficIntensityState) {
        MidoriRadarState(
            activeGlowState = activeGlowState,
            ampState = ampState,
            burstAnimatable = burst,
            tapWaveAnimatable = tapWave,
            phaseState = phaseState,
            trafficIntensityState = trafficIntensityState,
        )
    }

    val currentRunning by rememberUpdatedState(running)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentBusy by rememberUpdatedState(busy)
    val currentIsVpnBypass by rememberUpdatedState(isVpnBypass)
    val currentThroughput by rememberUpdatedState(throughputBytesPerSec)
    val currentConnectionCount by rememberUpdatedState(activeConnectionCount)
    val currentFlowLocations by rememberUpdatedState(flowLocations)
    val animating by remember {
        derivedStateOf { !currentReduceMotion && (currentRunning || currentBusy || ampState.value > 0.001f) }
    }

    LaunchedEffect(animating, visible) {
        if (!visible) return@LaunchedEffect
        if (!animating) {
            if (!currentRunning && !currentBusy) {
                state.flowBlips.clear()
                state.fixedBlipVisibility.fill(0f)
                state.trafficIntensity = 0f
            }
            return@LaunchedEffect
        }
        var lastNanos = System.nanoTime()
        var lastLocations: MidoriRadarFlowLocations? = null
        var lastWorldMap: MidoriWorldMapData? = null
        while (true) {
            withFrameNanos { frameTimeNanos ->
                if (frameTimeNanos > lastNanos) {
                    val dt = ((frameTimeNanos - lastNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                    lastNanos = frameTimeNanos
                    val throughput = currentThroughput()
                    val targetTrafficIntensity = if (currentRunning && !currentIsVpnBypass && throughput > 0L) {
                        (log10(1.0 + throughput.toDouble() / 1024.0) / 4.2).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    state.trafficIntensity += (targetTrafficIntensity - state.trafficIntensity) * (1f - exp(-dt / 0.5f))
                    val idleCycleSeconds = if (currentIsVpnBypass) 4.4f else 3.4f - 1.2f * state.trafficIntensity
                    val targetSpeed = if (currentBusy) 1f else 1f / idleCycleSeconds
                    speed += (targetSpeed - speed) * (1f - exp(-dt / 0.23f))

                    val locations = currentFlowLocations()
                    val worldMap = MidoriWorldMapRepository.peekCached()
                    if (locations !== lastLocations || worldMap !== lastWorldMap) {
                        lastLocations = locations
                        lastWorldMap = worldMap
                        for (blip in state.flowBlips.values) blip.present = false
                        val exitLatitude = locations.exitLatitude
                        val exitLongitude = locations.exitLongitude
                        if (exitLatitude != null && exitLongitude != null) {
                            val radiansPerDegree = PI / 180.0
                            val originLat = exitLatitude * radiansPerDegree
                            val originSin = sin(originLat)
                            val originCos = cos(originLat)
                            var count = 0
                            for (flow in locations.proxyFlows) {
                                val key = flow.countryCode to flow.city
                                val previous = state.flowBlips[key]
                                if (previous?.present == true) continue
                                val country = worldMap?.byIso?.get(flow.countryCode)
                                val latitude = flow.latitude ?: country?.centerLat ?: continue
                                val longitude = flow.longitude ?: country?.centerLon ?: continue
                                val destLat = latitude * radiansPerDegree
                                val deltaLon = (longitude - exitLongitude) * radiansPerDegree
                                val destSin = sin(destLat)
                                val destCos = cos(destLat)
                                val east = sin(deltaLon) * destCos
                                val north = originCos * destSin - originSin * destCos * cos(deltaLon)
                                val dot = originSin * destSin + originCos * destCos * cos(deltaLon)
                                val angularDistance = atan2(hypot(east, north), dot)
                                state.flowBlips[key] = MidoriRadarFlowBlip(
                                    degrees = (atan2(east, north) / radiansPerDegree).toFloat() - 90f,
                                    fraction = (0.30f + 0.62f * sqrt(angularDistance / PI).toFloat()).coerceIn(0.52f, 0.82f),
                                    haloStrength = 0.78f + 0.22f * flow.weight,
                                    visibility = previous?.visibility ?: 0f,
                                )
                                if (++count == 8) break
                            }
                        }
                    }

                    val fadeStep = dt / 0.4f
                    var hasPresentFlow = false
                    val blips = state.flowBlips.values.iterator()
                    while (blips.hasNext()) {
                        val blip = blips.next()
                        if (blip.present) {
                            hasPresentFlow = true
                            blip.visibility = (blip.visibility + fadeStep).coerceAtMost(1f)
                        } else {
                            blip.visibility -= fadeStep
                            if (blip.visibility <= 0f) blips.remove()
                        }
                    }

                    val blipCount = if (currentRunning && !hasPresentFlow) {
                        val connectionCount = currentConnectionCount()
                        when {
                            connectionCount <= 0 -> 0
                            connectionCount <= 2 -> 1
                            connectionCount <= 6 -> 2
                            connectionCount <= 16 -> 3
                            connectionCount <= 35 -> 4
                            else -> HeroRadarBlipAngles.size
                        }
                    } else {
                        0
                    }
                    for (b in state.fixedBlipVisibility.indices) {
                        val visibility = state.fixedBlipVisibility[b]
                        state.fixedBlipVisibility[b] = if (b < blipCount) {
                            (visibility + fadeStep).coerceAtMost(1f)
                        } else {
                            (visibility - fadeStep).coerceAtLeast(0f)
                        }
                    }

                    state.phase = (state.phase + dt * speed) % 1f
                }
            }
        }
    }

    // Launch a subtle lock-in expansion pulse when the service transitions from stopped to running.
    var previousRunning by remember { mutableStateOf(running) }
    LaunchedEffect(running, reduceMotion) {
        if (!running || reduceMotion) {
            burst.snapTo(0f)
            tapWave.snapTo(1f)
        } else if (!previousRunning) {
            launch {
                burst.snapTo(0.85f)
                burst.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 320f))
            }
            launch {
                tapWave.snapTo(0f)
                tapWave.animateTo(1f, tween(760, easing = FastOutSlowInEasing))
            }
        }
        previousRunning = running
    }

    return state
}

/**
 * Monumental, unboxed Midori radar visual field combining expansive concentric breathing shells, a conical
 * scanner sweep, HUD-yielding 24-tick orbital compass dial, phosphor echo blips, counter-rotating tracking arcs,
 * dual outward sonar waves, translucent crosshair, and tactile lock-in pulse.
 */
@Composable
fun MidoriRadarField(
    running: Boolean,
    centerOffset: Offset,
    buttonRadius: Dp,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    darkTheme: Boolean = false,
    reduceMotion: Boolean = false,
    visible: Boolean = true,
    isWidePane: Boolean = false,
    throughputBytesPerSec: () -> Long = { 0L },
    activeConnectionCount: () -> Int = { 0 },
    flowLocations: () -> MidoriRadarFlowLocations = { MidoriRadarFlowLocations() },
    isVpnBypass: Boolean = false,
    radarDimFraction: () -> Float = { 0f },
    blipTint: Color = if (!darkTheme) Color(0xFFD8FFF0) else Color(0xFF9DF7D2),
    state: MidoriRadarState = rememberMidoriRadarState(
        running = running,
        busy = busy,
        reduceMotion = reduceMotion,
        visible = visible,
        throughputBytesPerSec = throughputBytesPerSec,
        activeConnectionCount = activeConnectionCount,
        flowLocations = flowLocations,
        isVpnBypass = isVpnBypass,
    ),
) {
    Canvas(modifier = modifier) {
        if (centerOffset.isUnspecified) return@Canvas
        val buttonRadiusPx = buttonRadius.toPx()

        // Expansive, unboxed radii rising gracefully behind the top HUD and dipping behind the lower glass bar;
        // in wide split-pane mode the outer horizon feathers out cleanly within the 24 dp column gutter.
        val outerRadius = if (isWidePane) {
            minOf(buttonRadiusPx * 4.70f, size.width * 0.54f + 22.dp.toPx())
        } else {
            minOf(buttonRadiusPx * 4.90f, size.width * 0.63f)
        }.coerceAtLeast(buttonRadiusPx * 2.4f)
        val midRadius = minOf(buttonRadiusPx * 2.88f, outerRadius * 0.63f)
            .coerceAtLeast(buttonRadiusPx * 1.72f)
        val innerRadius = minOf(buttonRadiusPx * 1.56f, midRadius * 0.68f)
            .coerceAtLeast(buttonRadiusPx * 1.25f)

        val activeGlow = state.activeGlow
        val amp = state.amp
        val phase = state.phase
        val trafficIntensity = state.trafficIntensity
        val burstValue = state.burst
        val tapProgress = state.tapWave

        val dim = 1f - radarDimFraction() * 0.62f
        val glowPresence = (0.48f + 0.52f * activeGlow) * dim
        val radarPresence = minOf(1f, amp) * dim
        val coreStartRadius = 12.dp.toPx()

        // 1. Soft atmospheric ambient bloom behind the radar core.
        val bloomAlpha = (if (!darkTheme) 0.18f else 0.12f) * (0.30f + 0.70f * activeGlow) * dim
        if (bloomAlpha > 0.002f) {
            val bloomRadius = outerRadius * 1.04f
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = bloomAlpha),
                    0.48f to Color.White.copy(alpha = bloomAlpha * 0.34f),
                    1.00f to Color.Transparent,
                    center = centerOffset,
                    radius = bloomRadius,
                ),
                radius = bloomRadius,
                center = centerOffset,
            )
        }

        // 2. Three distinct yet silky concentric breathing radar shells (outer -> mid -> inner).
        val wOuter = 0.5f - 0.5f * cos(2.0 * PI * (phase - 0.30f)).toFloat()
        val rOuter = outerRadius * (1f + amp * 0.028f * wOuter + burstValue * 0.014f)
        val outerAlphaMul = (1f - amp * 0.18f * wOuter).coerceIn(0f, 1f) * glowPresence
        val outerInnerAlpha = (if (!darkTheme) 0.060f else 0.036f) * outerAlphaMul
        val outerEdgeAlpha = (if (!darkTheme) 0.165f else 0.100f) * outerAlphaMul
        if (rOuter > 0f && outerEdgeAlpha > 0.001f) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = outerInnerAlpha),
                    0.60f to Color.White.copy(alpha = outerEdgeAlpha * 0.65f),
                    0.88f to Color.White.copy(alpha = outerEdgeAlpha),
                    0.96f to Color.White.copy(alpha = outerEdgeAlpha * 0.35f),
                    1.00f to Color.Transparent,
                    center = centerOffset,
                    radius = rOuter,
                ),
                radius = rOuter,
                center = centerOffset,
            )
        }

        val wMid = 0.5f - 0.5f * cos(2.0 * PI * (phase - 0.15f)).toFloat()
        val rMid = midRadius * (1f + amp * 0.024f * wMid + burstValue * 0.024f)
        val midAlphaMul = (1f - amp * 0.20f * wMid).coerceIn(0f, 1f) * glowPresence
        val midInnerAlpha = (if (!darkTheme) 0.078f else 0.048f) * midAlphaMul
        val midEdgeAlpha = (if (!darkTheme) 0.195f else 0.118f) * midAlphaMul
        if (rMid > 0f && midEdgeAlpha > 0.001f) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = midInnerAlpha),
                    0.65f to Color.White.copy(alpha = midEdgeAlpha * 0.72f),
                    0.97f to Color.White.copy(alpha = midEdgeAlpha),
                    1.00f to Color.Transparent,
                    center = centerOffset,
                    radius = rMid,
                ),
                radius = rMid,
                center = centerOffset,
            )
        }

        val wInner = 0.5f - 0.5f * cos(2.0 * PI * phase).toFloat()
        val rInner = innerRadius * (1f + amp * 0.018f * wInner + burstValue * 0.032f)
        val innerAlphaMul = (1f - amp * 0.18f * wInner).coerceIn(0f, 1f) * glowPresence
        val innerCoreAlpha = (if (!darkTheme) 0.105f else 0.068f) * innerAlphaMul * 0.74f
        val innerEdgeAlpha = (if (!darkTheme) 0.235f else 0.150f) * innerAlphaMul
        if (rInner > 0f && innerEdgeAlpha > 0.001f) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = innerCoreAlpha),
                    0.68f to Color.White.copy(alpha = innerEdgeAlpha * 0.72f),
                    0.96f to Color.White.copy(alpha = innerEdgeAlpha),
                    1.00f to Color.Transparent,
                    center = centerOffset,
                    radius = rInner,
                ),
                radius = rInner,
                center = centerOffset,
            )
        }

        // 3. Conical radar scanner sweep inside the outer track, paired with a HUD-yielding orbital track
        // that softly parts behind the 12 o'clock status pill and uptime clock.
        val trackRadius = outerRadius * 0.85f
        val beamDegrees = phase * 360f - 90f
        val trafficBoost = 1f + 0.18f * trafficIntensity
        if (radarPresence > 0.005f) {
            val sweepPeakAlpha = (if (!darkTheme) 0.19f else 0.13f) * radarPresence * trafficBoost
            val sweepBrush = Brush.sweepGradient(
                0.000f to Color.Transparent,
                0.770f to Color.Transparent,
                0.880f to Color.White.copy(alpha = sweepPeakAlpha * 0.28f),
                0.965f to Color.White.copy(alpha = sweepPeakAlpha * 0.72f),
                0.996f to Color.White.copy(alpha = sweepPeakAlpha),
                1.000f to Color.Transparent,
                center = centerOffset,
            )
            rotate(degrees = beamDegrees, pivot = centerOffset) {
                drawCircle(
                    brush = sweepBrush,
                    radius = trackRadius,
                    center = centerOffset,
                )
            }
        }
        val trackBaseAlpha = (if (!darkTheme) 0.17f else 0.11f) * glowPresence
        val trackBrush = Brush.sweepGradient(
            0.00f to Color.White.copy(alpha = trackBaseAlpha),
            0.65f to Color.White.copy(alpha = trackBaseAlpha),
            0.75f to Color.White.copy(alpha = trackBaseAlpha * 0.22f),
            0.85f to Color.White.copy(alpha = trackBaseAlpha),
            1.00f to Color.White.copy(alpha = trackBaseAlpha),
            center = centerOffset,
        )
        drawCircle(
            brush = trackBrush,
            radius = trackRadius,
            center = centerOffset,
            style = Stroke(width = 1.dp.toPx()),
        )

        // 4. Precision 24-tick orbital compass dial around the middle ring: softly dims at 12 o'clock behind
        // the uptime digits and lights up dynamically as the radar sweep passes over each tick.
        val dialRadius = rMid
        val leadDeg = ((beamDegrees % 360f) + 360f) % 360f
        if (dialRadius > buttonRadiusPx * 1.25f) {
            val tickStroke = 1.1.dp.toPx()
            val majorStroke = 1.6.dp.toPx()
            val majorLen = 6.dp.toPx()
            val minorLen = 3.2.dp.toPx()
            val baseTickAlpha = (if (!darkTheme) 0.22f else 0.14f) * glowPresence +
                (if (!darkTheme) 0.12f else 0.08f) * radarPresence
            for (t in 0 until 24) {
                val tickDeg = t * 15.0
                val rad = tickDeg * (PI / 180.0)
                val ca = cos(rad).toFloat()
                val sa = sin(rad).toFloat()
                val isMajor = t % 6 == 0
                val len = if (isMajor) majorLen else minorLen
                val behind = (((leadDeg - tickDeg.toFloat()) % 360f) + 360f) % 360f
                val sweepBoost = if (radarPresence > 0.005f && behind < 84f) {
                    val u = 1f - behind / 84f
                    (if (!darkTheme) 0.44f else 0.34f) * u * u * radarPresence
                } else {
                    0f
                }
                val hudYield = heroRadarHudYield(tickDeg.toFloat())
                val tickAlpha = ((baseTickAlpha * (if (isMajor) 1.55f else 1.0f) + sweepBoost) * hudYield)
                    .coerceIn(0f, 0.95f)
                val r0 = dialRadius - len * 0.5f
                val r1 = dialRadius + len * 0.5f
                drawLine(
                    color = Color.White.copy(alpha = tickAlpha),
                    start = Offset(centerOffset.x + ca * r0, centerOffset.y + sa * r0),
                    end = Offset(centerOffset.x + ca * r1, centerOffset.y + sa * r1),
                    strokeWidth = if (isMajor) majorStroke else tickStroke,
                    cap = StrokeCap.Round,
                )
            }
        }

        // 5. Phosphor radar echo blips mapped to real directional proxy flows (with fallback slots).
        if (radarPresence > 0.01f) {
            val blipHaloRadius = 7.5.dp.toPx()
            val blipCoreRadius = 2.2.dp.toPx()
            fun drawBlip(deg: Float, fraction: Float, visibility: Float, haloStrength: Float) {
                val behind = (((leadDeg - deg) % 360f) + 360f) % 360f
                val attack = (behind / 10f).coerceIn(0f, 1f)
                val decay = if (behind < 200f) (1f - behind / 200f).toDouble().pow(2.1).toFloat() else 0f
                // Phosphor afterglow keeps every echo faintly visible between sweeps.
                val blipIntensity = maxOf(attack * decay, HeroRadarBlipAfterglow) * radarPresence
                if (blipIntensity > 0.015f) {
                    val rad = deg * (PI / 180.0)
                    val dist = coreStartRadius + fraction * (trackRadius - coreStartRadius)
                    val pos = Offset(
                        centerOffset.x + cos(rad).toFloat() * dist,
                        centerOffset.y + sin(rad).toFloat() * dist,
                    )
                    val hudClearance = 0.55f + 0.45f * ((heroRadarHudYield(deg) - 0.28f) / 0.72f)
                    val alpha = blipIntensity * visibility * hudClearance
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to blipTint.copy(alpha = (if (!darkTheme) 0.42f else 0.34f) * alpha * haloStrength),
                            1.0f to Color.Transparent,
                            center = pos,
                            radius = blipHaloRadius,
                        ),
                        radius = blipHaloRadius,
                        center = pos,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = (if (!darkTheme) 0.88f else 0.80f) * alpha),
                        radius = blipCoreRadius,
                        center = pos,
                    )
                }
            }
            for (b in state.fixedBlipVisibility.indices) {
                val visibility = state.fixedBlipVisibility[b]
                if (visibility > 0f) {
                    drawBlip(HeroRadarBlipAngles[b], HeroRadarBlipFractions[b], visibility, 1f)
                }
            }
            for (blip in state.flowBlips.values) {
                if (blip.visibility > 0f) {
                    drawBlip(blip.degrees, blip.fraction, blip.visibility, blip.haloStrength)
                }
            }
        }

        // 6. Dual counter-rotating tracking arcs gliding along the outer track, softening as they pass 12 o'clock.
        val orbitBaseAlpha = (if (!darkTheme) 0.48f else 0.32f) * radarPresence
        if (orbitBaseAlpha > 0.005f) {
            val orbitTopLeft = Offset(centerOffset.x - trackRadius, centerOffset.y - trackRadius)
            val orbitSize = Size(trackRadius * 2f, trackRadius * 2f)
            val arcStroke = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round)
            val baseAngle = -phase * 180f - 90f
            val alphaA = orbitBaseAlpha * heroRadarHudYield(baseAngle + heroRadarArcSweep * 0.5f)
            val alphaB = orbitBaseAlpha * heroRadarHudYield(baseAngle + 180f + heroRadarArcSweep * 0.5f)
            drawArc(
                color = Color.White.copy(alpha = alphaA),
                startAngle = baseAngle,
                sweepAngle = heroRadarArcSweep,
                useCenter = false,
                topLeft = orbitTopLeft,
                size = orbitSize,
                style = arcStroke,
            )
            drawArc(
                color = Color.White.copy(alpha = alphaB),
                startAngle = baseAngle + 180f,
                sweepAngle = heroRadarArcSweep,
                useCenter = false,
                topLeft = orbitTopLeft,
                size = orbitSize,
                style = arcStroke,
            )
        }

        // 7. Dual outward sonar radar waves dissolving softly before the outer horizon.
        if (radarPresence > 0.005f) {
            val rippleBaseColor = if (!darkTheme) Color.White.copy(alpha = 0.68f) else Color.White.copy(alpha = 0.42f)
            val rippleEnd = trackRadius * 1.04f
            val rippleStroke = Stroke(width = 1.5.dp.toPx())
            for (k in 0..1) {
                val q = (phase + k * 0.5f) % 1f
                val easeOut = 1f - (1f - q) * (1f - q) * (1f - q)
                val rippleRadius = coreStartRadius + easeOut * (rippleEnd - coreStartRadius)
                val fadeIn = (q / 0.14f).coerceIn(0f, 1f).let { t -> t * t * (3f - 2f * t) }
                val rippleAlpha = (radarPresence * 0.56f * trafficBoost * fadeIn * (1f - q).toDouble().pow(1.4).toFloat())
                    .coerceIn(0f, 1f)
                if (rippleAlpha > 0.002f && rippleRadius > 0f) {
                    drawCircle(
                        color = rippleBaseColor.copy(alpha = rippleBaseColor.alpha * rippleAlpha),
                        radius = rippleRadius,
                        center = centerOffset,
                        style = rippleStroke,
                    )
                }
            }
        }

        // 8. Translucent radar crosshair framing the centered exit beacon.
        val crossInner = 12.dp.toPx()
        val crossOuter = (innerRadius * 0.48f).coerceAtLeast(crossInner + 8.dp.toPx())
        val crossAlpha = (if (running) 0.24f else 0.13f) * glowPresence
        for (a in 0 until 4) {
            val rad = a * (PI / 2.0)
            val ca = cos(rad).toFloat()
            val sa = sin(rad).toFloat()
            drawLine(
                color = Color.White.copy(alpha = crossAlpha),
                start = Offset(centerOffset.x + ca * crossInner, centerOffset.y + sa * crossInner),
                end = Offset(centerOffset.x + ca * crossOuter, centerOffset.y + sa * crossOuter),
                strokeWidth = 0.9.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        // 9. Tactile one-shot radar pulse launched when tapping or locking into running state.
        if (tapProgress < 0.999f) {
            val tapRadius = coreStartRadius + tapProgress * (trackRadius * 0.92f - coreStartRadius)
            val tapAlpha = (if (!darkTheme) 0.58f else 0.40f) * (1f - tapProgress) * (1f - tapProgress)
            if (tapAlpha > 0.002f && tapRadius > 0f) {
                drawCircle(
                    color = Color.White.copy(alpha = tapAlpha),
                    radius = tapRadius,
                    center = centerOffset,
                    style = Stroke(width = (2.2f - 1.2f * tapProgress).dp.toPx()),
                )
            }
        }
    }
}
