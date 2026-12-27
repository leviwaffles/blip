package com.blip.map

import android.graphics.PointF
import android.location.Location
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.blip.BuildConfig
import com.blip.data.DistanceUnit
import com.blip.model.Device
import com.blip.model.DeviceSource
import com.blip.radar.RadarMath
import com.blip.radar.labelText
import com.blip.radar.typeColor
import com.blip.scan.ApEstimate
import com.blip.scan.ApPositioning
import com.blip.theme.Blip
import com.blip.theme.PlexMono
import kotlinx.coroutines.isActive
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.PropertyFactory

private const val MAP_ZOOM = 17.6
private const val MAP_PITCH = 58.0
private const val MAP_LABELS = 5

/** Where a device is drawn on the map, and how sure that is. */
private class MapSpot(
    val device: Device,
    val lat: Double,
    val lon: Double,
    /** A located AP: its accuracy circle in meters. */
    val accuracyMeters: Float?,
    /** True when the position comes from a real bearing or an AP location estimate. */
    val placed: Boolean,
    var x: Float = 0f,
    var y: Float = 0f,
)

/**
 * The map view: you at your GPS position, nearby devices at their estimated distance, and
 * Wi-Fi APs at their estimated location with a soft accuracy circle. Devices with no real
 * direction keep their display angle, drawn soft like on the radar.
 */
@Composable
fun MapRadarView(
    devices: List<Device>,
    selectedId: String?,
    units: DistanceUnit,
    location: Location?,
    heading: () -> Float?,
    followCompass: Boolean,
    apEstimates: Map<String, ApEstimate>,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Blip.colors
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val select by rememberUpdatedState(onSelect)
    val spotsRef = remember { arrayOf<List<MapSpot>>(emptyList()) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val frame = remember { mutableLongStateOf(0L) }
    val dark = colors.isDark
    val buildingColor = (if (dark) colors.card else colors.divider).toArgb()
    val labelStyle = remember(colors.onBackground) { TextStyle(fontFamily = PlexMono, fontSize = 11.sp, color = colors.onBackground) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    val latest by rememberUpdatedState(location)
    val follow by rememberUpdatedState(followCompass)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            ready.uiSettings.apply {
                isCompassEnabled = false
                isRotateGesturesEnabled = false
                isScrollGesturesEnabled = false
                isTiltGesturesEnabled = true
                isAttributionEnabled = true
                isLogoEnabled = true
            }
            ready.cameraPosition = CameraPosition.Builder().zoom(MAP_ZOOM).tilt(MAP_PITCH).build()
            ready.addOnMapClickListener { point ->
                val screen = ready.projection.toScreenLocation(point)
                val reach = 28f * mapView.resources.displayMetrics.density
                val hit = spotsRef[0]
                    .minByOrNull { (it.x - screen.x) * (it.x - screen.x) + (it.y - screen.y) * (it.y - screen.y) }
                    ?.takeIf { (it.x - screen.x) * (it.x - screen.x) + (it.y - screen.y) * (it.y - screen.y) <= reach * reach }
                select(hit?.device?.id)
                true
            }
            map = ready
        }
    }

    // The style follows light and dark mode. Styles without 3D buildings get them added.
    LaunchedEffect(map, dark) {
        val ready = map ?: return@LaunchedEffect
        val url = (if (dark) BuildConfig.MAP_STYLE_DARK else BuildConfig.MAP_STYLE_LIGHT)
            .replace("{key}", BuildConfig.MAP_KEY)
        ready.setStyle(Style.Builder().fromUri(url)) { style -> addBuildings(style, buildingColor) }
    }

    // Keep the camera on you, turned the way you face when following the compass.
    LaunchedEffect(map) {
        val ready = map ?: return@LaunchedEffect
        while (isActive) {
            withFrameNanos { frame.longValue = it }
            val here = latest
            if (here != null) {
                val bearing = if (follow) heading()?.toDouble() ?: 0.0 else 0.0
                val current = ready.cameraPosition
                val target = LatLng(here.latitude, here.longitude)
                val moved = current.target?.let { ApPositioning.distanceMeters(it.latitude, it.longitude, here.latitude, here.longitude) > 0.3 } ?: true
                if (moved || kotlin.math.abs(current.bearing - bearing) > 0.5) {
                    ready.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder(current).target(target).bearing(bearing).build(),
                        ),
                    )
                }
            }
        }
    }
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            frame.longValue
            val ready = map ?: return@Canvas
            val here = latest ?: return@Canvas
            val facing = heading()
            val spots = spotsFor(devices, here, facing, followCompass, apEstimates)
            val projection = ready.projection
            for (spot in spots) {
                val p: PointF = projection.toScreenLocation(LatLng(spot.lat, spot.lon))
                spot.x = p.x
                spot.y = p.y
            }
            spotsRef[0] = spots
            val metersPerPixel = projection.getMetersPerPixelAtLatitude(here.latitude).toFloat().coerceAtLeast(0.01f)

            // Accuracy circles first, under everything.
            for (spot in spots) {
                val accuracy = spot.accuracyMeters ?: continue
                val r = accuracy / metersPerPixel
                val selected = spot.device.id == selectedId
                drawCircle((if (selected) colors.accent else typeColor(spot.device.type, colors.isDark)).copy(alpha = 0.12f), r, Offset(spot.x, spot.y))
                drawCircle(colors.onBackground.copy(alpha = 0.18f), r, Offset(spot.x, spot.y), style = Stroke(1.dp.toPx()))
            }
            for (spot in spots.sortedBy { it.device.id == selectedId }) {
                drawSpot(spot, spot.device.id == selectedId, colors.onBackground, colors.accent, colors.background, colors.isDark)
            }
            // You, on top of everything nearby.
            val me: PointF = projection.toScreenLocation(LatLng(here.latitude, here.longitude))
            drawMe(Offset(me.x, me.y), here, metersPerPixel, facing, ready.cameraPosition.bearing.toFloat(), colors.accent)
            drawMapLabels(spots, selectedId, units, measurer, labelStyle, colors.background, colors.onBackground, colors.accent)
        }
        if (location == null) {
            Text(
                text = "Waiting for your location…",
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
        }
    }
}

private fun addBuildings(style: Style, color: Int) {
    if (style.layers.any { it is FillExtrusionLayer }) return
    if (style.getSource("openmaptiles") == null) return
    runCatching {
        style.addLayer(
            FillExtrusionLayer("blip-buildings-3d", "openmaptiles")
                .withSourceLayer("building")
                .withProperties(
                    PropertyFactory.fillExtrusionColor(color),
                    PropertyFactory.fillExtrusionHeight(Expression.get("render_height")),
                    PropertyFactory.fillExtrusionBase(Expression.get("render_min_height")),
                    PropertyFactory.fillExtrusionOpacity(0.85f),
                ),
        )
    }
}

private fun spotsFor(
    devices: List<Device>,
    here: Location,
    facing: Float?,
    follow: Boolean,
    estimates: Map<String, ApEstimate>,
): List<MapSpot> = devices.mapNotNull { device ->
    if (device.source == DeviceSource.GNSS || device.source == DeviceSource.CELL) return@mapNotNull null
    estimates[device.id]?.let { estimate ->
        return@mapNotNull MapSpot(device, estimate.lat, estimate.lon, estimate.accuracyMeters, placed = true)
    }
    val meters = device.distance?.meters ?: return@mapNotNull null
    val direction = device.direction
    // Without a real direction, keep the radar's display angle relative to the way you face.
    val bearing = direction?.degrees?.toDouble()
        ?: (Math.toDegrees(RadarMath.stableAngle(device.id).toDouble()) + if (follow) (facing ?: 0f) else 0f)
    val (lat, lon) = ApPositioning.offset(here.latitude, here.longitude, bearing, meters.toDouble().coerceAtMost(60.0))
    MapSpot(device, lat, lon, null, placed = direction != null)
}

private fun DrawScope.drawMe(center: Offset, here: Location, metersPerPixel: Float, facing: Float?, mapBearing: Float, accent: Color) {
    if (here.hasAccuracy()) {
        drawCircle(accent.copy(alpha = 0.10f), here.accuracy / metersPerPixel, center)
    }
    if (facing != null) {
        // A short cone the way you're facing, relative to the map's own rotation.
        val a = Math.toRadians((facing - mapBearing).toDouble())
        val spread = Math.toRadians(28.0)
        val len = 34.dp.toPx()
        val path = Path().apply {
            moveTo(center.x, center.y)
            lineTo(center.x + len * kotlin.math.sin(a - spread).toFloat(), center.y - len * kotlin.math.cos(a - spread).toFloat())
            lineTo(center.x + len * kotlin.math.sin(a + spread).toFloat(), center.y - len * kotlin.math.cos(a + spread).toFloat())
            close()
        }
        drawPath(path, accent.copy(alpha = 0.22f))
    }
    drawCircle(Color.White, 8.dp.toPx(), center)
    drawCircle(accent, 6.dp.toPx(), center)
}

private fun DrawScope.drawSpot(spot: MapSpot, selected: Boolean, ink: Color, accent: Color, paper: Color, dark: Boolean) {
    val center = Offset(spot.x, spot.y)
    val color = typeColor(spot.device.type, dark)
    val r = 6.dp.toPx()
    if (selected) {
        drawCircle(accent.copy(alpha = 0.2f), r + 9.dp.toPx(), center)
        drawCircle(accent, r + 4.dp.toPx(), center, style = Stroke(2.dp.toPx()))
    }
    if (spot.placed) {
        drawCircle(paper, r + 1.5.dp.toPx(), center)
        drawCircle(color, r, center)
        drawCircle(ink.copy(alpha = 0.8f), r + 1.5.dp.toPx(), center, style = Stroke(1.dp.toPx()))
    } else {
        // Soft: the angle is for display only.
        drawCircle(color.copy(alpha = 0.18f), r + 5.dp.toPx(), center)
        drawCircle(color.copy(alpha = 0.6f), r * 0.8f, center)
    }
}

private fun DrawScope.drawMapLabels(
    spots: List<MapSpot>,
    selectedId: String?,
    units: DistanceUnit,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    paper: Color,
    ink: Color,
    accent: Color,
) {
    val chosen = spots.sortedWith(
        compareBy(
            { it.device.id != selectedId },
            { !it.placed },
            { !it.device.hasRealName },
            { it.device.distance?.meters ?: Float.MAX_VALUE },
        ),
    ).take(MAP_LABELS)
    val placed = ArrayList<Rect>()
    val padX = 4.dp.toPx()
    val padY = 1.dp.toPx()
    for (spot in chosen) {
        val selected = spot.device.id == selectedId
        val text = labelText(spot.device, units) + if (spot.accuracyMeters != null) " · located" else ""
        val layout = measurer.measure(text, style, maxLines = 1)
        val w = layout.size.width + padX * 2
        val h = layout.size.height + padY * 2
        val rect = Rect(spot.x - w / 2f, spot.y - h - 12.dp.toPx(), spot.x + w / 2f, spot.y - 12.dp.toPx())
        if (rect.right < 0 || rect.left > size.width || rect.bottom < 0 || rect.top > size.height) continue
        if (!selected && placed.any { it.overlaps(rect) }) continue
        placed += rect
        drawRoundRect(paper.copy(alpha = 0.9f), rect.topLeft, Size(w, h), CornerRadius(4.dp.toPx()))
        drawText(layout, color = if (selected) accent else ink, topLeft = Offset(rect.left + padX, rect.top + padY))
    }
}
