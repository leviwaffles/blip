package com.blip.data

import com.blip.data.db.DeviceDao
import com.blip.data.db.DeviceScanUpdate
import com.blip.data.db.KnownDevice
import com.blip.data.db.SightingEntity
import com.blip.decode.DecodedDevice
import com.blip.decode.DeviceDecoder
import com.blip.decode.VendorData
import com.blip.decode.VendorStore
import com.blip.model.AddressKind
import com.blip.model.Device
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.DirectionEstimate
import com.blip.model.DistanceEstimate
import com.blip.model.RssiSample
import com.blip.scan.AdFingerprint
import com.blip.scan.DistanceEstimator
import com.blip.scan.Observation
import com.blip.scan.ScanDiagnostics
import com.blip.scan.RotationMerger
import com.blip.scan.Scanner
import com.blip.scan.SignalFilter
import com.blip.system.BlipPermission
import com.blip.system.Capabilities
import com.blip.system.RadioState
import com.blip.system.ScanSource
import com.blip.system.SourceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One signal strength reading for a device, in dBm. */
data class SignalReading(val id: String, val rssi: Int, val timeMs: Long)

/** Merges every scanner into one live device list and records sightings to the database. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceRepository(
    private val scope: CoroutineScope,
    private val dao: DeviceDao,
    private val settings: SettingsRepository,
    private val capabilities: Capabilities,
    private val radios: StateFlow<RadioState>,
    private val granted: StateFlow<Set<BlipPermission>>,
    private val diagnostics: ScanDiagnostics,
    private val vendors: VendorStore,
    private val scannerFactory: (DeviceRepository) -> List<Scanner>,
) {
    // All engine state is touched only from this single-threaded dispatcher.
    private val engine = Dispatchers.Default.limitedParallelism(1)
    private val tracked = LinkedHashMap<String, Tracked>()
    private val aliases = HashMap<String, String>()
    private val known = HashMap<String, KnownDevice>()
    private val scanners by lazy { scannerFactory(this) }
    private var runJob: Job? = null
    private var currentIntensity = ScanIntensity.BALANCED

    private val deviceState = MutableStateFlow<List<Device>>(emptyList())
    private val activeState = MutableStateFlow<Set<ScanSource>>(emptySet())

    /** Devices heard recently, nearest first. */
    val devices: StateFlow<List<Device>> = deviceState

    /** Sources that are scanning right now. */
    val activeSources: StateFlow<Set<ScanSource>> = activeState

    private val readingFlow = MutableSharedFlow<SignalReading>(
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Every raw signal reading as it arrives, for the direction sweep and Find it. */
    val readings: SharedFlow<SignalReading> = readingFlow

    /** Pins a device to a bearing found by a sweep. It fades after [SWEEP_HOLD_MS]. */
    fun setSweptDirection(id: String, direction: DirectionEstimate) {
        scope.launch(engine) { tracked[id]?.setSwept(direction) }
    }

    fun clearSweptDirection(id: String) {
        scope.launch(engine) { tracked[id]?.setSwept(null) }
    }

    @Volatile private var bleReportsInWindow = 0
    @Volatile private var bleBusy = false

    /** Sources that have a scanner in this build. */
    val builtSources: Set<ScanSource> by lazy { scanners.mapTo(mutableSetOf()) { it.source } }

    /** True when BLE traffic is heavy enough that Classic discovery would hurt it. */
    fun isBleBusy(): Boolean = bleBusy

    fun start() {
        if (runJob?.isActive == true) return
        runJob = scope.launch(engine) {
            loadHistory()
            launch { publishLoop() }
            launch { persistLoop() }
            launch { bleLoadLoop() }
            runScanners()
        }
    }

    /** Sets or clears (null or blank) the user's name for a device. */
    fun setNickname(id: String, nickname: String?) {
        val clean = nickname?.trim()?.take(MAX_NICKNAME)?.takeIf { it.isNotEmpty() }
        updateUserFields(id) { device, entry ->
            dao.setNickname(id, clean)
            device?.setUserFields(clean, device.pinned)
            entry?.copy(nickname = clean)
        }
    }

    fun setPinned(id: String, pinned: Boolean) {
        updateUserFields(id) { device, entry ->
            dao.setPinned(id, pinned)
            device?.setUserFields(device.nickname, pinned)
            entry?.copy(pinned = pinned)
        }
    }

    private fun updateUserFields(
        id: String,
        change: suspend (Tracked?, KnownDevice?) -> KnownDevice?,
    ) {
        scope.launch(engine) {
            // The row must exist before it can be updated, even for a device first seen just now.
            persist(System.currentTimeMillis())
            runCatching { change(tracked[id], known[id]) }
                .getOrNull()
                ?.let { known[id] = it }
        }
    }

    fun stop() {
        val job = runJob ?: return
        runJob = null
        job.cancel()
        activeState.value = emptySet()
        scope.launch(engine) {
            job.join()
            withContext(NonCancellable) { persist(System.currentTimeMillis()) }
        }
    }

    private suspend fun loadHistory() {
        vendors.ensureLoaded()
        val config = settings.first()
        currentIntensity = config.intensity
        val cutoff = System.currentTimeMillis() - config.retentionDays * DAY_MS
        runCatching {
            dao.pruneSightings(cutoff)
            dao.pruneDevices(cutoff)
            known.clear()
            dao.known().forEach { known[it.id] = it }
        }
    }

    private suspend fun runScanners() {
        val ready: Flow<RunConfig> = combine(
            settings.flow.map { it.intensity }.distinctUntilChanged(),
            radios,
            granted,
        ) { intensity, radioState, permissions ->
            RunConfig(
                intensity = intensity,
                sources = ScanSource.entries.filterTo(mutableSetOf()) {
                    it.state(capabilities, radioState, permissions) == SourceState.READY
                },
            )
        }.distinctUntilChanged()

        ready.collectLatest { config ->
            currentIntensity = config.intensity
            val running = scanners.filter { it.source in config.sources }
            activeState.value = running.mapTo(mutableSetOf()) { it.source }
            supervisorScope {
                running.forEach { scanner ->
                    launch {
                        scanner.observe(config.intensity)
                            .flowOn(Dispatchers.IO)
                            // One scanner failing must never stop the others or crash the app.
                            .catch { diagnostics.fail(scanner.source, "${scanner.source.label} stopped unexpectedly.") }
                            .collect(::ingest)
                    }
                }
            }
        }
    }

    private fun ingest(observation: Observation) {
        if (observation.isRangeUpdate) {
            tracked[observation.id]?.applyRange(observation)
            return
        }
        if (observation.source == DeviceSource.BLE) bleReportsInWindow++
        var id = aliases[observation.id] ?: observation.id
        var device = tracked[id]

        if (device == null && observation.rssi != null && observation.fingerprint != null &&
            observation.addressKind.isRandomLike
        ) {
            val candidates = tracked.values.asSequence()
                .filter { it.source == DeviceSource.BLE && it.fingerprint != null }
                .map {
                    RotationMerger.Candidate(it.id, it.fingerprint!!, it.lastSeen, it.filter.estimate ?: -100f)
                }
                .asIterable()
            val match = RotationMerger.findMatch(
                observation.fingerprint, observation.rssi, observation.timeMs, candidates,
            )
            if (match != null) {
                aliases[observation.id] = match
                id = match
                device = tracked[match]
                device?.let { it.mergedAddresses++ }
            }
        }

        val current = device ?: Tracked(
            id = id,
            source = observation.source,
            firstSeen = known[id]?.firstSeen ?: observation.timeMs,
            timesSeen = (known[id]?.timesSeen ?: 0) + 1,
            lastSeen = known[id]?.lastSeen ?: observation.timeMs,
            nickname = known[id]?.nickname,
            pinned = known[id]?.pinned == true,
            markedMine = known[id]?.markedMine == true,
        ).also { tracked[id] = it }
        current.apply(observation, vendors.current)
        observation.rssi?.let { readingFlow.tryEmit(SignalReading(id, it, observation.timeMs)) }
    }

    private suspend fun publishLoop() {
        while (currentCoroutineIsActive()) {
            val now = System.currentTimeMillis()
            val visible = ArrayList<Device>(tracked.size)
            val iterator = tracked.values.iterator()
            while (iterator.hasNext()) {
                val device = iterator.next()
                val age = now - device.lastSeen
                if (age > FORGET_MS && !device.needsPersist) {
                    aliases.entries.removeAll { it.value == device.id }
                    iterator.remove()
                } else if (age <= ttlMs(device.source)) {
                    visible += device.snapshot(now)
                }
            }
            visible.sortBy { it.distance?.meters ?: Float.MAX_VALUE }
            deviceState.value = visible
            delay(PUBLISH_MS)
        }
    }

    private suspend fun persistLoop() {
        while (currentCoroutineIsActive()) {
            delay(PERSIST_MS)
            persist(System.currentTimeMillis())
        }
    }

    private suspend fun bleLoadLoop() {
        while (currentCoroutineIsActive()) {
            delay(BLE_WINDOW_MS)
            bleBusy = bleReportsInWindow > BLE_BUSY_REPORTS
            bleReportsInWindow = 0
        }
    }

    private suspend fun persist(now: Long) {
        val due = tracked.values.filter { it.needsPersist }
        if (due.isEmpty()) return
        val updates = due.map { it.toUpdate() }
        val sightings = due.filter { now - it.lastSightingAt >= SIGHTING_INTERVAL_MS }.map { device ->
            device.lastSightingAt = now
            SightingEntity(
                deviceId = device.id,
                timeMs = device.lastSeen,
                rssi = device.lastRssi,
                distanceMeters = device.distance?.meters,
                confidence = device.distance?.confidence,
                measured = device.distance?.measured == true,
            )
        }
        val saved = runCatching { dao.save(updates, sightings) }.isSuccess
        if (saved) {
            due.forEach { device ->
                device.needsPersist = false
                known[device.id] = KnownDevice(
                    device.id, device.firstSeen, device.lastSeen, device.timesSeen,
                    device.nickname, device.pinned, device.markedMine,
                )
            }
        }
    }

    private fun ttlMs(source: DeviceSource): Long {
        val base = when (source) {
            DeviceSource.BLE -> 60_000L
            DeviceSource.CLASSIC -> 240_000L
            DeviceSource.WIFI_AP -> 180_000L
            DeviceSource.WIFI_DIRECT -> 300_000L
            DeviceSource.LAN -> 660_000L
            DeviceSource.CELL -> 90_000L
            DeviceSource.GNSS -> 45_000L
            DeviceSource.NFC -> 300_000L
            else -> 120_000L
        }
        return if (currentIntensity == ScanIntensity.BATTERY_SAVER) base * 2 else base
    }

    private suspend fun currentCoroutineIsActive(): Boolean =
        kotlin.coroutines.coroutineContext.isActive

    private data class RunConfig(val intensity: ScanIntensity, val sources: Set<ScanSource>)

    private class Tracked(
        val id: String,
        val source: DeviceSource,
        val firstSeen: Long,
        var timesSeen: Int,
        var lastSeen: Long,
        var nickname: String?,
        var pinned: Boolean,
        val markedMine: Boolean,
    ) {
        val filter = SignalFilter()
        private var decoded: DecodedDevice? = null
        private var decodedKey: String? = null
        private val history = ArrayDeque<RssiSample>()
        private var name: String? = null
        private var type: DeviceType? = null
        private var address: String? = null
        private var addressKind = AddressKind.UNKNOWN
        private var txPower: Int? = null
        private var frequencyMhz: Int? = null
        private var raw: Map<String, String> = emptyMap()
        private var dirty = true
        private var cached: Device? = null

        var fingerprint: AdFingerprint? = null
        var mergedAddresses = 0
        var lastRssi: Int? = null
        var distance: DistanceEstimate? = null
        var needsPersist = true
        var lastSightingAt = 0L
        private var direction: DirectionEstimate? = null
        private var swept: DirectionEstimate? = null
        private var heardThisRun = false

        fun setSwept(value: DirectionEstimate?) {
            swept = value
            dirty = true
        }
        private var measuredUntil = 0L

        /** A real ranging result, which takes priority over path-loss estimates while fresh. */
        fun applyRange(o: Observation) {
            distance = o.distance ?: return
            measuredUntil = o.timeMs + MEASURED_HOLD_MS
            lastSeen = maxOf(lastSeen, o.timeMs)
            dirty = true
            needsPersist = true
        }

        fun setUserFields(nickname: String?, pinned: Boolean) {
            this.nickname = nickname
            this.pinned = pinned
            dirty = true
        }

        fun apply(o: Observation, vendors: VendorData) {
            // Devices repeat the same broadcast many times a second. Decode only when it changes.
            val key = (o.raw["adv_hex"] ?: o.raw.hashCode().toString()) + "|" + o.name + "|" + o.addressKind
            if (key != decodedKey) {
                decodedKey = key
                decoded = DeviceDecoder.decode(o, vendors)
            }
            if (heardThisRun && o.timeMs - lastSeen > NEW_VISIT_GAP_MS) timesSeen++
            heardThisRun = true
            lastSeen = maxOf(lastSeen, o.timeMs)
            o.rssi?.let { lastRssi = it }
            o.direction?.let { direction = it }
            o.name?.let { name = it }
            o.type?.let { type = it }
            address = o.address ?: address
            addressKind = o.addressKind
            o.txPower?.let { txPower = it }
            o.frequencyMhz?.let { frequencyMhz = it }
            o.fingerprint?.let { fingerprint = it }
            raw = o.raw

            o.rssi?.let { rssi ->
                val smoothed = filter.update(rssi, o.timeMs)
                if (o.distance == null && source in PATH_LOSS_SOURCES && o.timeMs > measuredUntil) {
                    distance = DistanceEstimator.estimate(
                        source, smoothed, txPower, frequencyMhz, filter.jitterDb, filter.samples,
                    )
                }
                val last = history.lastOrNull()
                if (last == null || o.timeMs - last.timeMs >= HISTORY_STEP_MS) {
                    history.addLast(RssiSample(o.timeMs, rssi))
                }
            }
            o.distance?.let { distance = it }
            dirty = true
            needsPersist = true
        }

        fun snapshot(now: Long): Device {
            while (history.isNotEmpty() && now - history.first().timeMs > HISTORY_MS) {
                history.removeFirst()
                dirty = true
            }
            // A swept bearing is only right from where the sweep was done, so it doesn't last.
            if (swept != null && now - swept!!.timeMs > SWEEP_HOLD_MS) {
                swept = null
                dirty = true
            }
            cached?.takeIf { !dirty }?.let { return it }
            val info = decoded
            val device = Device(
                id = id,
                source = source,
                displayName = nickname ?: name ?: address ?: id,
                hasRealName = nickname != null || name != null,
                nickname = nickname,
                pinned = pinned,
                type = info?.guess?.type ?: type ?: DeviceType.UNKNOWN,
                typeGuess = info?.guess,
                vendor = info?.vendor,
                tracker = info?.tracker,
                address = address,
                addressKind = addressKind,
                mergedAddresses = mergedAddresses,
                rssi = lastRssi,
                smoothedRssi = filter.estimate,
                rssiHistory = history.toList(),
                distance = distance,
                direction = direction ?: swept,
                firstSeen = firstSeen,
                lastSeen = lastSeen,
                timesSeen = timesSeen,
                sections = info?.sections.orEmpty(),
                raw = raw,
            )
            cached = device
            dirty = false
            return device
        }

        fun toUpdate() = DeviceScanUpdate(
            id = id,
            source = source.name,
            name = name,
            type = (decoded?.guess?.type ?: type ?: DeviceType.UNKNOWN).name,
            address = address,
            addressKind = addressKind.name,
            firstSeen = firstSeen,
            lastSeen = lastSeen,
            timesSeen = timesSeen,
            lastRssi = lastRssi,
            rawJson = JSONObject(raw).toString(),
        )
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val PUBLISH_MS = 250L
        const val PERSIST_MS = 15_000L
        const val SIGHTING_INTERVAL_MS = 30_000L
        const val FORGET_MS = 30L * 60_000L
        const val NEW_VISIT_GAP_MS = 5L * 60_000L
        const val HISTORY_MS = 60_000L
        const val HISTORY_STEP_MS = 500L
        const val BLE_WINDOW_MS = 10_000L
        const val BLE_BUSY_REPORTS = 1_500
        const val MAX_NICKNAME = 40
        const val MEASURED_HOLD_MS = 60_000L
        const val SWEEP_HOLD_MS = 15L * 60_000L
        val PATH_LOSS_SOURCES = setOf(DeviceSource.BLE, DeviceSource.CLASSIC, DeviceSource.WIFI_AP)
    }
}
