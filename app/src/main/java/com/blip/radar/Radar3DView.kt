package com.blip.radar

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blip.data.DistanceUnit
import com.blip.model.Device
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.theme.Blip
import com.blip.theme.PlexMono
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private const val SWEEP_NS_3D = 4_000_000_000L
private const val DOME_RADIUS = 1.22f
private const val ORB_RADIUS = 0.034f
private const val MAX_STEM = 0.42f
private const val LABELS_3D = 5

/** Colors per device type, taken from the accent palette so the scene stays in the design system. */
fun typeColor(type: DeviceType, dark: Boolean): Color {
    val base = when (type) {
        DeviceType.PHONE -> 0xFF6C8EBF
        DeviceType.EARBUDS -> 0xFFC77398
        DeviceType.WATCH -> 0xFF9A86C2
        DeviceType.TV -> 0xFFD9826B
        DeviceType.SPEAKER -> 0xFFB8923F
        DeviceType.LAPTOP -> 0xFF4F9A94
        DeviceType.ROUTER -> 0xFF6B7A8F
        DeviceType.TRACKER -> 0xFF8A4F7D
        DeviceType.CAR -> 0xFF36454F
        DeviceType.PRINTER -> 0xFF2F4A3A
        DeviceType.CELL_TOWER -> 0xFF333333
        DeviceType.SATELLITE -> 0xFFB8923F
        DeviceType.NFC_TAG -> 0xFF4F9A94
        DeviceType.UNKNOWN -> 0xFF8C8C86
    }
    val color = Color(base)
    if (!dark) return color
    // The darkest palette colors would vanish on the dark scope, so lift them toward white.
    val lift = if (color.red + color.green + color.blue < 0.75f) 0.5f else 0.22f
    return Color(
        color.red + (1f - color.red) * lift,
        color.green + (1f - color.green) * lift,
        color.blue + (1f - color.blue) * lift,
    )
}

/** Signal strength as stem height: a strong signal stands tall. */
fun stemHeight(device: Device): Float {
    val rssi = device.smoothedRssi ?: device.rssi?.toFloat() ?: return 0.03f
    return ((rssi + 100f) / 60f).coerceIn(0.06f, 1f) * MAX_STEM
}

private class Drawn(
    val entry: RadarScene.Entry,
    var baseX: Float = 0f,
    var baseY: Float = 0f,
    var topX: Float = 0f,
    var topY: Float = 0f,
    var depth: Float = 0f,
    var radius: Float = 0f,
    var onGround: Boolean = true,
    var visible: Boolean = false,
)

@Composable
fun Radar3DView(
    scene: RadarScene,
    devices: List<Device>,
    selectedId: String?,
    units: DistanceUnit,
    pulse: ScanPulse,
    haptics: Boolean,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    heading: () -> Float? = { null },
    tilt: () -> Float? = { null },
    followCompass: Boolean = false,
    gyroTilt: Boolean = false,
) {
    val colors = Blip.colors
    val view = LocalView.current
    val measurer = rememberTextMeasurer(cacheSize = 96)
    val select by rememberUpdatedState(onSelect)
    val camera = remember { Camera3D() }
    val frame = remember { mutableLongStateOf(System.nanoTime()) }
    // Opens from straight above, like the 2D radar, then tilts down into the scene.
    val intro = remember { Animatable(0f) }
    val drawn = remember { HashMap<String, Drawn>() }
    val order = remember { ArrayList<Drawn>() }
    var userPitch by remember { mutableStateOf(Camera3D.DEFAULT_PITCH) }
    var userYaw by remember { mutableStateOf(0f) }
    var userDistance by remember { mutableStateOf(Camera3D.DEFAULT_DISTANCE) }
    var lastTickMs by remember { mutableStateOf(0L) }

    val ringStyle = remember(colors.muted) { TextStyle(fontFamily = PlexMono, fontSize = 10.sp, color = colors.muted) }
    val labelStyle = remember(colors.onBackground) { TextStyle(fontFamily = PlexMono, fontSize = 11.sp, color = colors.onBackground) }
    val northStyle = remember(colors.onBackground) {
        TextStyle(fontFamily = PlexMono, fontSize = 11.sp, color = colors.onBackground, fontWeight = FontWeight.Medium)
    }

    LaunchedEffect(Unit) { intro.animateTo(1f, tween(750, easing = FastOutSlowInEasing)) }
    LaunchedEffect(Unit) { while (isActive) withFrameNanos { frame.longValue = it } }
    LaunchedEffect(devices) {
        val added = scene.sync(devices)
        val now = System.currentTimeMillis()
        if (added > 0 && haptics && scene.isPastInitialScan() && now - lastTickMs > 1_200L) {
            lastTickMs = now
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    userYaw += pan.x * 0.25f
                    userPitch = (userPitch + pan.y * 0.18f).coerceIn(Camera3D.MIN_PITCH, Camera3D.MAX_PITCH - 1f)
                    if (zoom != 1f && zoom > 0f) {
                        userDistance = (userDistance / zoom).coerceIn(Camera3D.MIN_DISTANCE, Camera3D.MAX_DISTANCE)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        userYaw = 0f
                        userPitch = Camera3D.DEFAULT_PITCH
                        userDistance = Camera3D.DEFAULT_DISTANCE
                    },
                    onTap = { tap ->
                        val reach = 30.dp.toPx()
                        var best: String? = null
                        var bestDistance = reach * reach
                        for (d in drawn.values) {
                            if (!d.visible || d.entry.goneNs != 0L) continue
                            val dx = d.topX - tap.x
                            val dy = d.topY - tap.y
                            val squared = dx * dx + dy * dy
                            if (squared <= bestDistance) {
                                bestDistance = squared
                                best = d.entry.id
                            }
                        }
                        select(best)
                    },
                )
            },
    ) {
        val now = frame.longValue
        val facing = heading()
        val rotation = if (followCompass && facing != null) facing else 0f
        scene.advance(now, 0f, 0f, 1f, rotation)

        // Gyro tilt: hold the phone flat to look down, raise it to look across.
        val phoneTilt = if (gyroTilt) tilt() else null
        val basePitch = phoneTilt?.coerceIn(Camera3D.MIN_PITCH + 2f, 85f) ?: userPitch
        val baseYaw = userYaw + if (gyroTilt && !followCompass && facing != null) facing else 0f
        val t = intro.value
        camera.pitch = Camera3D.MAX_PITCH + (basePitch - Camera3D.MAX_PITCH) * t
        camera.distance = 3.0f + (userDistance - 3.0f) * t
        camera.yaw = baseYaw * t
        camera.setViewport(size.width, size.height)
        camera.update()

        drawGround(camera, colors.onBackground, colors.isDark, colors.card)
        drawRings3D(camera, scene, units, ringStyle, measurer, colors.onBackground)
        drawDome(camera, colors.onBackground)
        val sweepDegrees = (now % SWEEP_NS_3D).toFloat() / SWEEP_NS_3D * 360f
        if (pulse != ScanPulse.PAUSED) drawSweep3D(camera, sweepDegrees, colors.accent)
        if (facing != null) drawNorth3D(camera, if (followCompass) -facing else 0f, northStyle, measurer)

        // Place every blip, then draw back to front.
        order.clear()
        val live = HashSet<String>()
        for (entry in scene.entries.values) {
            if (entry.alpha <= 0.01f) continue
            live += entry.id
            val d = drawn.getOrPut(entry.id) { Drawn(entry) }
            place(d, entry, camera, rotation)
            if (d.visible) order += d
        }
        drawn.keys.retainAll(live)
        order.sortByDescending { it.depth }

        for (d in order) {
            drawOrb(d, selected = d.entry.id == selectedId, sweepDegrees, pulse, colors.onBackground, colors.accent, colors.isDark)
        }
        drawMe(camera, now, pulse, colors.accent, colors.muted)
        drawLabels3D(order, selectedId, units, measurer, labelStyle, colors.background, colors.onBackground, colors.accent)
    }
}

private fun place(d: Drawn, entry: RadarScene.Entry, camera: Camera3D, rotation: Float) {
    val device = entry.device
    val direction = device.direction
    if (device.source == DeviceSource.GNSS && direction != null) {
        // Satellites sit on the sky dome at their real azimuth and elevation.
        val elevation = device.raw["elevation"]?.toFloatOrNull()?.coerceIn(0f, 90f) ?: 20f
        val az = Math.toRadians((direction.degrees - rotation).toDouble())
        val el = Math.toRadians(elevation.toDouble())
        val x = (DOME_RADIUS * cos(el) * sin(az)).toFloat()
        val y = (DOME_RADIUS * sin(el)).toFloat()
        val z = (DOME_RADIUS * cos(el) * cos(az)).toFloat()
        d.onGround = false
        d.visible = camera.project(x, y, z)
        if (!d.visible) return
        d.topX = camera.sx; d.topY = camera.sy; d.depth = camera.depth
        d.baseX = d.topX; d.baseY = d.topY
        d.radius = ORB_RADIUS * 0.8f * camera.scaleAt(camera.depth) * entry.scale
        return
    }
    // The 2D scene's unit position: x right, y down the screen, so forward is -y.
    val gx = entry.x
    val gz = -entry.y
    d.onGround = true
    if (!camera.project(gx, 0f, gz)) {
        d.visible = false
        return
    }
    d.baseX = camera.sx; d.baseY = camera.sy
    val h = stemHeight(device) * entry.scale
    d.visible = camera.project(gx, h, gz)
    if (!d.visible) return
    d.topX = camera.sx; d.topY = camera.sy; d.depth = camera.depth
    d.radius = ORB_RADIUS * camera.scaleAt(camera.depth) * entry.scale
}

private fun DrawScope.circlePath(camera: Camera3D, radius: Float, y: Float = 0f, segments: Int = 72): Path? {
    val path = Path()
    var started = false
    for (i in 0..segments) {
        val a = i * 2.0 * Math.PI / segments
        if (!camera.project((radius * sin(a)).toFloat(), y, (radius * cos(a)).toFloat())) {
            started = false
            continue
        }
        if (!started) {
            path.moveTo(camera.sx, camera.sy)
            started = true
        } else {
            path.lineTo(camera.sx, camera.sy)
        }
    }
    return path
}

private fun DrawScope.drawGround(camera: Camera3D, ink: Color, dark: Boolean, card: Color) {
    val disk = circlePath(camera, 1f) ?: return
    disk.close()
    drawPath(disk, if (dark) card.copy(alpha = 0.55f) else ink.copy(alpha = 0.025f))
    // Spokes every 30 degrees.
    for (k in 0 until 12) {
        val a = k * Math.PI / 6
        val sa = sin(a).toFloat()
        val ca = cos(a).toFloat()
        if (!camera.project(sa * RadarMath.CENTER_GAP, 0f, ca * RadarMath.CENTER_GAP)) continue
        val start = Offset(camera.sx, camera.sy)
        if (!camera.project(sa, 0f, ca)) continue
        drawLine(ink.copy(alpha = 0.06f), start, Offset(camera.sx, camera.sy), 1.dp.toPx())
    }
}

private fun DrawScope.drawRings3D(
    camera: Camera3D,
    scene: RadarScene,
    units: DistanceUnit,
    style: TextStyle,
    measurer: androidx.compose.ui.text.TextMeasurer,
    ink: Color,
) {
    val range = scene.displayRange
    // Soft glow: a wide faint stroke under a thin one.
    for (meters in RadarMath.rings(range)) {
        val r = RadarMath.fraction(meters, range, scene.scale)
        val path = circlePath(camera, r) ?: continue
        drawPath(path, ink.copy(alpha = 0.035f), style = Stroke(7.dp.toPx()))
        drawPath(path, ink.copy(alpha = 0.05f), style = Stroke(3.dp.toPx()))
        drawPath(path, ink.copy(alpha = 0.2f), style = Stroke(1.dp.toPx()))
        // Labels on the near side, where perspective spreads the rings furthest apart.
        if (camera.project(0f, 0f, -r)) {
            val layout = measurer.measure(ringLabel(meters, units), style, maxLines = 1)
            drawText(layout, topLeft = Offset(camera.sx + 4.dp.toPx(), camera.sy + 1.dp.toPx()))
        }
    }
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
    circlePath(camera, RadarMath.NETWORK_LOW)?.let {
        drawPath(it, ink.copy(alpha = 0.14f), style = Stroke(1.dp.toPx(), pathEffect = dash))
    }
    circlePath(camera, 1f)?.let { drawPath(it, ink.copy(alpha = 0.16f), style = Stroke(1.dp.toPx())) }
}

/** A faint sky dome: the horizon, two elevation circles and four meridians. */
private fun DrawScope.drawDome(camera: Camera3D, ink: Color) {
    val color = ink.copy(alpha = 0.07f)
    val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()))
    for (elevation in floatArrayOf(0f, 30f, 60f)) {
        val el = Math.toRadians(elevation.toDouble())
        circlePath(camera, (DOME_RADIUS * cos(el)).toFloat(), (DOME_RADIUS * sin(el)).toFloat(), 64)?.let {
            drawPath(it, color, style = Stroke(1.dp.toPx(), pathEffect = dash))
        }
    }
    for (k in 0 until 4) {
        val az = k * Math.PI / 2
        val path = Path()
        var started = false
        for (i in 0..24) {
            val el = i * Math.PI / 2 / 24
            val x = (DOME_RADIUS * cos(el) * sin(az)).toFloat()
            val y = (DOME_RADIUS * sin(el)).toFloat()
            val z = (DOME_RADIUS * cos(el) * cos(az)).toFloat()
            if (!camera.project(x, y, z)) {
                started = false
                continue
            }
            if (started) path.lineTo(camera.sx, camera.sy) else path.moveTo(camera.sx, camera.sy)
            started = true
        }
        drawPath(path, color, style = Stroke(1.dp.toPx(), pathEffect = dash))
    }
}

/** The sweep as a fading wedge across the disk, with a bright leading edge. */
private fun DrawScope.drawSweep3D(camera: Camera3D, sweepDegrees: Float, accent: Color) {
    val slices = 16
    val span = 70f
    for (i in 0 until slices) {
        val a0 = Math.toRadians((sweepDegrees - span * (i + 1) / slices).toDouble())
        val a1 = Math.toRadians((sweepDegrees - span * i / slices).toDouble())
        val path = Path()
        if (!camera.project(0f, 0f, 0f)) return
        path.moveTo(camera.sx, camera.sy)
        var ok = true
        for (s in 0..4) {
            val a = a0 + (a1 - a0) * s / 4
            if (!camera.project(sin(a).toFloat(), 0f, cos(a).toFloat())) { ok = false; break }
            path.lineTo(camera.sx, camera.sy)
        }
        if (!ok) continue
        path.close()
        drawPath(path, accent.copy(alpha = 0.16f * (1f - i / slices.toFloat())))
    }
    val lead = Math.toRadians(sweepDegrees.toDouble())
    if (!camera.project(0f, 0f, 0f)) return
    val center = Offset(camera.sx, camera.sy)
    if (!camera.project(sin(lead).toFloat(), 0f, cos(lead).toFloat())) return
    drawLine(accent.copy(alpha = 0.7f), center, Offset(camera.sx, camera.sy), 1.5.dp.toPx(), StrokeCap.Round)
}

private fun DrawScope.drawNorth3D(
    camera: Camera3D,
    northDegrees: Float,
    style: TextStyle,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    val a = Math.toRadians(northDegrees.toDouble())
    if (!camera.project((1.08f * sin(a)).toFloat(), 0f, (1.08f * cos(a)).toFloat())) return
    val layout = measurer.measure("N", style, maxLines = 1)
    drawText(layout, topLeft = Offset(camera.sx - layout.size.width / 2f, camera.sy - layout.size.height / 2f), alpha = 0.75f)
}

private fun DrawScope.drawOrb(
    d: Drawn,
    selected: Boolean,
    sweepDegrees: Float,
    pulse: ScanPulse,
    ink: Color,
    accent: Color,
    dark: Boolean,
) {
    val entry = d.entry
    val device = entry.device
    // Brighten as the sweep passes, like the 2D radar.
    val blipDegrees = Math.toDegrees(entry.angle.toDouble()).toFloat()
    val behind = ((sweepDegrees - blipDegrees) % 360f + 360f) % 360f
    val lit = if (pulse == ScanPulse.PAUSED || !d.onGround) 0f else exp(-behind / 360f * 4f / 1.5f)
    val known = device.direction != null
    val alpha = entry.alpha * if (selected) 1f else (if (known) 0.78f else 0.55f) + 0.22f * lit
    val color = typeColor(device.type, dark)
    val r = d.radius.coerceAtLeast(2.5.dp.toPx())

    if (d.onGround) {
        // Shadow on the ground, then the stem up to the orb.
        val w = r * 2.2f
        drawOval(
            ink.copy(alpha = 0.10f * entry.alpha),
            topLeft = Offset(d.baseX - w / 2f, d.baseY - w * 0.18f),
            size = Size(w, w * 0.36f),
        )
        if (device.distance?.measured == true) {
            drawOval(
                accent.copy(alpha = entry.alpha),
                topLeft = Offset(d.baseX - w * 0.7f, d.baseY - w * 0.25f),
                size = Size(w * 1.4f, w * 0.5f),
                style = Stroke(1.5.dp.toPx()),
            )
        }
        drawLine(ink.copy(alpha = 0.3f * entry.alpha), Offset(d.baseX, d.baseY), Offset(d.topX, d.topY), 1.dp.toPx())
    }
    val center = Offset(d.topX, d.topY)
    if (selected) {
        drawCircle(accent.copy(alpha = 0.18f * entry.alpha), r + 9.dp.toPx(), center)
        drawCircle(accent.copy(alpha = entry.alpha), r + 4.dp.toPx(), center, style = Stroke(2.dp.toPx()))
    }
    drawCircle(color.copy(alpha = alpha.coerceIn(0f, 1f)), r, center)
    // A small highlight so it reads as a sphere.
    drawCircle(Color.White.copy(alpha = 0.35f * alpha.coerceIn(0f, 1f)), r * 0.38f, center + Offset(-r * 0.3f, -r * 0.32f))
    // A real direction gets a solid outline; an estimated angle stays soft.
    if (known) drawCircle(ink.copy(alpha = 0.8f * entry.alpha), r, center, style = Stroke(1.2.dp.toPx()))
}

private fun DrawScope.drawMe(camera: Camera3D, nowNs: Long, pulse: ScanPulse, accent: Color, muted: Color) {
    if (!camera.project(0f, 0f, 0f)) return
    val center = Offset(camera.sx, camera.sy)
    val base = 5.dp.toPx()
    if (pulse == ScanPulse.PAUSED) {
        drawCircle(muted, base, center, style = Stroke(1.5.dp.toPx()))
        return
    }
    val phase = (nowNs % 2_000_000_000L).toFloat() / 2_000_000_000L
    val ring = 0.02f + phase * 0.12f
    val tilt = sin(Math.toRadians(camera.pitch.toDouble())).toFloat().coerceIn(0.15f, 1f)
    val w = ring * camera.scaleAt(camera.depth) * 2f
    drawOval(
        accent.copy(alpha = (1f - phase) * 0.4f),
        topLeft = Offset(center.x - w / 2f, center.y - w * tilt / 2f),
        size = Size(w, w * tilt),
        style = Stroke(1.2.dp.toPx()),
    )
    drawCircle(accent, base, center)
}

private fun DrawScope.drawLabels3D(
    order: List<Drawn>,
    selectedId: String?,
    units: DistanceUnit,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    background: Color,
    ink: Color,
    accent: Color,
) {
    val chosen = order
        .filter { it.entry.goneNs == 0L && it.entry.alpha > 0.5f }
        .sortedWith(
            compareBy(
                { it.entry.id != selectedId },
                { !it.entry.device.hasRealName },
                { it.entry.device.distance?.meters ?: Float.MAX_VALUE },
            ),
        )
        .take(LABELS_3D)
    val placed = ArrayList<Rect>()
    val padX = 4.dp.toPx()
    val padY = 1.dp.toPx()
    for (d in chosen) {
        val selected = d.entry.id == selectedId
        val layout = measurer.measure(labelText(d.entry.device, units), style, maxLines = 1)
        val w = layout.size.width + padX * 2
        val h = layout.size.height + padY * 2
        val rect = Rect(d.topX - w / 2f, d.topY - d.radius - h - 6.dp.toPx(), d.topX + w / 2f, d.topY - d.radius - 6.dp.toPx())
        if (!selected && placed.any { it.overlaps(rect) }) continue
        placed += rect
        drawRoundRect(
            background.copy(alpha = 0.86f * d.entry.alpha),
            topLeft = rect.topLeft,
            size = rect.size,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
        )
        drawText(
            layout,
            color = if (selected) accent else ink,
            topLeft = Offset(rect.left + padX, rect.top + padY),
            alpha = d.entry.alpha,
        )
    }
}
