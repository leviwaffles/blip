package com.blip.ui

import android.hardware.SensorManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.blip.BlipApp
import com.blip.model.Device
import com.blip.model.DirectionEstimate
import com.blip.model.DirectionSource
import com.blip.scan.BearingEstimator
import com.blip.scan.BearingResult
import com.blip.scan.SweepTracker
import com.blip.system.HeadingMath
import com.blip.theme.Blip
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SweepPhase { READY, SWEEPING, DONE, FAILED }

/** One direction sweep for one device. Lives only while the sweep panel is open. */
@Stable
class SweepController(val deviceId: String, val deviceName: String) {
    var phase by mutableStateOf(SweepPhase.READY)
        private set
    var turned by mutableFloatStateOf(0f)
        private set
    var readings by mutableIntStateOf(0)
        private set
    var lastRssi by mutableStateOf<Int?>(null)
        private set
    var tooFast by mutableStateOf(false)
        private set
    var result by mutableStateOf<BearingResult?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    /** Read every frame by the radar's progress ring. */
    @Volatile var covered: BooleanArray? = null
        private set

    private var tracker = SweepTracker()
    private var startedMs = 0L
    private var lastHeading: Float? = null
    private var lastHeadingMs = 0L
    private var fastSinceMs = 0L

    fun start() {
        tracker = SweepTracker()
        covered = BooleanArray(BearingEstimator.BINS)
        turned = 0f
        readings = 0
        lastRssi = null
        tooFast = false
        result = null
        failure = null
        startedMs = System.currentTimeMillis()
        lastHeading = null
        phase = SweepPhase.SWEEPING
    }

    fun cancel() {
        covered = null
        phase = SweepPhase.READY
    }

    fun onHeading(heading: Float, nowMs: Long) {
        if (phase != SweepPhase.SWEEPING) return
        tracker.onHeading(heading)
        turned = tracker.turnedDegrees
        val previous = lastHeading
        if (previous != null && nowMs > lastHeadingMs) {
            val speed = abs(HeadingMath.delta(previous, heading)) / ((nowMs - lastHeadingMs) / 1000f)
            if (speed > MAX_DEGREES_PER_SECOND) {
                if (fastSinceMs == 0L) fastSinceMs = nowMs
            } else {
                fastSinceMs = 0L
            }
            tooFast = fastSinceMs != 0L && nowMs - fastSinceMs > 400L
        }
        lastHeading = heading
        lastHeadingMs = nowMs
    }

    fun onReading(heading: Float, rssi: Int) {
        if (phase != SweepPhase.SWEEPING) return
        tracker.onReading(heading, rssi.toFloat())
        readings = tracker.all.size
        lastRssi = rssi
        covered = tracker.covered()
    }

    fun isComplete(): Boolean = tracker.isComplete()

    fun timedOut(nowMs: Long): Boolean = nowMs - startedMs > TIMEOUT_MS

    /** Works out the bearing. Returns it when it is good enough to pin. */
    fun finish(): BearingResult? {
        if (phase != SweepPhase.SWEEPING) return null
        covered = null
        val samples = tracker.all
        val estimate = BearingEstimator.estimate(samples)
        when {
            estimate == null && samples.size < BearingEstimator.MIN_SAMPLES -> fail(
                "Only ${samples.size} readings came in. This device broadcasts slowly, so turn more " +
                    "slowly, taking about a minute.",
            )
            estimate == null -> fail(
                "The turn covered ${(BearingEstimator.coverage(samples) * 100).roundToInt()}% of the circle. " +
                    "Turn all the way round.",
            )
            estimate.confidence < BearingEstimator.USABLE_CONFIDENCE -> fail(
                "The signal was about the same in every direction (${estimate.contrastDb.roundToInt()} dB " +
                    "difference), so there's no direction to show. Try again holding the phone close to " +
                    "your chest, away from walls.",
            )
            else -> {
                result = estimate
                phase = SweepPhase.DONE
                return estimate
            }
        }
        return null
    }

    private fun fail(message: String) {
        failure = message
        phase = SweepPhase.FAILED
    }

    private companion object {
        const val MAX_DEGREES_PER_SECOND = 45f
        const val TIMEOUT_MS = 150_000L
    }
}

/** The guide shown under the radar during a sweep. It also runs the sweep. */
@Composable
fun DirectionSweepPanel(app: BlipApp, device: Device, heard: Boolean, controller: SweepController, onClose: () -> Unit) {
    val colors = Blip.colors
    val accuracy by app.compass.accuracy.collectAsStateWithLifecycle()
    val sweeping = controller.phase == SweepPhase.SWEEPING

    if (sweeping) {
        LaunchedEffect(controller, device.id) {
            app.signal.readings(device).collect { reading ->
                app.compass.heading?.let { controller.onReading(it, reading.rssi) }
            }
        }
        LaunchedEffect(controller) {
            while (isActive) {
                val now = System.currentTimeMillis()
                app.compass.heading?.let { controller.onHeading(it, now) }
                if (controller.isComplete() || controller.timedOut(now)) {
                    controller.finish()?.let { pin(app, controller.deviceId, it) }
                    break
                }
                delay(40)
            }
        }
    }

    BlipCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Find direction · ${controller.deviceName}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            when (controller.phase) {
                SweepPhase.READY -> {
                    Hint("Hold the phone upright in front of your chest. Press Start, then turn slowly on the spot, all the way round, taking about 30 seconds.")
                    Hint("Your body blocks the signal behind you, so the strongest way round points roughly at the device.")
                    if (accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                        Hint("The compass needs calibrating first: move the phone in a figure 8 a few times.", accent = true)
                    }
                    if (!heard) Hint("This device isn't being heard right now.", accent = true)
                }
                SweepPhase.SWEEPING -> {
                    Text(
                        text = "Turned ${controller.turned.roundToInt().coerceAtMost(360)}° of 360°",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Hint(
                        "Signal ${controller.lastRssi?.let { "$it dBm" } ?: "waiting"} · ${controller.readings} readings",
                    )
                    if (controller.tooFast) Hint("Slower, please. Readings need time to come in.", accent = true)
                    if (!heard) Hint("Lost the signal. Keep turning slowly.", accent = true)
                }
                SweepPhase.DONE -> controller.result?.let { result ->
                    Text(
                        text = "About ${HeadingMath.cardinal(result.degrees)} (${result.degrees.roundToInt()}°)",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Hint(
                        "Estimated · ${confidenceLabel(result.confidence)} confidence. The strongest way was " +
                            "${result.contrastDb.roundToInt()} dB above the weakest.",
                    )
                    Hint("The blip now points that way. It's only right from where you're standing, so it fades after 15 minutes.")
                }
                SweepPhase.FAILED -> Hint(controller.failure.orEmpty())
            }
        }
        Row(Modifier.padding(horizontal = 6.dp)) {
            when (controller.phase) {
                SweepPhase.READY -> {
                    SmallAction("Start") { controller.start() }
                    SmallAction("Cancel", onClose)
                }
                SweepPhase.SWEEPING -> {
                    SmallAction("Finish now") { controller.finish()?.let { pin(app, controller.deviceId, it) } }
                    SmallAction("Cancel") { controller.cancel() }
                }
                SweepPhase.DONE -> {
                    SmallAction("Done", onClose)
                    SmallAction("Sweep again") { controller.start() }
                }
                SweepPhase.FAILED -> {
                    SmallAction("Try again") { controller.start() }
                    SmallAction("Close", onClose)
                }
            }
            Spacer(Modifier.width(4.dp))
        }
    }
}

private fun pin(app: BlipApp, id: String, result: BearingResult) {
    app.devices.setSweptDirection(
        id,
        DirectionEstimate(result.degrees, result.confidence, DirectionSource.SWEEP, System.currentTimeMillis()),
    )
}

@Composable
private fun Hint(text: String, accent: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (accent) Blip.colors.accent else Blip.colors.muted,
    )
}
