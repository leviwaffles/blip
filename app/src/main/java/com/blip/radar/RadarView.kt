package com.blip.radar

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Watch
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blip.data.DistanceUnit
import com.blip.model.Device
import com.blip.model.DeviceType
import com.blip.scan.BearingEstimator
import com.blip.theme.Blip
import com.blip.theme.PlexMono
import com.blip.ui.formatDistance
import kotlinx.coroutines.isActive
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

enum class ScanPulse { SCANNING, LIMITED, PAUSED }

fun iconFor(type: DeviceType): ImageVector = when (type) {
    DeviceType.PHONE -> Icons.Outlined.Smartphone
    DeviceType.EARBUDS -> Icons.Outlined.Headphones
    DeviceType.WATCH -> Icons.Outlined.Watch
    DeviceType.TV -> Icons.Outlined.Tv
    DeviceType.SPEAKER -> Icons.Outlined.Speaker
    DeviceType.LAPTOP -> Icons.Outlined.Laptop
    DeviceType.ROUTER -> Icons.Outlined.Router
    DeviceType.TRACKER -> Icons.Outlined.Sell
    DeviceType.CAR -> Icons.Outlined.DirectionsCar
    DeviceType.PRINTER -> Icons.Outlined.Print
    DeviceType.CELL_TOWER -> Icons.Outlined.CellTower
    DeviceType.SATELLITE -> Icons.Outlined.SatelliteAlt
    DeviceType.NFC_TAG -> Icons.Outlined.Nfc
    DeviceType.UNKNOWN -> Icons.Outlined.Memory
}

private const val SWEEP_SECONDS = 4f
private const val SWEEP_NS = 4_000_000_000L
private const val PULSE_NS = 2_000_000_000L
private const val LIMITED_PULSE_NS = 3_600_000_000L
private const val LIT_DECAY_SECONDS = 1.5f
private const val LABEL_COUNT = 5
private const val LABEL_PAD_X = 4
private const val LABEL_PAD_Y = 1
private const val LABEL_INTERVAL_NS = 350_000_000L
private const val MAX_LABEL_CHARS = 15

@Composable
fun RadarView(
    scene: RadarScene,
    devices: List<Device>,
    selectedId: String?,
    units: DistanceUnit,
    ringScale: RingScale,
    pulse: ScanPulse,
    haptics: Boolean,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    /** The way the phone faces, read every frame. Null without a compass. */
    heading: () -> Float? = { null },
    followCompass: Boolean = false,
    /** Headings covered so far by a direction sweep, read every frame. Null when not sweeping. */
    sweepCovered: () -> BooleanArray? = { null },
) {
    val colors = Blip.colors
    val view = LocalView.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer(cacheSize = 192)
    val select by rememberUpdatedState(onSelect)
    // Starts on the frame clock, because the scene outlives this view when switching to the list.
    val frame = remember { mutableLongStateOf(System.nanoTime()) }
    val scopeBrush = remember { ScopeBrush() }
    var lastTickMs by remember { mutableStateOf(0L) }

    val painters: Map<DeviceType, VectorPainter> =
        DeviceType.entries.associateWith { rememberVectorPainter(iconFor(it)) }
    val iconPx = with(density) { 15.dp.roundToPx() }
    val icons = remember(iconPx) {
        painters.mapValues { (_, painter) ->
            val image = ImageBitmap(iconPx, iconPx)
            CanvasDrawScope().draw(
                density, layoutDirection, GraphicsCanvas(image), Size(iconPx.toFloat(), iconPx.toFloat()),
            ) {
                with(painter) { draw(size, colorFilter = ColorFilter.tint(Color.White)) }
            }
            image
        }
    }
    val inkFilter = remember(colors.onBackground) { ColorFilter.tint(colors.onBackground) }
    val accentFilter = remember(colors.accent) { ColorFilter.tint(colors.accent) }
    val sweepBrush = remember(colors.accent) {
        Brush.sweepGradient(
            0f to Color.Transparent,
            0.62f to Color.Transparent,
            1f to colors.accent.copy(alpha = if (colors.isDark) 0.30f else 0.20f),
        )
    }
    val ringStyle = remember(colors.muted) {
        TextStyle(fontFamily = PlexMono, fontSize = 10.sp, color = colors.muted)
    }
    val northStyle = remember(colors.onBackground) {
        TextStyle(fontFamily = PlexMono, fontSize = 11.sp, color = colors.onBackground, fontWeight = FontWeight.Medium)
    }
    val labelStyle = remember(colors.onBackground) {
        TextStyle(fontFamily = PlexMono, fontSize = 11.sp, color = colors.onBackground)
    }

    LaunchedEffect(Unit) {
        while (isActive) withFrameNanos { frame.longValue = it }
    }
    LaunchedEffect(ringScale) { scene.scale = ringScale }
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
                detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) scene.pinch(zoom) }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { scene.resetZoom() },
                    onTap = { select(scene.hit(it.x, it.y, 30.dp.toPx())) },
                )
            },
    ) {
        val now = frame.longValue
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = min(size.width, size.height) / 2f - 4.dp.toPx()
        if (radius <= 0f) return@Canvas
        val facing = heading()
        val rotation = if (followCompass && facing != null) facing else 0f
        scene.advance(now, center.x, center.y, radius, rotation)

        if (colors.isDark) {
            drawCircle(scopeBrush.get(colors.card, colors.background, center, radius), radius, center)
        }
        drawRings(scene, center, radius, units, measurer, ringStyle, colors.onBackground)
        if (facing != null) drawCompass(center, radius, facing, followCompass, measurer, northStyle, colors.onBackground, colors.accent)
        sweepCovered()?.let { drawSweepRing(it, center, radius, rotation, colors.onBackground, colors.accent) }

        // Whole-number nanoseconds: a float clock loses precision once the phone has been up a while.
        val sweepDegrees = (now % SWEEP_NS).toFloat() / SWEEP_NS * 360f
        if (pulse != ScanPulse.PAUSED) {
            rotate(sweepDegrees - 90f, center) {
                drawCircle(sweepBrush, radius, center)
                drawLine(
                    color = colors.accent.copy(alpha = 0.7f),
                    start = center,
                    end = Offset(center.x + radius, center.y),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        val selected = selectedId?.let(scene.entries::get)
        for (entry in scene.entries.values) {
            if (entry.id != selectedId) {
                drawBlip(entry, false, sweepDegrees, pulse, icons, inkFilter, accentFilter, colors.onBackground, colors.accent)
            }
        }
        selected?.let {
            drawBlip(it, true, sweepDegrees, pulse, icons, inkFilter, accentFilter, colors.onBackground, colors.accent)
        }
        drawCenter(center, now, pulse, colors.accent, colors.muted)

        if (now - scene.lastLabelNs > LABEL_INTERVAL_NS) {
            scene.lastLabelNs = now
            scene.labels = computeLabels(
                scene, selectedId, units, size, measurer, labelStyle, 14.dp.toPx(),
                LABEL_PAD_X.dp.toPx(), LABEL_PAD_Y.dp.toPx(), 10.dp.toPx(),
            )
        }
        val padX = LABEL_PAD_X.dp.toPx()
        val padY = LABEL_PAD_Y.dp.toPx()
        for ((id, spot) in scene.labels) {
            val entry = scene.entries[id] ?: continue
            val layout = measurer.measure(labelText(entry.device, units), labelStyle, maxLines = 1)
            // Spots are relative to the blip, so labels glide with it between placement passes.
            val topLeft = Offset(entry.x + spot.x, entry.y + spot.y)
            drawRoundRect(
                color = colors.background.copy(alpha = 0.86f * entry.alpha),
                topLeft = topLeft,
                size = Size(layout.size.width + padX * 2f, layout.size.height + padY * 2f),
                cornerRadius = CornerRadius(4.dp.toPx()),
            )
            drawText(
                layout,
                color = if (id == selectedId) colors.accent else colors.onBackground,
                topLeft = topLeft + Offset(padX, padY),
                alpha = entry.alpha * if (id == selectedId) 1f else 0.85f,
            )
        }
    }
}

/** Reuses the dark-mode scope gradient until its size or colors change. */
private class ScopeBrush {
    private var brush: Brush? = null
    private var key: List<Any>? = null

    fun get(inner: Color, outer: Color, center: Offset, radius: Float): Brush {
        val wanted = listOf(inner, outer, center, radius)
        brush?.takeIf { key == wanted }?.let { return it }
        return Brush.radialGradient(listOf(inner, outer), center, radius).also {
            brush = it
            key = wanted
        }
    }
}

internal fun labelText(device: Device, units: DistanceUnit): String {
    val name = if (device.hasRealName) device.displayName else device.type.label
    val short = if (name.length > MAX_LABEL_CHARS) name.take(MAX_LABEL_CHARS - 1) + "…" else name
    val distance = device.distance?.let { formatDistance(it, units) }
    return if (distance != null) "$short $distance" else short
}

private fun computeLabels(
    scene: RadarScene,
    selectedId: String?,
    units: DistanceUnit,
    size: Size,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    gap: Float,
    padX: Float,
    padY: Float,
    blipReach: Float,
): Map<String, LabelSpot> {
    val live = scene.entries.values.filter { it.goneNs == 0L && it.alpha > 0.5f }
    // The selected device first, then named devices before anonymous ones, nearest first.
    val chosen = live
        .sortedWith(
            compareBy(
                { it.id != selectedId },
                { !it.device.hasRealName },
                { it.device.distance?.meters ?: Float.MAX_VALUE },
            ),
        )
        .take(LABEL_COUNT)
    val requests = chosen.map { entry ->
        val measured: IntSize = measurer.measure(labelText(entry.device, units), style, maxLines = 1).size
        LabelRequest(
            entry.id, entry.x, entry.y,
            measured.width + padX * 2f,
            measured.height + padY * 2f,
        )
    }
    val obstacles = live.map {
        LabelObstacle(it.id, it.x - blipReach, it.y - blipReach, it.x + blipReach, it.y + blipReach)
    }
    val spots = RadarMath.placeLabels(
        requests, size.width, size.height, gap, scene.labels.mapValues { it.value.side }, obstacles,
    )
    return spots.mapValues { (id, spot) ->
        val entry = scene.entries.getValue(id)
        spot.copy(x = spot.x - entry.x, y = spot.y - entry.y)
    }
}

private fun DrawScope.drawRings(
    scene: RadarScene,
    center: Offset,
    radius: Float,
    units: DistanceUnit,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    ink: Color,
) {
    val ringColor = ink.copy(alpha = 0.10f)
    val stroke = Stroke(width = 1.dp.toPx())
    val range = scene.displayRange
    for (meters in RadarMath.rings(range)) {
        val r = RadarMath.fraction(meters, range, scene.scale) * radius
        drawCircle(ringColor, r, center, style = stroke)
        drawRingLabel(ringLabel(meters, units), center, r, measurer, style)
    }
    drawRingLabel(rangeLabel(range, units) + "+", center, RadarMath.BEYOND_HIGH * radius, measurer, style)

    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
    drawCircle(
        ink.copy(alpha = 0.14f), RadarMath.NETWORK_LOW * radius, center,
        style = Stroke(width = 1.dp.toPx(), pathEffect = dash),
    )
    drawCircle(ink.copy(alpha = 0.14f), radius, center, style = stroke)
}

private fun DrawScope.drawRingLabel(
    text: String,
    center: Offset,
    r: Float,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
) {
    val layout: TextLayoutResult = measurer.measure(text, style, maxLines = 1)
    drawText(layout, topLeft = Offset(center.x + 4.dp.toPx(), center.y - r + 1.dp.toPx()))
}

internal fun ringLabel(meters: Float, units: DistanceUnit): String = when (units) {
    DistanceUnit.METERS ->
        if (meters < 1f) "~${(meters * 10).roundToInt() / 10f} m" else "~${meters.roundToInt()} m"
    DistanceUnit.FEET -> "~${roundedFeet(meters)} ft"
}

/** The radar's range in rounded units, matching how the rings are labeled. */
fun rangeLabel(range: Float, units: DistanceUnit): String = when (units) {
    DistanceUnit.METERS -> "${range.roundToInt()} m"
    DistanceUnit.FEET -> "${roundedFeet(range)} ft"
}

private fun roundedFeet(meters: Float): Int {
    val feet = meters * 3.28084f
    return when {
        feet < 20f -> feet.roundToInt()
        feet < 200f -> (feet / 5f).roundToInt() * 5
        else -> (feet / 10f).roundToInt() * 10
    }
}

private fun DrawScope.drawBlip(
    entry: RadarScene.Entry,
    selected: Boolean,
    sweepDegrees: Float,
    pulse: ScanPulse,
    icons: Map<DeviceType, ImageBitmap>,
    inkFilter: ColorFilter,
    accentFilter: ColorFilter,
    ink: Color,
    accent: Color,
) {
    if (entry.alpha <= 0.01f) return
    val blipDegrees = Math.toDegrees(entry.angle.toDouble()).toFloat()
    val behind = ((sweepDegrees - blipDegrees) % 360f + 360f) % 360f
    val sincePass = behind / 360f * SWEEP_SECONDS
    val lit = if (pulse == ScanPulse.PAUSED) 0f else exp(-sincePass / LIT_DECAY_SECONDS)
    val brightness = if (selected) 1f else 0.42f + 0.58f * lit
    val alpha = entry.alpha * brightness
    val center = Offset(entry.x, entry.y)
    val measured = entry.device.distance?.measured == true
    val known = entry.hasRealDirection
    val halo = 12.dp.toPx() * entry.scale

    // Soft halo for an estimated angle. A real direction gets a solid disc and a heading tick.
    if (known) {
        drawCircle(ink.copy(alpha = alpha * 0.16f), halo, center)
        drawCircle(ink.copy(alpha = alpha * 0.8f), halo, center, style = Stroke(1.2.dp.toPx()))
        val outward = Offset(
            kotlin.math.sin(entry.angle),
            -kotlin.math.cos(entry.angle),
        )
        drawLine(
            ink.copy(alpha = alpha),
            center + outward * halo,
            center + outward * (halo + 5.dp.toPx()),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round,
        )
    } else {
        drawCircle(ink.copy(alpha = alpha * 0.05f), halo, center)
        drawCircle(ink.copy(alpha = alpha * 0.06f), halo * 0.72f, center)
    }
    if (measured) {
        drawCircle(accent.copy(alpha = alpha), halo + 2.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
    }
    if (selected) {
        drawCircle(accent.copy(alpha = entry.alpha * 0.14f), halo + 7.dp.toPx(), center)
        drawCircle(accent.copy(alpha = entry.alpha), halo + 4.dp.toPx(), center, style = Stroke(2.dp.toPx()))
    }

    val image = icons[entry.device.type] ?: return
    val iconSize = (image.width * entry.scale).roundToInt()
    if (iconSize <= 0) return
    drawImage(
        image = image,
        dstOffset = androidx.compose.ui.unit.IntOffset(
            (entry.x - iconSize / 2f).roundToInt(),
            (entry.y - iconSize / 2f).roundToInt(),
        ),
        dstSize = IntSize(iconSize, iconSize),
        alpha = alpha.coerceIn(0f, 1f),
        colorFilter = if (selected) accentFilter else inkFilter,
    )
}

private fun DrawScope.drawCenter(center: Offset, nowNs: Long, pulse: ScanPulse, accent: Color, muted: Color) {
    val base = 5.dp.toPx()
    when (pulse) {
        ScanPulse.PAUSED ->
            drawCircle(muted, base, center, style = Stroke(1.5.dp.toPx()))
        ScanPulse.SCANNING, ScanPulse.LIMITED -> {
            val period = if (pulse == ScanPulse.SCANNING) PULSE_NS else LIMITED_PULSE_NS
            val phase = (nowNs % period).toFloat() / period
            val color = if (pulse == ScanPulse.SCANNING) accent else muted
            drawCircle(
                color.copy(alpha = (1f - phase) * 0.35f),
                base + phase * 16.dp.toPx(),
                center,
                style = Stroke(1.2.dp.toPx()),
            )
            drawCircle(color, base, center)
        }
    }
}

/**
 * Following the compass, up is the way you face and an N marks north on the edge.
 * With north up, a thin line shows the way you face instead.
 */
private fun DrawScope.drawCompass(
    center: Offset,
    radius: Float,
    heading: Float,
    follow: Boolean,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    ink: Color,
    accent: Color,
) {
    val northRadians = Math.toRadians((if (follow) -heading else 0f).toDouble()).toFloat()
    val inset = radius - 13.dp.toPx()
    val layout = measurer.measure("N", style, maxLines = 1)
    val at = Offset(center.x + inset * kotlin.math.sin(northRadians), center.y - inset * kotlin.math.cos(northRadians))
    drawText(layout, topLeft = at - Offset(layout.size.width / 2f, layout.size.height / 2f), alpha = 0.75f)

    val faceRadians = Math.toRadians((if (follow) 0f else heading).toDouble()).toFloat()
    val dir = Offset(kotlin.math.sin(faceRadians), -kotlin.math.cos(faceRadians))
    if (follow) {
        // A small accent notch at the top edge: straight ahead.
        drawLine(accent, center + dir * (radius - 6.dp.toPx()), center + dir * (radius + 2.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
    } else {
        drawLine(
            ink.copy(alpha = 0.22f), center + dir * 10.dp.toPx(), center + dir * radius, 1.dp.toPx(),
            StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())),
        )
        drawLine(accent, center + dir * (radius - 6.dp.toPx()), center + dir * (radius + 2.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
    }
}

/** The sweep guide: a ring around the radar that fills in as you turn through each heading. */
private fun DrawScope.drawSweepRing(
    covered: BooleanArray,
    center: Offset,
    radius: Float,
    rotation: Float,
    ink: Color,
    accent: Color,
) {
    val width = 5.dp.toPx()
    val r = radius - width / 2f
    val topLeft = Offset(center.x - r, center.y - r)
    val arcSize = Size(r * 2f, r * 2f)
    drawCircle(ink.copy(alpha = 0.08f), r, center, style = Stroke(width))
    val step = 360f / BearingEstimator.BINS
    covered.forEachIndexed { index, done ->
        if (!done) return@forEachIndexed
        // Canvas arcs start at 3 o'clock; radar angles start at 12.
        drawArc(
            accent, index * step - rotation - 90f, step + 0.6f, false, topLeft, arcSize,
            style = Stroke(width, cap = StrokeCap.Butt),
        )
    }
}
