package com.blip.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined._3dRotation
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.blip.BlipApp
import com.blip.data.BlipSettings
import com.blip.data.DistanceUnit
import com.blip.model.Device
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.map.MapRadarView
import com.blip.radar.Radar3DView
import com.blip.radar.RadarScene
import com.blip.radar.RadarView
import com.blip.radar.RingScale
import com.blip.radar.ScanPulse
import com.blip.radar.iconFor
import com.blip.radar.rangeLabel
import com.blip.theme.Blip
import com.blip.theme.PlexMono

/** How the radar is shown. */
enum class ViewMode(val label: String) { FLAT("2D"), SCENE("3D"), MAP("Map") }

enum class RadarFilter(val label: String) {
    BLUETOOTH("Bluetooth"),
    WIFI("Wi-Fi"),
    NETWORK("Network"),
    CELL("Cell"),
    SATELLITES("Satellites"),
    TRACKERS("Trackers");

    fun matches(device: Device): Boolean = when (this) {
        BLUETOOTH -> device.source == DeviceSource.BLE || device.source == DeviceSource.CLASSIC
        WIFI -> device.source == DeviceSource.WIFI_AP || device.source == DeviceSource.WIFI_DIRECT
        NETWORK -> device.source == DeviceSource.LAN
        CELL -> device.source == DeviceSource.CELL
        SATELLITES -> device.source == DeviceSource.GNSS
        TRACKERS -> device.type == DeviceType.TRACKER
    }
}

@Composable
fun RadarScreen(
    app: BlipApp,
    settings: BlipSettings,
    onOpenSources: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val devices by app.devices.devices.collectAsStateWithLifecycle()
    val active by app.devices.activeSources.collectAsStateWithLifecycle()
    val errors by app.diagnostics.errors.collectAsStateWithLifecycle()
    val throttled by app.diagnostics.wifiThrottled.collectAsStateWithLifecycle()

    val scene = remember { RadarScene() }
    var filters by remember { mutableStateOf(emptySet<RadarFilter>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var listMode by rememberSaveable { mutableStateOf(false) }
    var ringScale by rememberSaveable { mutableStateOf(RingScale.LOG) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var viewMode by rememberSaveable { mutableStateOf(ViewMode.FLAT) }
    val here by app.location.location.collectAsStateWithLifecycle()
    val apEstimates by app.accessPoints.estimates.collectAsStateWithLifecycle()
    var sweepId by rememberSaveable { mutableStateOf<String?>(null) }
    var findId by rememberSaveable { mutableStateOf<String?>(null) }

    // The compass runs while the radar is on screen: it turns the radar and drives the sweep.
    DisposableEffect(Unit) {
        app.compass.acquire()
        onDispose { app.compass.release() }
    }
    val followCompass = settings.followCompass && app.compass.isAvailable

    // Satellites would crowd the radar, so they appear only when their filter is on.
    val pool = remember(devices, filters) {
        if (RadarFilter.SATELLITES in filters) devices else devices.filter { it.source != DeviceSource.GNSS }
    }
    val visible = remember(pool, filters, query) {
        val text = query.trim()
        pool.filter { device ->
            (filters.isEmpty() || filters.any { it.matches(device) }) &&
                (text.isEmpty() || device.displayName.contains(text, ignoreCase = true) ||
                    device.address?.contains(text, ignoreCase = true) == true)
        }
    }
    // The sheet stays open on the last reading if a device goes quiet or is filtered out.
    val lastSelected = remember { arrayOfNulls<Device>(1) }
    val sheetDevice = selectedId?.let { id ->
        devices.firstOrNull { it.id == id }?.also { lastSelected[0] = it }
            ?: lastSelected[0]?.takeIf { it.id == id }
    }
    // Sweep and Find it keep working on the last reading if the device goes quiet for a moment.
    val sweepDevice = rememberHeld(sweepId, devices)
    val findDevice = rememberHeld(findId, devices)
    val sweep = remember(sweepId, sweepDevice != null) {
        sweepDevice?.let { SweepController(it.id, it.displayName) }
    }
    val startSweep: (Device) -> Unit = { device ->
        selectedId = null
        findId = null
        listMode = false
        viewMode = ViewMode.FLAT
        sweepId = device.id
    }
    val sheetActions = SheetActions(
        canFindIt = app.signal::canFollow,
        sweepBlock = { app.signal.sweepBlock(it, app.compass.isAvailable) },
        onFindIt = { findId = it.id },
        onFindDirection = startSweep,
        onForgetDirection = app.devices::clearSweptDirection,
    )
    val radarDevices = remember(visible, sweepDevice) {
        if (sweepDevice == null || visible.any { it.id == sweepDevice.id }) visible else visible + sweepDevice
    }
    var radarBounds by remember { mutableStateOf(Rect.Zero) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var sheetOrigin by remember { mutableStateOf(TransformOrigin(0.5f, 0.6f)) }
    val openFromRadar: (String?) -> Unit = { id ->
        val entry = id?.let(scene.entries::get)
        if (entry != null && rootSize.width > 0 && rootSize.height > 0) {
            sheetOrigin = TransformOrigin(
                ((radarBounds.left + entry.x) / rootSize.width).coerceIn(0f, 1f),
                ((radarBounds.top + entry.y) / rootSize.height).coerceIn(0f, 1f),
            )
        }
        selectedId = id
    }
    // In 3D, satellites belong on the sky dome, so they show unless other filters leave them out.
    val sceneDevices = remember(devices, filters, query) {
        val text = query.trim()
        devices.filter { device ->
            (filters.isEmpty() || filters.any { it.matches(device) }) &&
                (text.isEmpty() || device.displayName.contains(text, ignoreCase = true) ||
                    device.address?.contains(text, ignoreCase = true) == true)
        }
    }
    val openCentered: (String?) -> Unit = { id ->
        sheetOrigin = TransformOrigin(0.5f, 0.6f)
        selectedId = id
    }
    val builtAndSupported = app.devices.builtSources.filter { it.isSupported(app.capabilities) }
    val pulse = when {
        active.isEmpty() -> ScanPulse.PAUSED
        builtAndSupported.any { it !in active } -> ScanPulse.LIMITED
        else -> ScanPulse.SCANNING
    }

    Box(Modifier.fillMaxSize().onSizeChanged { rootSize = it }) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(
            count = visible.size,
            total = pool.size,
            pulse = pulse,
            listMode = listMode,
            onSearch = {
                searching = !searching
                if (!searching) query = ""
            },
            onToggleList = { listMode = !listMode },
            onOpenSources = onOpenSources,
            onOpenSettings = onOpenSettings,
        )

        AnimatedVisibility(
            visible = searching,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            SearchField(query, onChange = { query = it })
        }

        FilterChips(devices, filters) { filter ->
            filters = if (filter in filters) filters - filter else filters + filter
        }

        if (throttled && !settings.wifiTipDismissed) {
            WifiTip(
                onOpen = {
                    app.settings.setWifiTipDismissed(true)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                },
                onDismiss = { app.settings.setWifiTipDismissed(true) },
            )
        }
        errors.values.firstOrNull()?.let { message ->
            Text(
                text = message,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Blip.colors.muted,
            )
        }

        Crossfade(
            targetState = listMode,
            modifier = Modifier.weight(1f),
            animationSpec = tween(240),
            label = "radar-list",
        ) { showList ->
            if (showList) {
                DeviceList(visible, settings.units, selectedId) { id ->
                    sheetOrigin = TransformOrigin(0.5f, 0.6f)
                    selectedId = id
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Crossfade(
                        targetState = viewMode,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        animationSpec = tween(320),
                        label = "view-mode",
                    ) { mode ->
                        Box(
                            Modifier.fillMaxSize().padding(horizontal = if (mode == ViewMode.MAP) 0.dp else 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (mode) {
                                ViewMode.FLAT -> RadarView(
                                    scene = scene,
                                    devices = radarDevices,
                                    selectedId = sweepId ?: selectedId,
                                    units = settings.units,
                                    ringScale = ringScale,
                                    pulse = pulse,
                                    haptics = settings.haptics,
                                    onSelect = { if (sweep == null) openFromRadar(it) },
                                    heading = { app.compass.heading },
                                    followCompass = followCompass,
                                    sweepCovered = { sweep?.covered },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f, matchHeightConstraintsFirst = false)
                                        .onGloballyPositioned { radarBounds = it.boundsInRoot() },
                                )
                                ViewMode.SCENE -> Radar3DView(
                                    scene = scene,
                                    devices = sceneDevices,
                                    selectedId = selectedId,
                                    units = settings.units,
                                    pulse = pulse,
                                    haptics = settings.haptics,
                                    onSelect = openCentered,
                                    heading = { app.compass.heading },
                                    tilt = { app.compass.tilt },
                                    followCompass = followCompass,
                                    gyroTilt = settings.gyroTilt && app.compass.isAvailable,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                ViewMode.MAP -> MapRadarView(
                                    devices = visible,
                                    selectedId = selectedId,
                                    units = settings.units,
                                    location = here,
                                    heading = { app.compass.heading },
                                    followCompass = followCompass,
                                    apEstimates = apEstimates,
                                    onSelect = openCentered,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            if (visible.isEmpty() && mode != ViewMode.MAP) EmptyHint(pulse, devices.isNotEmpty())
                        }
                    }
                    if (sweep != null && sweepDevice != null) {
                        DirectionSweepPanel(
                            app = app,
                            device = sweepDevice,
                            heard = devices.any { it.id == sweepDevice.id },
                            controller = sweep,
                            onClose = { sweepId = null },
                        )
                    } else {
                        RadarControls(
                            scene, settings.units, ringScale, { ringScale = it },
                            viewMode = viewMode,
                            onViewMode = { viewMode = it },
                            compassAvailable = app.compass.isAvailable,
                            followCompass = settings.followCompass,
                            onFollowCompass = app.settings::setFollowCompass,
                            gyroTilt = settings.gyroTilt,
                            onGyroTilt = app.settings::setGyroTilt,
                        )
                    }
                }
            }
        }

    }

    DeviceSheet(
        device = sheetDevice,
        units = settings.units,
        origin = sheetOrigin,
        onClose = { selectedId = null },
        onNickname = app.devices::setNickname,
        onPin = app.devices::setPinned,
        actions = sheetActions,
    )

    AnimatedVisibility(
        visible = findDevice != null && findId != null,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
    ) {
        val held = remember { arrayOfNulls<Device>(1) }
        if (findDevice != null) held[0] = findDevice
        held[0]?.let { shown ->
            FindItScreen(
                app = app,
                device = shown,
                settings = settings,
                onClose = { findId = null },
                onFindDirection = { startSweep(shown) },
            )
        }
    }
    }
    BackHandler(enabled = sweepId != null && findId == null && selectedId == null) { sweepId = null }
}

@Composable
private fun TopBar(
    count: Int,
    total: Int,
    pulse: ScanPulse,
    listMode: Boolean,
    onSearch: () -> Unit,
    onToggleList: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = androidx.compose.ui.res.stringResource(com.blip.R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
            )
            val status = when (pulse) {
                ScanPulse.SCANNING -> "scanning"
                ScanPulse.LIMITED -> "limited"
                ScanPulse.PAUSED -> "paused"
            }
            Text(
                text = (if (count == total) "$total" else "$count of $total") + " · $status",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = Blip.colors.muted,
            )
        }
        IconButton(onClick = onSearch) {
            Icon(Icons.Outlined.Search, contentDescription = "Search")
        }
        IconButton(onClick = onToggleList) {
            Icon(
                if (listMode) Icons.Outlined.Radar else Icons.AutoMirrored.Outlined.List,
                contentDescription = if (listMode) "Show radar" else "Show list",
            )
        }
        IconButton(onClick = onOpenSources) {
            Icon(Icons.Outlined.Sensors, contentDescription = "Sources")
        }
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Outlined.Settings, contentDescription = "Settings")
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    val colors = Blip.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(CardShape)
            .background(colors.card)
            .border(1.dp, colors.divider, CardShape)
            .heightIn(min = 44.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text("Search by name or address", style = MaterialTheme.typography.bodyMedium, color = colors.muted)
            }
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                cursorBrush = SolidColor(colors.accent),
                textStyle = TextStyle(fontFamily = PlexMono, fontSize = 14.sp, color = colors.onBackground),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = "Clear search",
                tint = colors.muted,
                modifier = Modifier.size(20.dp).clickable(role = Role.Button) { onChange("") },
            )
        }
    }
}

@Composable
private fun FilterChips(devices: List<Device>, active: Set<RadarFilter>, onToggle: (RadarFilter) -> Unit) {
    val colors = Blip.colors
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RadarFilter.entries.forEach { filter ->
            val on = filter in active
            val count = devices.count(filter::matches)
            Box(
                Modifier
                    .clip(CardShape)
                    .background(if (on) colors.accent else Color.Transparent)
                    .border(1.dp, if (on) colors.accent else colors.divider, CardShape)
                    .clickable(role = Role.Checkbox) { onToggle(filter) }
                    .heightIn(min = 36.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${filter.label} $count",
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        on -> colors.onAccent
                        count == 0 -> colors.muted
                        else -> colors.onBackground
                    },
                )
            }
        }
    }
}

@Composable
private fun WifiTip(onOpen: () -> Unit, onDismiss: () -> Unit) {
    BlipCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            text = "Android is limiting Wi-Fi scans. Turn off \"Wi-Fi scan throttling\" in " +
                "Developer options for faster updates.",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 6.dp)) {
            SmallAction("Open", onOpen)
            SmallAction("Dismiss", onDismiss)
        }
    }
}

@Composable
private fun EmptyHint(pulse: ScanPulse, filteredOut: Boolean) {
    Text(
        text = when {
            filteredOut -> "Nothing matches"
            pulse == ScanPulse.PAUSED -> "Scanning is paused"
            else -> "Listening…"
        },
        modifier = Modifier.padding(top = 56.dp),
        style = MaterialTheme.typography.bodySmall,
        color = Blip.colors.muted,
    )
}

@Composable
private fun RadarControls(
    scene: RadarScene,
    units: DistanceUnit,
    ringScale: RingScale,
    onScale: (RingScale) -> Unit,
    viewMode: ViewMode,
    onViewMode: (ViewMode) -> Unit,
    compassAvailable: Boolean,
    followCompass: Boolean,
    onFollowCompass: (Boolean) -> Unit,
    gyroTilt: Boolean,
    onGyroTilt: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SegmentedChoice(
            options = ViewMode.entries.map { it to it.label },
            selected = viewMode,
            onSelect = onViewMode,
            modifier = Modifier.width(138.dp),
        )
        Spacer(Modifier.weight(1f))
        if (viewMode != ViewMode.MAP) {
            val next = if (ringScale == RingScale.LOG) RingScale.LINEAR else RingScale.LOG
            Text(
                text = if (ringScale == RingScale.LOG) "log" else "lin",
                modifier = Modifier
                    .clip(CardShape)
                    .clickable(role = Role.Button, onClickLabel = "Switch to ${next.label} rings") { onScale(next) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (compassAvailable && viewMode == ViewMode.SCENE) {
            IconButton(onClick = { onGyroTilt(!gyroTilt) }) {
                Icon(
                    Icons.Outlined._3dRotation,
                    contentDescription = if (gyroTilt) "Tilt with the phone is on" else "Tilt with the phone is off",
                    tint = if (gyroTilt) Blip.colors.accent else Blip.colors.onBackground,
                )
            }
        }
        if (compassAvailable) {
            IconButton(onClick = { onFollowCompass(!followCompass) }) {
                Icon(
                    if (followCompass) Icons.Filled.Explore else Icons.Outlined.Explore,
                    contentDescription = if (followCompass) "Radar follows the compass. Tap for north up" else "North up. Tap to follow the compass",
                    tint = if (followCompass) Blip.colors.accent else Blip.colors.onBackground,
                )
            }
        }
        if (viewMode == ViewMode.FLAT) Column(
            Modifier
                .clip(CardShape)
                .clickable(role = Role.Button) { scene.resetZoom() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = rangeLabel(scene.targetRange, units),
                maxLines = 1,
                softWrap = false,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = if (scene.isAuto) "auto" else "tap: auto",
                maxLines = 1,
                softWrap = false,
                style = MaterialTheme.typography.labelSmall,
                color = Blip.colors.muted,
            )
        }
    }
}

@Composable
private fun DeviceList(
    devices: List<Device>,
    units: DistanceUnit,
    selectedId: String?,
    onSelect: (String) -> Unit,
) {
    if (devices.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Nothing here yet", style = MaterialTheme.typography.bodySmall, color = Blip.colors.muted)
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(devices, key = { it.id }) { device ->
            val selected = device.id == selectedId
            BlipCard(
                Modifier
                    .animateItem()
                    .then(if (selected) Modifier.border(1.5.dp, Blip.colors.accent, CardShape) else Modifier),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(device.id) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        iconFor(device.type),
                        contentDescription = device.type.label,
                        tint = if (selected) Blip.colors.accent else Blip.colors.onBackground,
                        modifier = Modifier.size(22.dp),
                    )
                    DeviceSummary(device, units, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DeviceSummary(device: Device, units: DistanceUnit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = device.displayName,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            device.distance?.let {
                Text(formatDistance(it, units), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row {
            Text(
                text = shortSource(device.source) + (device.rssi?.let { " · $it dBm" } ?: ""),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = Blip.colors.muted,
            )
            device.distance?.let {
                Text(
                    text = if (it.measured) "measured" else "est. ${confidenceLabel(it.confidence)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.measured) Blip.colors.accent else Blip.colors.muted,
                )
            }
        }
    }
}


/** The device with this ID, or its last reading if it has gone quiet. */
@Composable
private fun rememberHeld(id: String?, devices: List<Device>): Device? {
    val held = remember { arrayOfNulls<Device>(1) }
    if (id == null) {
        held[0] = null
        return null
    }
    val live = devices.firstOrNull { it.id == id }
    if (live != null) held[0] = live
    return held[0]?.takeIf { it.id == id }
}
