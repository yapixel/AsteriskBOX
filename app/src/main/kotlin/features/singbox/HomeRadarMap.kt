// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import android.content.Context
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.R
import features.home.HomeProxyCountryFlow
import features.home.HomeSystemVpnMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.isInDarkTheme
import ui.theme.LocalReduceMotion
import java.io.BufferedInputStream
import java.io.DataInputStream
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal class HomeCountryVector(
    val iso: String,
    val centerLat: Float,
    val centerLon: Float,
    val preferredZoom: Float,
    /** Interleaved [lat0, lon0, lat1, lon1, ...] rings in degrees. */
    val rings: Array<FloatArray>,
)

internal class HomeWorldMapData(
    val countries: List<HomeCountryVector>,
    val byIso: Map<String, HomeCountryVector>,
)

internal object HomeWorldMapRepository {
    @Volatile
    private var cached: HomeWorldMapData? = null

    fun peekCached(): HomeWorldMapData? = cached

    suspend fun load(context: Context): HomeWorldMapData {
        cached?.let { return it }
        val appContext = context.applicationContext
        val loaded = withContext(Dispatchers.IO) {
            cached?.let { return@withContext it }
            DataInputStream(BufferedInputStream(appContext.resources.openRawResource(R.raw.world_map))).use { input ->
                val count = input.readShort().toInt()
                val countries = ArrayList<HomeCountryVector>(count)
                val byIso = HashMap<String, HomeCountryVector>(count * 2)
                val isoBytes = ByteArray(2)
                repeat(count) {
                    input.readFully(isoBytes)
                    val iso = String(isoBytes, Charsets.US_ASCII)
                    val centerLat = input.readShort() / 100f
                    val centerLon = input.readShort() / 100f
                    val preferredZoom = input.readShort() / 100f
                    val ringCount = input.readShort().toInt()
                    val rings = Array(ringCount) {
                        val ptCount = input.readShort().toInt()
                        FloatArray(ptCount * 2).also { coords ->
                            for (i in 0 until ptCount) {
                                coords[i * 2] = input.readShort() / 100f
                                coords[i * 2 + 1] = input.readShort() / 100f
                            }
                        }
                    }
                    val entry = HomeCountryVector(
                        iso = iso,
                        centerLat = centerLat,
                        centerLon = centerLon,
                        preferredZoom = preferredZoom,
                        rings = rings,
                    )
                    countries += entry
                    byIso[iso] = entry
                }
                HomeWorldMapData(countries, byIso)
            }
        }
        cached = loaded
        return loaded
    }
}

@Composable
internal fun rememberHomeWorldMapData(context: Context): HomeWorldMapData? =
    produceState<HomeWorldMapData?>(
        initialValue = HomeWorldMapRepository.peekCached(),
        key1 = context.applicationContext,
    ) {
        if (value == null) {
            value = HomeWorldMapRepository.load(context)
        }
    }.value

/**
 * Interactive drag controller for [HomeRadarMapBackdrop]. Dragging pans the azimuthal
 * projection across the globe while gently zooming out so trans-continental flow arcs
 * come into view; releasing springs smoothly back to the active exit location.
 */
internal class HomeRadarMapCameraController {
    var isDragging by mutableStateOf(false)
        private set
    var dragLat by mutableFloatStateOf(0f)
        private set
    var dragLon by mutableFloatStateOf(0f)
        private set
    internal var currentZoomProvider: () -> Float = { 2.5f }
    internal var animatedCenterProvider: () -> Pair<Float, Float> = { 0f to 0f }
    internal val currentCenterProvider: () -> Pair<Float, Float> = {
        if (isDragging) dragLat to dragLon else animatedCenterProvider()
    }

    fun startDrag() {
        val (lat, lon) = currentCenterProvider()
        dragLat = lat
        dragLon = lon
        isDragging = true
    }

    fun dragBy(dxPx: Float, dyPx: Float) {
        if (!isDragging) return
        val zoom = currentZoomProvider().coerceAtLeast(0.85f)
        val degPerPx = 0.22f / (zoom * 0.55f).coerceAtLeast(0.65f)
        val cosLat = cos(dragLat * DEG_TO_RAD).coerceAtLeast(0.32f)
        dragLon = wrapLongitude(dragLon - (dxPx * degPerPx) / cosLat)
        dragLat = (dragLat + dyPx * degPerPx).coerceIn(-72f, 72f)
    }

    fun endDrag() {
        isDragging = false
    }
}

@Composable
internal fun rememberHomeRadarMapCameraController(): HomeRadarMapCameraController =
    remember { HomeRadarMapCameraController() }

private fun wrapLongitude(lon: Float): Float = ((lon + 180f) % 360f + 360f) % 360f - 180f

/**
 * Full-bleed vector map backdrop drawn directly over [HomeHeroBackground] so coastlines extend
 * seamlessly behind the transparent status bar without any circular edge cut-off.
 * Also renders animated directional geodesic flow arcs for active proxied connections.
 */
@Composable
internal fun HomeRadarMapBackdrop(
    centerOffset: () -> Offset,
    outerRadiusPx: () -> Float,
    hudBottomY: () -> Float = { Float.NaN },
    running: Boolean,
    systemVpnMode: HomeSystemVpnMode,
    exitCountryCode: String?,
    exitLatitude: Double?,
    exitLongitude: Double?,
    proxyFlows: List<HomeProxyCountryFlow> = emptyList(),
    cameraController: HomeRadarMapCameraController? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val reduceMotion = LocalReduceMotion.current
    val worldMapData = rememberHomeWorldMapData(context)
    val activeCountryVector = remember(worldMapData, exitCountryCode) {
        exitCountryCode?.let { code -> worldMapData?.byIso?.get(code) }
    }
    val originLatResolved = exitLatitude?.toFloat() ?: activeCountryVector?.centerLat
    val originLonResolved = exitLongitude?.toFloat() ?: activeCountryVector?.centerLon
    val visibleFlows = remember(running, proxyFlows, exitCountryCode, worldMapData) {
        if (!running || worldMapData == null || exitCountryCode == null || proxyFlows.isEmpty()) {
            emptyList()
        } else {
            proxyFlows.filter { flow -> worldMapData.byIso[flow.countryCode] != null }
        }
    }
    val mapCache = remember { HomeRadarMapCache() }
    val mapAlpha by animateFloatAsState(
        targetValue = if (activeCountryVector != null) 1f else 0f,
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "heroMapAlpha",
    )
    val isDragging = cameraController?.isDragging == true
    val dragExploreFraction by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "heroMapDragExplore",
    )
    val targetLat = originLatResolved
    val targetLon = originLonResolved
    val targetZoom = activeCountryVector?.preferredZoom ?: 3.2f
    val camLatAnim = remember { Animatable(targetLat ?: 0f) }
    val camLonAnim = remember { Animatable(targetLon ?: 0f) }
    val camZoomAnim = remember { Animatable(targetZoom) }
    var hasMapTarget by remember { mutableStateOf(targetLat != null && targetLon != null) }
    var wasDragging by remember(cameraController) { mutableStateOf(false) }

    if (cameraController != null) {
        cameraController.currentZoomProvider = { camZoomAnim.value }
        cameraController.animatedCenterProvider = { camLatAnim.value to camLonAnim.value }
    }

    LaunchedEffect(isDragging) {
        if (isDragging) {
            camZoomAnim.animateTo(
                targetValue = 1.18f,
                animationSpec = tween(320, easing = FastOutSlowInEasing),
            )
        }
    }

    LaunchedEffect(isDragging, activeCountryVector, targetLat, targetLon, reduceMotion) {
        if (isDragging) {
            wasDragging = true
            return@LaunchedEffect
        }
        if (wasDragging && cameraController != null) {
            camLatAnim.snapTo(cameraController.dragLat)
            camLonAnim.snapTo(cameraController.dragLon)
            wasDragging = false
        }
        val lat = targetLat ?: return@LaunchedEffect
        val lon = targetLon ?: return@LaunchedEffect
        val zoom = activeCountryVector?.preferredZoom ?: return@LaunchedEffect
        if (!hasMapTarget || reduceMotion) {
            hasMapTarget = true
            camLatAnim.snapTo(lat)
            camLonAnim.snapTo(lon)
            camZoomAnim.snapTo(zoom)
            return@LaunchedEffect
        }
        val dLon = ((lon - camLonAnim.value + 540f) % 360f) - 180f
        val destLon = camLonAnim.value + dLon
        val springSpec = spring<Float>(dampingRatio = 0.80f, stiffness = 175f)
        coroutineScope {
            launch { camLatAnim.animateTo(lat, springSpec) }
            launch { camLonAnim.animateTo(destLon, springSpec) }
            launch { camZoomAnim.animateTo(zoom, springSpec) }
        }
        camLonAnim.snapTo(wrapLongitude(camLonAnim.value))
    }

    // Only tick the comet animation clock when there are active proxied flows and motion is allowed.
    var flowClockMillis by remember { mutableLongStateOf(0L) }
    val animateFlows = running && visibleFlows.isNotEmpty() && !reduceMotion && mapAlpha > 0.05f
    LaunchedEffect(animateFlows) {
        if (!animateFlows) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { nowNanos ->
                flowClockMillis = (nowNanos - startNanos) / 1_000_000L
            }
        }
    }

    Spacer(
        modifier = modifier.drawBehind {
            val center = centerOffset()
            val radius = outerRadiusPx()
            if (center.isUnspecified || radius <= 0f) return@drawBehind
            val world = worldMapData ?: return@drawBehind
            val active = activeCountryVector ?: return@drawBehind
            val originLat = exitLatitude?.toFloat() ?: active.centerLat
            val originLon = exitLongitude?.toFloat() ?: active.centerLon
            val draggingCamera = cameraController?.takeIf { it.isDragging }
            val beaconOffset = mapCache.draw(
                scope = this,
                world = world,
                activeIso = active.iso,
                camLat = draggingCamera?.dragLat ?: camLatAnim.value,
                camLon = draggingCamera?.dragLon ?: camLonAnim.value,
                zoom = camZoomAnim.value,
                exitLat = originLat,
                exitLon = originLon,
                centerOffset = center,
                outerRadius = radius,
                hudBottomY = hudBottomY(),
                mapAlpha = mapAlpha,
                running = running,
                darkTheme = darkTheme,
                systemVpnMode = systemVpnMode,
                primaryColor = colorScheme.primary,
                proxyFlows = visibleFlows,
                flowClockMillis = flowClockMillis,
                dragExploreFraction = dragExploreFraction,
                reduceMotion = reduceMotion,
            )
            if (beaconOffset != null && mapAlpha > 0.05f) {
                val pinColor = when {
                    systemVpnMode == HomeSystemVpnMode.EndpointBypass -> Color(0xFF5EEAD4)
                    systemVpnMode == HomeSystemVpnMode.VpnExit -> Color(0xFF60A5FA)
                    systemVpnMode == HomeSystemVpnMode.VpnUpstream -> Color(0xFFA78BFA)
                    running -> if (!darkTheme) colorScheme.primary else Color(0xFF7CF29C)
                    else -> Color.White
                }
                drawCircle(
                    color = pinColor.copy(alpha = (if (running) 0.56f else 0.26f) * mapAlpha),
                    radius = 10.dp.toPx(),
                    center = beaconOffset,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = (if (running) 0.92f else 0.58f) * mapAlpha),
                    radius = 3.dp.toPx(),
                    center = beaconOffset,
                )
            }
        },
    )
}

private class CachedFlowArc(
    val countryCode: String,
    val city: String?,
    val connectionCount: Int,
    val weight: Float,
    val outboundDominant: Boolean,
    val path: Path,
    val xs: FloatArray,
    val ys: FloatArray,
    val ts: FloatArray,
    val pointCount: Int,
    val endOffset: Offset?,
    // Destination next to the exit: no arc is drawn, only its label next to the exit pin.
    val local: Boolean = false,
)

private class PlacedFlowLabel {
    val rect = RectF()
    var text = ""
    var countryCode = ""
    var cityShown = false
    var anchor = Offset.Zero
    var hotColor = Color.Unspecified
    var alpha = 0f
    var local = false
    val mergedTexts = ArrayList<String>(4)
}

private const val MaxStackedFlowLabelLines = 4

/**
 * Reuses projected Compose [Path] geometry across 60fps radar sweep and flow comet frames
 * whenever the camera, viewport size, and active destination set stay unchanged.
 */
internal class HomeRadarMapCache {
    private val graticulePath = Path()
    private val neighborPath = Path()
    private val destCountryPath = Path()
    private val activeCountryPath = Path()
    private val cometPath = Path()
    private val layerPaint = Paint()
    private val labelTextPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val placedLabels = ArrayList<PlacedFlowLabel>(10)
    private val labelRect = RectF()
    private val mergedLabelText = StringBuilder()
    private val mergedCountryCodes = ArrayList<String>(8)

    private var cachedLatQ = Int.MIN_VALUE
    private var cachedLonQ = Int.MIN_VALUE
    private var cachedZoomQ = Int.MIN_VALUE
    private var cachedRadQ = Int.MIN_VALUE
    private var cachedActiveIso: String? = null
    private var cachedCityLatQ = Int.MIN_VALUE
    private var cachedCityLonQ = Int.MIN_VALUE
    private var cachedProxyFlows: List<HomeProxyCountryFlow>? = null
    private var cachedBeaconOffset: Offset? = null
    private var cachedHasActivePath = false
    private var cachedHasDestPath = false
    private var cachedArcs: List<CachedFlowArc> = emptyList()

    private var clipBufA = FloatArray(512 * 3)
    private var clipBufB = FloatArray(512 * 3)

    fun draw(
        scope: DrawScope,
        world: HomeWorldMapData,
        activeIso: String,
        camLat: Float,
        camLon: Float,
        zoom: Float,
        exitLat: Float,
        exitLon: Float,
        centerOffset: Offset,
        outerRadius: Float,
        hudBottomY: Float,
        mapAlpha: Float,
        running: Boolean,
        darkTheme: Boolean,
        systemVpnMode: HomeSystemVpnMode,
        primaryColor: Color,
        proxyFlows: List<HomeProxyCountryFlow>,
        flowClockMillis: Long,
        dragExploreFraction: Float,
        reduceMotion: Boolean,
    ): Offset? {
        if (mapAlpha <= 0.005f) return null
        val trackRadius = outerRadius * 0.85f
        val mapRadius = trackRadius * 1.18f

        val latQ = (camLat * 50f).roundToInt()
        val lonQ = (camLon * 50f).roundToInt()
        val zoomQ = (zoom * 100f).roundToInt()
        val radQ = mapRadius.roundToInt()
        val cityLatQ = (exitLat * 50f).roundToInt()
        val cityLonQ = (exitLon * 50f).roundToInt()
        val flowsChanged = proxyFlows !== cachedProxyFlows && proxyFlows != cachedProxyFlows

        if (
            latQ != cachedLatQ ||
            lonQ != cachedLonQ ||
            zoomQ != cachedZoomQ ||
            radQ != cachedRadQ ||
            activeIso != cachedActiveIso ||
            cityLatQ != cachedCityLatQ ||
            cityLonQ != cachedCityLonQ ||
            flowsChanged
        ) {
            cachedLatQ = latQ
            cachedLonQ = lonQ
            cachedZoomQ = zoomQ
            cachedRadQ = radQ
            cachedActiveIso = activeIso
            cachedCityLatQ = cityLatQ
            cachedCityLonQ = cityLonQ
            cachedProxyFlows = proxyFlows
            rebuildPaths(
                world = world,
                activeIso = activeIso,
                camLat = camLat,
                camLon = camLon,
                zoom = zoom,
                exitLat = exitLat,
                exitLon = exitLon,
                cx = 0f,
                cy = 0f,
                mapRadius = mapRadius,
                proxyFlows = proxyFlows,
            )
        }

        val activityPresence = (if (running) 1f else 0.50f) * mapAlpha
        val gridAlpha = 0.055f * activityPresence
        val strokeBase = if (darkTheme) Color.White else lerp(Color.White, primaryColor, 0.42f)
        val neighborFillColor = if (darkTheme) {
            Color.White.copy(alpha = 0.042f * activityPresence)
        } else {
            Color.White.copy(alpha = 0.078f * activityPresence)
        }
        val neighborStrokeColor = strokeBase.copy(alpha = (if (darkTheme) 0.130f else 0.150f) * activityPresence)

        val activeFillColor = when {
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> Color(0xFF5EEAD4).copy(alpha = 0.22f * activityPresence)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> Color(0xFF60A5FA).copy(alpha = 0.22f * activityPresence)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> Color(0xFFA78BFA).copy(alpha = 0.22f * activityPresence)
            !running -> strokeBase.copy(alpha = 0.11f * mapAlpha)
            darkTheme -> Color(0xFFDCC8FF).copy(alpha = 0.23f * mapAlpha)
            else -> lerp(Color.White, primaryColor, 0.16f).copy(alpha = 0.24f * mapAlpha)
        }
        val activeStrokeColor = when {
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> Color(0xFF99F6E4).copy(alpha = (if (running) 0.68f else 0.34f) * mapAlpha)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> Color(0xFF93C5FD).copy(alpha = (if (running) 0.68f else 0.34f) * mapAlpha)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> Color(0xFFC4B5FD).copy(alpha = (if (running) 0.68f else 0.34f) * mapAlpha)
            !running -> strokeBase.copy(alpha = 0.30f * mapAlpha)
            darkTheme -> Color.White.copy(alpha = 0.64f * mapAlpha)
            else -> strokeBase.copy(alpha = 0.58f * mapAlpha)
        }

        val arcBaseColor = if (darkTheme) Color(0xFFA78BFA) else primaryColor
        val inboundHotColor = if (darkTheme) Color(0xFF7CF29C) else Color(0xFF38BDF8)
        val outboundHotColor = if (darkTheme) Color(0xFFFBBF24) else Color(0xFFF97316)

        with(scope) {
            val restFadeBottom = (centerOffset.y + outerRadius * 1.25f).coerceAtMost(size.height)
            val fadeBottomY = restFadeBottom + (size.height - restFadeBottom) * dragExploreFraction
            val layerBounds = Rect(0f, 0f, size.width, fadeBottomY)
            drawIntoCanvas { canvas ->
                canvas.saveLayer(layerBounds, layerPaint)
                translate(centerOffset.x, centerOffset.y) {
                    drawPath(
                        path = graticulePath,
                        color = strokeBase.copy(alpha = gridAlpha),
                        style = Stroke(width = 0.8.dp.toPx()),
                    )
                    drawPath(path = neighborPath, color = neighborFillColor, style = Fill)
                    drawPath(
                        path = neighborPath,
                        color = neighborStrokeColor,
                        style = Stroke(width = 0.9.dp.toPx()),
                    )
                    if (cachedHasDestPath) {
                        val destBoost = 0.13f + 0.09f * dragExploreFraction
                        val destStrokeBoost = 0.32f + 0.24f * dragExploreFraction
                        drawPath(
                            path = destCountryPath,
                            color = arcBaseColor.copy(alpha = destBoost * mapAlpha),
                            style = Fill,
                        )
                        drawPath(
                            path = destCountryPath,
                            color = inboundHotColor.copy(alpha = destStrokeBoost * mapAlpha),
                            style = Stroke(width = 1.0.dp.toPx()),
                        )
                    }
                    if (cachedHasActivePath) {
                        drawPath(path = activeCountryPath, color = activeFillColor, style = Fill)
                        drawPath(
                            path = activeCountryPath,
                            color = activeStrokeColor,
                            style = Stroke(width = 1.4.dp.toPx()),
                        )
                    }
                    if (cachedArcs.isNotEmpty() && running) {
                        val fadeHud = !hudBottomY.isNaN() && hudBottomY > 0f
                        if (fadeHud) canvas.saveLayer(layerBounds.translate(-centerOffset), layerPaint)
                        drawFlowArcs(
                            arcs = cachedArcs,
                            arcBaseColor = arcBaseColor,
                            inboundHotColor = inboundHotColor,
                            outboundHotColor = outboundHotColor,
                            mapAlpha = mapAlpha,
                            flowClockMillis = flowClockMillis,
                            dragExploreFraction = dragExploreFraction,
                            reduceMotion = reduceMotion,
                        )
                        if (fadeHud) {
                            // Let the flow arcs yield behind the status capsule and uptime clock.
                            val fadeCenter = Offset(0f, hudBottomY * 0.56f - centerOffset.y)
                            val fadeRadius = 150.dp.toPx()
                            scale(scaleX = 1f, scaleY = hudBottomY * 0.66f / fadeRadius, pivot = fadeCenter) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0.00f to Color.Black.copy(alpha = 0.80f * (1f - dragExploreFraction * 0.7f)),
                                        0.55f to Color.Black.copy(alpha = 0.62f * (1f - dragExploreFraction * 0.7f)),
                                        1.00f to Color.Transparent,
                                        center = fadeCenter,
                                        radius = fadeRadius,
                                    ),
                                    radius = fadeRadius,
                                    center = fadeCenter,
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                            canvas.restore()
                        }
                    }
                }
                // Full-bleed vertical fade: softly blends behind the top status bar (y = 0)
                // and dissolves seamlessly behind the lower cards (opening up while dragging).
                val bottomHoldStop = 0.68f + 0.22f * dragExploreFraction
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.16f),
                        0.18f to Color.Black,
                        bottomHoldStop to Color.Black,
                        1.00f to Color.Black.copy(alpha = 0.28f * dragExploreFraction),
                        startY = 0f,
                        endY = fadeBottomY,
                    ),
                    size = Size(size.width, fadeBottomY),
                    blendMode = BlendMode.DstIn,
                )
                canvas.restore()
            }

            // Draw crisp flow pills OUTSIDE the DstIn mask so text stays sharp.
            if (cachedArcs.isNotEmpty() && running) {
                drawFlowLabels(
                    arcs = cachedArcs,
                    centerOffset = centerOffset,
                    outerRadius = outerRadius,
                    inboundHotColor = inboundHotColor,
                    outboundHotColor = outboundHotColor,
                    mapAlpha = mapAlpha,
                    dragExploreFraction = dragExploreFraction,
                )
            }
        }
        return cachedBeaconOffset?.let { it + centerOffset }
    }

    private fun DrawScope.drawFlowArcs(
        arcs: List<CachedFlowArc>,
        arcBaseColor: Color,
        inboundHotColor: Color,
        outboundHotColor: Color,
        mapAlpha: Float,
        flowClockMillis: Long,
        dragExploreFraction: Float,
        reduceMotion: Boolean,
    ) {
        val visibility = (0.76f + 0.24f * dragExploreFraction) * mapAlpha
        val glowStroke = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round)
        val cometHeadRadius = 5.5.dp.toPx()

        for (idx in arcs.indices) {
            val arc = arcs[idx]
            if (arc.pointCount < 2) continue
            val firstX = arc.xs[0]
            val firstY = arc.ys[0]
            val lastX = arc.xs[arc.pointCount - 1]
            val lastY = arc.ys[arc.pointCount - 1]
            if (hypot(lastX - firstX, lastY - firstY) < 1f) continue

            val hotColor = if (arc.outboundDominant) outboundHotColor else inboundHotColor
            val gradStart = if (arc.outboundDominant) Offset(firstX, firstY) else Offset(lastX, lastY)
            val gradEnd = if (arc.outboundDominant) Offset(lastX, lastY) else Offset(firstX, firstY)

            // 1. Subtle outer glow + directional gradient trajectory
            drawPath(
                path = arc.path,
                color = arcBaseColor.copy(alpha = 0.10f * visibility),
                style = glowStroke,
            )
            val baseBrush = Brush.linearGradient(
                0.0f to hotColor.copy(alpha = 0.44f * visibility),
                0.5f to arcBaseColor.copy(alpha = 0.34f * visibility),
                1.0f to arcBaseColor.copy(alpha = 0.14f * visibility),
                start = gradStart,
                end = gradEnd,
            )
            drawPath(
                path = arc.path,
                brush = baseBrush,
                style = Stroke(width = (1.1f + arc.weight * 0.65f).dp.toPx(), cap = StrokeCap.Round),
            )

            // 2. Animated luminous comet: outward (0 -> 1) when upload dominates, inward (1 -> 0) when download dominates
            if (!reduceMotion) {
                val cycleMs = 2150L + (idx % 4) * 400L
                val phase = ((flowClockMillis + idx * 540L) % cycleMs).toFloat() / cycleMs.toFloat()
                val tailSpan = 0.24f
                val tLow: Float
                val tHigh: Float
                if (arc.outboundDominant) {
                    tLow = phase - tailSpan
                    tHigh = phase
                } else {
                    val headT = 1f - phase
                    tLow = headT
                    tHigh = headT + tailSpan
                }

                cometPath.reset()
                var started = false
                var lowX = firstX
                var lowY = firstY
                var highX = firstX
                var highY = firstY
                var hasPoints = false
                for (i in 0 until arc.pointCount) {
                    val t = arc.ts[i]
                    if (t in tLow..tHigh) {
                        val px = arc.xs[i]
                        val py = arc.ys[i]
                        if (!started) {
                            cometPath.moveTo(px, py)
                            lowX = px
                            lowY = py
                            started = true
                        } else {
                            cometPath.lineTo(px, py)
                        }
                        highX = px
                        highY = py
                        hasPoints = true
                    }
                }
                if (hasPoints && started) {
                    val tailX = if (arc.outboundDominant) lowX else highX
                    val tailY = if (arc.outboundDominant) lowY else highY
                    val headX = if (arc.outboundDominant) highX else lowX
                    val headY = if (arc.outboundDominant) highY else lowY
                    if (hypot(headX - tailX, headY - tailY) > 1f) {
                        val cometBrush = Brush.linearGradient(
                            0.0f to hotColor.copy(alpha = 0f),
                            0.72f to hotColor.copy(alpha = 0.74f * visibility),
                            1.0f to Color.White.copy(alpha = 0.96f * visibility),
                            start = Offset(tailX, tailY),
                            end = Offset(headX, headY),
                        )
                        drawPath(
                            path = cometPath,
                            brush = cometBrush,
                            style = Stroke(width = (1.8f + arc.weight * 0.6f).dp.toPx(), cap = StrokeCap.Round),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.0f to Color.White.copy(alpha = 0.92f * visibility),
                                0.45f to hotColor.copy(alpha = 0.46f * visibility),
                                1.0f to Color.Transparent,
                                center = Offset(headX, headY),
                                radius = cometHeadRadius,
                            ),
                            radius = cometHeadRadius,
                            center = Offset(headX, headY),
                        )
                    }
                }
            }

            // 3. Destination pulsing ripple + crisp anchor dot
            val endPos = arc.endOffset
            if (endPos != null) {
                if (!reduceMotion) {
                    val pulse = ((flowClockMillis + idx * 380L) % 1900L).toFloat() / 1900f
                    drawCircle(
                        color = hotColor.copy(alpha = (1f - pulse) * 0.52f * visibility),
                        radius = (3f + pulse * 8.5f).dp.toPx(),
                        center = endPos,
                        style = Stroke(width = 1.0.dp.toPx()),
                    )
                }
                drawCircle(
                    color = Color.White.copy(alpha = 0.92f * visibility),
                    radius = 2.6.dp.toPx(),
                    center = endPos,
                )
            }
        }
    }

    private fun DrawScope.drawFlowLabels(
        arcs: List<CachedFlowArc>,
        centerOffset: Offset,
        outerRadius: Float,
        inboundHotColor: Color,
        outboundHotColor: Color,
        mapAlpha: Float,
        dragExploreFraction: Float,
    ) {
        val textSizePx = 10.5.sp.toPx()
        val padH = 6.dp.toPx()
        val padV = 3.dp.toPx()
        val cornerPx = 8.dp.toPx()
        val minMarginX = 12.dp.toPx()
        val minTopY = (centerOffset.y - outerRadius * 0.88f).coerceAtLeast(108.dp.toPx())
        val maxBottomY = (centerOffset.y + outerRadius * (0.94f + 0.55f * dragExploreFraction))
            .coerceAtMost(size.height - 28.dp.toPx())
        val edgePinRadius = outerRadius * 0.84f
        val pillGap = 7.dp.toPx()
        // Clear of the 10dp exit pin ring, for destinations next to the exit.
        val localPillGap = 16.dp.toPx()

        labelTextPaint.textSize = textSizePx
        val fm = labelTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pillH = textHeight + padV * 2f
        var placedCount = 0
        mergedCountryCodes.clear()

        // Reserve the top HUD capsule + clock area so pills never collide with the clock.
        val hudReservation = RectF(
            centerOffset.x - 108.dp.toPx(),
            0f,
            centerOffset.x + 108.dp.toPx(),
            (centerOffset.y - outerRadius * 0.52f).coerceAtLeast(116.dp.toPx()),
        )

        fun isEndInView(arc: CachedFlowArc): Boolean {
            val end = arc.endOffset ?: return false
            return end.x + centerOffset.x in minMarginX..(size.width - minMarginX) &&
                end.y + centerOffset.y in minTopY..maxBottomY
        }
        fun showsCity(arc: CachedFlowArc): Boolean =
            dragExploreFraction > 0.35f && !arc.city.isNullOrBlank() && isEndInView(arc)
        fun fits(rect: RectF, skipIndex: Int = -1): Boolean =
            !RectF.intersects(hudReservation, rect) && !overlapsPlacedLabel(rect, placedCount, skipIndex)

        for (arc in arcs) {
            if (arc.pointCount < 2 && !arc.local) continue
            val endPos = arc.endOffset?.let { it + centerOffset }
            val endInView = isEndInView(arc)
            val showCityName = showsCity(arc)
            // Without city names every destination of a country shares one pill, so skip countries already shown.
            if (!showCityName) {
                var counted = mergedCountryCodes.contains(arc.countryCode)
                for (i in 0 until placedCount) {
                    val placed = placedLabels[i]
                    if (!placed.cityShown && placed.countryCode == arc.countryCode) counted = true
                }
                if (counted) continue
            }

            val anchor: Offset
            val anchorIndex: Int
            if (endPos != null && endInView) {
                anchor = endPos
                anchorIndex = arc.pointCount - 1
            } else {
                // Destination is outside current viewport: pin compact ISO · count pill along the arc's
                // intersection with the radar ring so the user immediately knows where the ray leads.
                anchorIndex = findArcEdgeAnchor(arc, centerOffset, edgePinRadius, minMarginX, size.width - minMarginX, minTopY, maxBottomY)
                    ?: continue
                anchor = Offset(arc.xs[anchorIndex], arc.ys[anchorIndex]) + centerOffset
            }

            val connectionCount = if (showCityName) {
                arc.connectionCount
            } else {
                var total = 0
                for (other in arcs) {
                    if (other.countryCode == arc.countryCode && !showsCity(other)) total += other.connectionCount
                }
                total
            }
            val label = if (showCityName) {
                "${arc.city} · $connectionCount"
            } else {
                "${arc.countryCode} · $connectionCount"
            }
            val textWidth = labelTextPaint.measureText(label)
            val pillW = textWidth + padH * 2f
            val maxLeft = size.width - minMarginX - pillW
            val anchorGap = if (arc.local) localPillGap else pillGap
            // Placement 0 is the preferred side, 1 the opposite side, 2 above and 3 below the anchor.
            fun setPillRect(point: Offset, placement: Int = 0) {
                val preferredLeft = if (placement <= 1) {
                    val offsetRight = point.x < size.width - pillW - minMarginX - 10.dp.toPx()
                    if (offsetRight == (placement == 0)) point.x + anchorGap else point.x - pillW - anchorGap
                } else {
                    point.x - pillW / 2f
                }
                val left = preferredLeft.coerceIn(minMarginX, maxLeft.coerceAtLeast(minMarginX))
                val centerY = when (placement) {
                    2 -> point.y - anchorGap - pillH / 2f
                    3 -> point.y + anchorGap + pillH / 2f
                    else -> point.y
                }
                val top = (centerY - pillH / 2f).coerceIn(minTopY, (maxBottomY - pillH).coerceAtLeast(minTopY))
                labelRect.set(left, top, left + pillW, top + pillH)
            }

            setPillRect(anchor)
            if (RectF.intersects(hudReservation, labelRect) && maxLeft >= minMarginX && minTopY + pillH <= size.height &&
                !overlapsPlacedLabel(labelRect, placedCount)
            ) {
                val gap = 4.dp.toPx()
                val shiftedLeft = (if (anchor.x < centerOffset.x) hudReservation.left - gap - pillW else hudReservation.right + gap)
                    .coerceIn(minMarginX, maxLeft)
                labelRect.set(shiftedLeft, labelRect.top, shiftedLeft + pillW, labelRect.bottom)
                for (i in anchorIndex - 1 downTo 0) {
                    if (fits(labelRect)) break
                    setPillRect(Offset(arc.xs[i], arc.ys[i]) + centerOffset)
                }
            }
            if (!fits(labelRect)) {
                for (placement in 1..3) {
                    setPillRect(anchor, placement)
                    if (fits(labelRect)) break
                }
            }
            if (!fits(labelRect)) {
                var nearest: PlacedFlowLabel? = null
                var nearestDistance = Float.POSITIVE_INFINITY
                for (i in 0 until placedCount) {
                    val placed = placedLabels[i]
                    val delta = placed.anchor - anchor
                    val distance = delta.x * delta.x + delta.y * delta.y
                    if (distance < nearestDistance) {
                        nearest = placed
                        nearestDistance = distance
                    }
                }
                if (nearest != null) {
                    nearest.mergedTexts += label
                    if (!showCityName) mergedCountryCodes += arc.countryCode
                }
                continue
            }

            if (placedCount == placedLabels.size) placedLabels += PlacedFlowLabel()
            val placed = placedLabels[placedCount++]
            placed.rect.set(labelRect)
            placed.text = label
            placed.countryCode = arc.countryCode
            placed.cityShown = showCityName
            placed.anchor = anchor
            placed.hotColor = if (arc.outboundDominant) outboundHotColor else inboundHotColor
            placed.alpha = (if (arc.local || (endInView && dragExploreFraction > 0.25f)) 0.88f else 0.76f) * mapAlpha
            placed.local = arc.local
            placed.mergedTexts.clear()
        }

        for (i in 0 until placedCount) {
            val placed = placedLabels[i]
            val rect = placed.rect
            val merged = placed.mergedTexts
            fun stackedLine(index: Int): String =
                if (merged.size >= MaxStackedFlowLabelLines && index == MaxStackedFlowLabelLines - 2) {
                    "+${merged.size - index}"
                } else {
                    merged[index]
                }
            var stackedLines = 0
            var label: CharSequence = placed.text
            if (merged.isNotEmpty()) {
                // Stack nearby destinations under the primary one; fall back to a "+N" suffix when the stack collides.
                val lines = minOf(merged.size, MaxStackedFlowLabelLines - 1)
                var stackW = labelTextPaint.measureText(placed.text)
                for (k in 0 until lines) stackW = maxOf(stackW, labelTextPaint.measureText(stackedLine(k)))
                val pillW = stackW + padH * 2f
                val stackH = textHeight * (lines + 1) + padV * 2f
                val left = minOf(rect.left, size.width - minMarginX - pillW).coerceAtLeast(minMarginX)
                val top = minOf(rect.top, maxBottomY - stackH).coerceAtLeast(minTopY)
                labelRect.set(left, top, left + pillW, top + stackH)
                if (fits(labelRect, i)) {
                    rect.set(labelRect)
                    stackedLines = lines
                } else {
                    mergedLabelText.setLength(0)
                    val _ = mergedLabelText.append(label).append(" +").append(merged.size)
                    val suffixW = labelTextPaint.measureText(mergedLabelText, 0, mergedLabelText.length) + padH * 2f
                    val maxLeft = size.width - minMarginX - suffixW
                    if (maxLeft >= minMarginX) {
                        val suffixLeft = minOf(rect.left, maxLeft)
                        labelRect.set(suffixLeft, rect.top, suffixLeft + suffixW, rect.bottom)
                        if (fits(labelRect, i)) {
                            rect.set(labelRect)
                            label = mergedLabelText
                        }
                    }
                }
            }

            val pillAlpha = placed.alpha
            drawRoundRect(
                // Local labels sit on the bright radar core, so they get a denser backing.
                color = Color(0xFF12101C).copy(alpha = (if (placed.local) 0.80f else 0.62f) * pillAlpha),
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width(), rect.height()),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            )
            drawRoundRect(
                color = placed.hotColor.copy(alpha = 0.40f * pillAlpha),
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width(), rect.height()),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
                style = Stroke(width = 0.8.dp.toPx()),
            )
            val canvas = drawContext.canvas.nativeCanvas
            var textY = rect.top + padV - fm.ascent
            labelTextPaint.color = Color.White.copy(alpha = 0.94f * pillAlpha).toArgb()
            canvas.drawText(label, 0, label.length, rect.left + padH, textY, labelTextPaint)
            if (stackedLines > 0) {
                labelTextPaint.color = Color.White.copy(alpha = 0.82f * pillAlpha).toArgb()
                for (k in 0 until stackedLines) {
                    textY += textHeight
                    canvas.drawText(stackedLine(k), rect.left + padH, textY, labelTextPaint)
                }
            }
        }
    }

    private fun overlapsPlacedLabel(rect: RectF, placedCount: Int, skipIndex: Int = -1): Boolean {
        for (i in 0 until placedCount) {
            if (i != skipIndex && RectF.intersects(placedLabels[i].rect, rect)) return true
        }
        return false
    }

    private fun findArcEdgeAnchor(
        arc: CachedFlowArc,
        center: Offset,
        edgeRadius: Float,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
    ): Int? {
        var best: Int? = null
        for (i in 1 until arc.pointCount) {
            val px = arc.xs[i] + center.x
            val py = arc.ys[i] + center.y
            if (px !in minX..maxX || py !in minY..maxY) break
            val dist = hypot(px - center.x, py - center.y)
            best = i
            if (dist >= edgeRadius) break
        }
        return best
    }

    private fun appendGraticuleSegment(
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        latStart: Int,
        latEnd: Int,
        latStep: Int,
        lonStart: Int,
        lonEnd: Int,
        lonStep: Int,
        outerIsLat: Boolean,
    ) {
        val minZGrat = 0.22f
        val outerRange = if (outerIsLat) latStart..latEnd step latStep else lonStart..lonEnd step lonStep
        val innerRange = if (outerIsLat) lonStart..lonEnd step lonStep else latStart..latEnd step latStep
        for (outer in outerRange) {
            var penDown = false
            for (inner in innerRange) {
                val latDeg = (if (outerIsLat) outer else inner) * DEG_TO_RAD
                val lonDeg = (if (outerIsLat) inner else outer) * DEG_TO_RAD
                val sinLat = sin(latDeg)
                val cosLat = cos(latDeg)
                val dlon = lonDeg - clonRad
                val cosDlon = cos(dlon)
                val z = sinClat * sinLat + cosClat * cosLat * cosDlon
                if (z > minZGrat) {
                    val x = cosLat * sin(dlon)
                    val y = -(cosClat * sinLat - sinClat * cosLat * cosDlon)
                    val scale = regionalScale(x, y, z, zoom, mapRadius)
                    val sx = cx + x * scale
                    val sy = cy + y * scale
                    if (!penDown) {
                        graticulePath.moveTo(sx, sy)
                        penDown = true
                    } else {
                        graticulePath.lineTo(sx, sy)
                    }
                } else {
                    penDown = false
                }
            }
        }
    }

    private fun regionalScale(x: Float, y: Float, z: Float, zoom: Float, mapRadius: Float): Float {
        val rxy = hypot(x, y)
        if (rxy < 1e-6f) return 0f
        val ang = atan2(rxy, z.coerceIn(-0.99f, 0.99f))
        return (ang / HALF_PI_F) * zoom * mapRadius / rxy
    }

    private fun projectSinglePoint(
        latDeg: Float,
        lonDeg: Float,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        minZ: Float,
    ): Offset? {
        val latRad = latDeg * DEG_TO_RAD
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val dlon = lonDeg * DEG_TO_RAD - clonRad
        val cosDlon = cos(dlon)
        val z = sinClat * sinLat + cosClat * cosLat * cosDlon
        if (z <= minZ) return null
        val x = cosLat * sin(dlon)
        val y = -(cosClat * sinLat - sinClat * cosLat * cosDlon)
        val scale = regionalScale(x, y, z, zoom, mapRadius)
        return Offset(cx + x * scale, cy + y * scale)
    }

    private fun rebuildPaths(
        world: HomeWorldMapData,
        activeIso: String,
        camLat: Float,
        camLon: Float,
        zoom: Float,
        exitLat: Float,
        exitLon: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        proxyFlows: List<HomeProxyCountryFlow>,
    ) {
        graticulePath.reset()
        neighborPath.reset()
        destCountryPath.reset()
        activeCountryPath.reset()
        cachedHasActivePath = false
        cachedHasDestPath = false

        val clatRad = camLat * DEG_TO_RAD
        val clonRad = camLon * DEG_TO_RAD
        val sinClat = sin(clatRad)
        val cosClat = cos(clatRad)
        val minZ = 0.16f

        val destIsoSet = if (proxyFlows.isEmpty()) {
            emptySet()
        } else {
            HashSet<String>(proxyFlows.size * 2).apply {
                for (f in proxyFlows) add(f.countryCode)
            }
        }

        appendGraticuleSegment(
            sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius,
            latStart = -60, latEnd = 60, latStep = 30,
            lonStart = -180, lonEnd = 180, lonStep = 6,
            outerIsLat = true,
        )
        appendGraticuleSegment(
            sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius,
            latStart = -84, latEnd = 84, latStep = 6,
            lonStart = -180, lonEnd = 150, lonStep = 30,
            outerIsLat = false,
        )

        for (country in world.countries) {
            val isTarget = country.iso == activeIso
            val isDest = !isTarget && country.iso in destIsoSet
            // Quick far-hemisphere rejection except multi-hemisphere / large spans, active target, or flow destinations.
            if (!isTarget && !isDest && country.preferredZoom > 3.5f) {
                val cLatRad = country.centerLat * DEG_TO_RAD
                val cDlon = country.centerLon * DEG_TO_RAD - clonRad
                val cz = sinClat * sin(cLatRad) + cosClat * cos(cLatRad) * cos(cDlon)
                if (cz < -0.15f) continue
            }
            val destPath = when {
                isTarget -> activeCountryPath
                isDest -> destCountryPath
                else -> neighborPath
            }
            for (ring in country.rings) {
                val count = projectAndClipRing(ring, sinClat, cosClat, clonRad, minZ)
                if (count < 3) continue
                if (isTarget) cachedHasActivePath = true
                if (isDest) cachedHasDestPath = true
                for (i in 0 until count) {
                    val x = clipBufB[i * 3]
                    val y = clipBufB[i * 3 + 1]
                    val z = clipBufB[i * 3 + 2]
                    val scale = regionalScale(x, y, z, zoom, mapRadius)
                    val sx = cx + x * scale
                    val sy = cy + y * scale
                    if (i == 0) destPath.moveTo(sx, sy) else destPath.lineTo(sx, sy)
                }
                destPath.close()
            }
        }

        cachedBeaconOffset = projectSinglePoint(
            latDeg = exitLat,
            lonDeg = exitLon,
            sinClat = sinClat,
            cosClat = cosClat,
            clonRad = clonRad,
            zoom = zoom,
            cx = cx,
            cy = cy,
            mapRadius = mapRadius,
            minZ = 0.08f,
        )

        cachedArcs = if (proxyFlows.isEmpty()) {
            emptyList()
        } else {
            buildFlowArcs(
                world = world,
                proxyFlows = proxyFlows,
                activeIso = activeIso,
                originLat = exitLat,
                originLon = exitLon,
                sinClat = sinClat,
                cosClat = cosClat,
                clonRad = clonRad,
                zoom = zoom,
                cx = cx,
                cy = cy,
                mapRadius = mapRadius,
            )
        }
    }

    private fun buildFlowArcs(
        world: HomeWorldMapData,
        proxyFlows: List<HomeProxyCountryFlow>,
        activeIso: String,
        originLat: Float,
        originLon: Float,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
    ): List<CachedFlowArc> {
        val oLatRad = originLat * DEG_TO_RAD
        val oLonRad = originLon * DEG_TO_RAD
        val oCosLat = cos(oLatRad)
        val ax = oCosLat * cos(oLonRad)
        val ay = oCosLat * sin(oLonRad)
        val az = sin(oLatRad)
        val startProj = projectSinglePoint(
            originLat, originLon, sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius, minZ = 0.05f,
        )
        val steps = FlowArcSampleSteps
        val result = ArrayList<CachedFlowArc>(proxyFlows.size)

        for (idx in proxyFlows.indices) {
            val flow = proxyFlows[idx]
            val target = world.byIso[flow.countryCode] ?: continue
            val destLat = flow.latitude ?: target.centerLat
            val destLon = flow.longitude ?: target.centerLon
            if (flow.countryCode == activeIso && hypot(destLat - originLat, destLon - originLon) < LocalFlowDegrees) {
                if (startProj != null) {
                    result += CachedFlowArc(
                        countryCode = flow.countryCode,
                        city = flow.city,
                        connectionCount = flow.connectionCount,
                        weight = flow.weight,
                        outboundDominant = flow.outboundDominant,
                        path = Path(),
                        xs = floatArrayOf(startProj.x),
                        ys = floatArrayOf(startProj.y),
                        ts = floatArrayOf(1f),
                        pointCount = 1,
                        endOffset = startProj,
                        local = true,
                    )
                }
                continue
            }
            val dLatRad = destLat * DEG_TO_RAD
            val dLonRad = destLon * DEG_TO_RAD
            val dCosLat = cos(dLatRad)
            val bx = dCosLat * cos(dLonRad)
            val by = dCosLat * sin(dLonRad)
            val bz = sin(dLatRad)

            val dot = (ax * bx + ay * by + az * bz).coerceIn(-1f, 1f)
            val omega = acos(dot)
            val sinO = sin(omega)

            val endProj = projectSinglePoint(
                destLat, destLon, sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius, minZ = 0.05f,
            )
            var nx = 0f
            var ny = -1f
            var chord = 0f
            if (startProj != null && endProj != null) {
                val dx = endProj.x - startProj.x
                val dy = endProj.y - startProj.y
                chord = hypot(dx, dy)
                if (chord > 1f) {
                    nx = -dy / chord
                    ny = dx / chord
                    if (ny > 0f) {
                        nx = -nx
                        ny = -ny
                    }
                }
            }
            val liftAmp = minOf(mapRadius * 0.18f, chord * 0.16f) * (0.72f + 0.28f * (idx % 2))

            val xs = FloatArray(steps + 1)
            val ys = FloatArray(steps + 1)
            val ts = FloatArray(steps + 1)
            var count = 0
            val path = Path()

            for (s in 0..steps) {
                val t = s.toFloat() / steps.toFloat()
                val vx: Float
                val vy: Float
                val vz: Float
                if (sinO < 1e-4f) {
                    vx = ax + (bx - ax) * t
                    vy = ay + (by - ay) * t
                    vz = az + (bz - az) * t
                } else {
                    val w1 = sin((1f - t) * omega) / sinO
                    val w2 = sin(t * omega) / sinO
                    vx = ax * w1 + bx * w2
                    vy = ay * w1 + by * w2
                    vz = az * w1 + bz * w2
                }
                val len = hypot(hypot(vx, vy), vz).coerceAtLeast(1e-6f)
                val pLat = asin((vz / len).coerceIn(-1f, 1f)) / DEG_TO_RAD
                val pLon = atan2(vy, vx) / DEG_TO_RAD
                val proj = projectSinglePoint(
                    pLat, pLon, sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius, minZ = 0.05f,
                ) ?: continue
                val lift = sin(t * PI.toFloat()) * liftAmp
                val px = proj.x + nx * lift
                val py = proj.y + ny * lift
                if (count == 0) path.moveTo(px, py) else path.lineTo(px, py)
                xs[count] = px
                ys[count] = py
                ts[count] = t
                count++
            }
            if (count >= 3) {
                result += CachedFlowArc(
                    countryCode = flow.countryCode,
                    city = flow.city,
                    connectionCount = flow.connectionCount,
                    weight = flow.weight,
                    outboundDominant = flow.outboundDominant,
                    path = path,
                    xs = xs,
                    ys = ys,
                    ts = ts,
                    pointCount = count,
                    endOffset = endProj,
                )
            }
        }
        return result
    }

    private fun projectAndClipRing(
        ring: FloatArray,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        minZ: Float,
    ): Int {
        val ptCount = ring.size / 2
        if (ptCount < 3) return 0
        val needed = (ptCount + 8) * 3
        if (clipBufA.size < needed) {
            clipBufA = FloatArray(needed)
            clipBufB = FloatArray(needed)
        }
        var allIn = true
        var anyIn = false
        for (i in 0 until ptCount) {
            val latRad = ring[i * 2] * DEG_TO_RAD
            val lonRad = ring[i * 2 + 1] * DEG_TO_RAD
            val sinLat = sin(latRad)
            val cosLat = cos(latRad)
            val dlon = lonRad - clonRad
            val cosDlon = cos(dlon)
            val z = sinClat * sinLat + cosClat * cosLat * cosDlon
            val x = cosLat * sin(dlon)
            val y = -(cosClat * sinLat - sinClat * cosLat * cosDlon)
            clipBufA[i * 3] = x
            clipBufA[i * 3 + 1] = y
            clipBufA[i * 3 + 2] = z
            if (z >= minZ) anyIn = true else allIn = false
        }
        if (!anyIn) return 0
        if (allIn) {
            System.arraycopy(clipBufA, 0, clipBufB, 0, ptCount * 3)
            return ptCount
        }
        var outCount = 0
        for (i in 0 until ptCount) {
            val j = (i + 1) % ptCount
            val ax = clipBufA[i * 3]
            val ay = clipBufA[i * 3 + 1]
            val az = clipBufA[i * 3 + 2]
            val bx = clipBufA[j * 3]
            val by = clipBufA[j * 3 + 1]
            val bz = clipBufA[j * 3 + 2]
            val aIn = az >= minZ
            val bIn = bz >= minZ
            if (aIn && bIn) {
                if (outCount * 3 + 3 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = bx
                clipBufB[outCount * 3 + 1] = by
                clipBufB[outCount * 3 + 2] = bz
                outCount++
            } else if (aIn) {
                val t = (minZ - az) / (bz - az - 1e-6f)
                if (outCount * 3 + 3 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = ax + t * (bx - ax)
                clipBufB[outCount * 3 + 1] = ay + t * (by - ay)
                clipBufB[outCount * 3 + 2] = minZ
                outCount++
            } else if (bIn) {
                val t = (minZ - az) / (bz - az - 1e-6f)
                if (outCount * 3 + 6 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = ax + t * (bx - ax)
                clipBufB[outCount * 3 + 1] = ay + t * (by - ay)
                clipBufB[outCount * 3 + 2] = minZ
                outCount++
                clipBufB[outCount * 3] = bx
                clipBufB[outCount * 3 + 1] = by
                clipBufB[outCount * 3 + 2] = bz
                outCount++
            }
        }
        return outCount
    }
}

private const val FlowArcSampleSteps = 32
// Same-country destinations closer to the exit than this (in degrees) get a label but no arc.
private const val LocalFlowDegrees = 1.8f
private const val DEG_TO_RAD = (PI / 180.0).toFloat()
private const val HALF_PI_F = (PI * 0.5).toFloat()
