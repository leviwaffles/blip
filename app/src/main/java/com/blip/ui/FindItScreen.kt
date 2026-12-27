package com.blip.ui

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blip.BlipApp
import com.blip.data.BlipSettings
import com.blip.model.Device
import com.blip.model.DirectionSource
import com.blip.system.HeadingMath
import com.blip.theme.Blip
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.exp
import kotlin.math.roundToInt

/** Smooths raw readings for Find it: a quick average to follow, a slow one to compare against. */
@Stable
class HotCold {
    var fast by mutableStateOf<Float?>(null)
        private set
    var slow: Float? = null
        private set
    var lastMs by mutableLongStateOf(0L)
        private set
    private var firstMs = 0L

    fun add(rssi: Int, nowMs: Long) {
        val dt = if (lastMs == 0L) 0f else ((nowMs - lastMs) / 1000f).coerceIn(0f, 5f)
        if (firstMs == 0L) firstMs = nowMs
        fast = ease(fast, rssi.toFloat(), dt, FAST_SECONDS)
        slow = ease(slow, rssi.toFloat(), dt, SLOW_SECONDS)
        lastMs = nowMs
    }

    /** 0 far to 1 very close, from the quick average. */
    fun proximity(): Float = fast?.let(::proximityOf) ?: 0f

    fun trend(nowMs: Long): Trend {
        val f = fast ?: return Trend.LISTENING
        val s = slow ?: return Trend.LISTENING
        return when {
            nowMs - lastMs > LOST_MS -> Trend.LOST
            nowMs - firstMs < WARMUP_MS -> Trend.LISTENING
            f - s > 1.5f -> Trend.WARMER
            f - s < -1.5f -> Trend.COLDER
            else -> Trend.STEADY
        }
    }

    private fun ease(current: Float?, value: Float, dt: Float, tau: Float): Float =
        if (current == null) value else current + (value - current) * (1f - exp(-dt / tau))

    companion object {
        const val FAST_SECONDS = 0.8f
        const val SLOW_SECONDS = 4f
        const val LOST_MS = 8_000L
        const val WARMUP_MS = 2_500L

        fun proximityOf(rssi: Float): Float = ((rssi + 95f) / 55f).coerceIn(0f, 1f)

        /** Time between pulses: slow and lazy far away, a rapid tick right next to it. */
        fun pulseIntervalMs(proximity: Float): Long {
            val p = Math.pow(proximity.coerceIn(0f, 1f).toDouble(), 1.4).toFloat()
            return (1_400f + (110f - 1_400f) * p).roundToInt().toLong()
        }
    }
}

enum class Trend(val label: String) {
    LISTENING("Listening…"),
    WARMER("Warmer"),
    COLDER("Colder"),
    STEADY("Steady"),
    LOST("Signal lost"),
}

@Composable
fun FindItScreen(
    app: BlipApp,
    device: Device,
    settings: BlipSettings,
    onClose: () -> Unit,
    onFindDirection: () -> Unit,
) {
    val colors = Blip.colors
    val context = LocalContext.current
    val view = LocalView.current
    val hotCold = remember(device.id) { HotCold() }
    val current by rememberUpdatedState(device)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val frame = remember { mutableLongStateOf(0L) }
    val beepOn by rememberUpdatedState(settings.findBeep)
    val hapticsOn by rememberUpdatedState(settings.haptics)
    val sweepBlock = app.signal.sweepBlock(device, app.compass.isAvailable)

    BackHandler(onBack = onClose)

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(device.id) {
        app.signal.readings(device).collect { hotCold.add(it.rssi, System.currentTimeMillis()) }
    }
    LaunchedEffect(Unit) {
        while (isActive) withFrameNanos { frame.longValue = it }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }

    // Geiger-style pulses: haptic and optional beep, faster as the signal gets stronger.
    val vibrator = remember {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            ?: context.getSystemService(Vibrator::class.java)
    }
    val tone = remember { mutableStateOf<ToneGenerator?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            tone.value?.release()
            tone.value = null
        }
    }
    LaunchedEffect(device.id) {
        while (isActive) {
            val stamp = System.currentTimeMillis()
            val live = hotCold.lastMs != 0L && stamp - hotCold.lastMs < HotCold.LOST_MS
            val p = hotCold.proximity()
            if (live) {
                if (hapticsOn && vibrator?.hasVibrator() == true) {
                    val amplitude = (50 + 205 * p).roundToInt().coerceIn(1, 255)
                    runCatching { vibrator.vibrate(VibrationEffect.createOneShot(14, amplitude)) }
                }
                if (beepOn) {
                    val generator = tone.value ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }
                        .getOrNull()?.also { tone.value = it }
                    runCatching { generator?.startTone(ToneGenerator.TONE_PROP_BEEP, 30) }
                }
            }
            delay(if (live) HotCold.pulseIntervalMs(p) else 500L)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            // Swallows touches so nothing underneath reacts.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Find it", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                    Text(
                        text = current.displayName + " · " + shortSource(current.source),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.muted,
                    )
                }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close Find it") }
            }

            val trend = hotCold.trend(now)
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val distance = current.distance
                Text(
                    text = distance?.let { formatDistance(it, settings.units) } ?: "No distance",
                    style = MaterialTheme.typography.displayMedium.copy(fontSize = 56.sp),
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = when {
                        distance == null -> "only signal strength to go on"
                        distance.measured -> "measured"
                        else -> "estimated · ${confidenceLabel(distance.confidence)} confidence"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (distance?.measured == true) colors.accent else colors.muted,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = trend.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (trend == Trend.WARMER) colors.accent else colors.onBackground,
                )
            }

            Box(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                PulseView(
                    hotCold = hotCold,
                    frameNs = { frame.longValue },
                    bearing = current.direction?.degrees,
                    heading = { app.compass.heading },
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                )
            }

            current.direction?.let { direction ->
                Text(
                    text = when (direction.source) {
                        DirectionSource.SWEEP ->
                            "Arrow from your sweep · ${confidenceLabel(direction.confidence)} confidence · " +
                                "${((now - direction.timeMs) / 60_000L).coerceAtLeast(0)} min ago"
                        DirectionSource.SATELLITE -> "Arrow shows the real direction"
                    } + if (app.compass.heading == null) " · no compass reading" else "",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            }

            SignalMeter(hotCold.fast, Modifier.padding(horizontal = 24.dp, vertical = 16.dp))

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToggleChip("Haptics", settings.haptics) { app.settings.setHaptics(it) }
                ToggleChip("Beep", settings.findBeep) { app.settings.setFindBeep(it) }
                Spacer(Modifier.weight(1f))
                if (sweepBlock == null) SmallAction("Find direction", onFindDirection)
            }
            if (sweepBlock != null && current.direction == null) {
                Text(
                    text = "No direction: " + sweepBlock.message.replaceFirstChar { it.lowercase() },
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            }
        }
    }
}

/** Rings that ripple outward with each pulse, plus the direction arrow when one is known. */
@Composable
private fun PulseView(
    hotCold: HotCold,
    frameNs: () -> Long,
    bearing: Float?,
    heading: () -> Float?,
    modifier: Modifier = Modifier,
) {
    val colors = Blip.colors
    val phase = remember { floatArrayOf(0f) }
    val last = remember { longArrayOf(0L) }
    Canvas(modifier) {
        val now = frameNs()
        val dt = if (last[0] == 0L || now == 0L) 0f else ((now - last[0]) / 1e9f).coerceIn(0f, 0.1f)
        last[0] = now
        val p = hotCold.proximity()
        val live = hotCold.lastMs != 0L && System.currentTimeMillis() - hotCold.lastMs < HotCold.LOST_MS
        val period = HotCold.pulseIntervalMs(p) / 1000f
        if (live) phase[0] = (phase[0] + dt / period) % 1f

        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f
        val core = radius * (0.18f + 0.22f * p)
        drawCircle(colors.divider, radius, center, style = Stroke(1.dp.toPx()))
        drawCircle(colors.divider, radius * 0.66f, center, style = Stroke(1.dp.toPx()))
        drawCircle(colors.divider, radius * 0.33f, center, style = Stroke(1.dp.toPx()))
        if (live) {
            for (k in 0..2) {
                val t = (phase[0] + k / 3f) % 1f
                drawCircle(
                    colors.accent.copy(alpha = (1f - t) * (0.15f + 0.35f * p)),
                    core + (radius - core) * t,
                    center,
                    style = Stroke(2.dp.toPx()),
                )
            }
        }
        drawCircle(colors.accent.copy(alpha = if (live) 0.18f + 0.5f * p else 0.08f), core, center)

        val facing = heading()
        if (bearing != null && facing != null) {
            rotate(HeadingMath.delta(facing, bearing), center) {
                val tip = Offset(center.x, center.y - radius * 0.92f)
                val base = center.y - core - 8.dp.toPx()
                drawLine(colors.onBackground, Offset(center.x, base), tip, 3.dp.toPx(), StrokeCap.Round)
                val head = Path().apply {
                    moveTo(tip.x, tip.y - 4.dp.toPx())
                    lineTo(tip.x - 11.dp.toPx(), tip.y + 14.dp.toPx())
                    lineTo(tip.x + 11.dp.toPx(), tip.y + 14.dp.toPx())
                    close()
                }
                drawPath(head, colors.onBackground)
            }
        }
    }
}

@Composable
private fun SignalMeter(rssi: Float?, modifier: Modifier = Modifier) {
    val colors = Blip.colors
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text("Signal", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            Text(
                text = rssi?.let { "${it.roundToInt()} dBm" } ?: "waiting",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(6.dp))
        val level = rssi?.let(HotCold::proximityOf) ?: 0f
        val lit = (level * SEGMENTS).roundToInt()
        Row(Modifier.fillMaxWidth().height(14.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(SEGMENTS) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                        .background(if (i < lit) colors.accent else colors.divider),
                )
            }
        }
    }
}

@Composable
private fun ToggleChip(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = Blip.colors
    Box(
        Modifier
            .clip(CardShape)
            .background(if (on) colors.accent else Color.Transparent)
            .border(1.dp, if (on) colors.accent else colors.divider, CardShape)
            .clickable(role = Role.Switch) { onChange(!on) }
            .heightIn(min = 36.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (on) colors.onAccent else colors.onBackground,
        )
    }
}

private const val SEGMENTS = 24
