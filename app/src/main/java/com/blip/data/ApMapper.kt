package com.blip.data

import android.location.Location
import com.blip.data.db.ApDao
import com.blip.data.db.ApSampleEntity
import com.blip.model.DeviceSource
import com.blip.scan.ApEstimate
import com.blip.scan.ApPositioning
import com.blip.scan.ApSample
import com.blip.system.LocationTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Places Wi-Fi access points on the map. While scanning, each AP reading is stored with where you
 * were. As you walk around, the readings from different places narrow down where each AP is.
 * Everything stays on the phone.
 */
class ApMapper(
    private val scope: CoroutineScope,
    private val dao: ApDao,
    private val devices: DeviceRepository,
    private val location: LocationTracker,
    private val settings: SettingsRepository,
) {
    private val state = MutableStateFlow<Map<String, ApEstimate>>(emptyMap())
    private val lastLogged = HashMap<String, ApSampleEntity>()
    private val dirty = HashSet<String>()
    private var job: Job? = null

    /** AP location estimates by device ID. */
    val estimates: StateFlow<Map<String, ApEstimate>> = state

    fun start() {
        if (job?.isActive == true) return
        location.acquire()
        job = scope.launch(Dispatchers.IO) {
            val retention = settings.first().retentionDays
            runCatching { dao.prune(System.currentTimeMillis() - retention * 86_400_000L) }
            launch { refreshLoop() }
            devices.readings
                .filter { it.id.startsWith(WIFI_PREFIX) }
                .collect { reading -> log(reading, location.location.value) }
        }
    }

    fun stop() {
        val running = job ?: return
        job = null
        running.cancel()
        location.release()
    }

    private suspend fun log(reading: SignalReading, here: Location?) {
        here ?: return
        val now = System.currentTimeMillis()
        // Only sharp, fresh fixes: a stale or vague position would drag the estimate around.
        if (!here.hasAccuracy() || here.accuracy > MAX_ACCURACY_M) return
        if (now - here.time > MAX_FIX_AGE_MS || kotlin.math.abs(reading.timeMs - here.time) > MAX_FIX_AGE_MS) return
        val previous = synchronized(lastLogged) { lastLogged[reading.id] }
        if (previous != null) {
            val moved = ApPositioning.distanceMeters(previous.latitude, previous.longitude, here.latitude, here.longitude)
            if (reading.timeMs - previous.timeMs < MIN_GAP_MS && moved < MIN_MOVE_M) return
        }
        val sample = ApSampleEntity(
            deviceId = reading.id,
            timeMs = reading.timeMs,
            latitude = here.latitude,
            longitude = here.longitude,
            accuracyMeters = here.accuracy,
            rssi = reading.rssi,
        )
        if (runCatching { dao.insert(sample) }.isSuccess) {
            synchronized(lastLogged) { lastLogged[reading.id] = sample }
            synchronized(dirty) { dirty += reading.id }
        }
    }

    /** Recomputes estimates for APs in view, plus any with new readings. */
    private suspend fun refreshLoop() {
        val done = HashSet<String>()
        while (kotlin.coroutines.coroutineContext.isActive) {
            val inView = devices.devices.value.filter { it.source == DeviceSource.WIFI_AP }.map { it.id }
            val changed = synchronized(dirty) { dirty.toSet().also { dirty.clear() } }
            val todo = (inView.filter { it !in done } + changed).distinct()
            if (todo.isNotEmpty()) {
                val next = HashMap(state.value)
                for (id in todo) {
                    val samples = runCatching { dao.recent(id, MAX_SAMPLES) }.getOrDefault(emptyList())
                    val estimate = ApPositioning.estimate(
                        samples.map { ApSample(it.latitude, it.longitude, it.accuracyMeters, it.rssi) },
                    )
                    if (estimate != null) next[id] = estimate else next.remove(id)
                    done += id
                }
                state.value = next
            }
            delay(REFRESH_MS)
        }
    }

    private companion object {
        const val WIFI_PREFIX = "wifi:"
        const val MAX_ACCURACY_M = 25f
        const val MAX_FIX_AGE_MS = 10_000L
        const val MIN_GAP_MS = 20_000L
        const val MIN_MOVE_M = 4.0
        const val MAX_SAMPLES = 200
        const val REFRESH_MS = 10_000L
    }
}
