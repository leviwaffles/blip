package com.blip.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blip.data.DistanceUnit
import com.blip.model.Device
import com.blip.model.DeviceSource
import com.blip.model.DirectionSource
import com.blip.data.SweepBlock
import com.blip.system.HeadingMath
import com.blip.model.Fact
import com.blip.model.RssiSample
import com.blip.radar.iconFor
import com.blip.theme.Blip
import com.blip.theme.PlexMono
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private const val GRAPH_WINDOW_MS = 60_000f
private const val GRAPH_TOP_DBM = -30f
private const val GRAPH_BOTTOM_DBM = -100f

/** The detail sheet. It grows out of the tapped blip and can be dragged down to dismiss. */
@Composable
fun DeviceSheet(
    device: Device?,
    units: DistanceUnit,
    origin: TransformOrigin,
    onClose: () -> Unit,
    onNickname: (String, String?) -> Unit,
    onPin: (String, Boolean) -> Unit,
    actions: SheetActions,
) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = device != null
    val held = remember { arrayOfNulls<Device>(1) }
    if (device != null) held[0] = device

    BackHandler(enabled = device != null, onBack = onClose)

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visibleState = state,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(200)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (Blip.colors.isDark) 0.5f else 0.28f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "Close",
                        onClick = onClose,
                    ),
            )
        }
        AnimatedVisibility(
            visibleState = state,
            // Full screen, so the transform origin is the blip's real position on screen.
            modifier = Modifier.fillMaxSize(),
            enter = scaleIn(spring(dampingRatio = 0.86f, stiffness = 420f), initialScale = 0.12f, transformOrigin = origin) +
                fadeIn(tween(160)),
            exit = scaleOut(tween(200), targetScale = 0.12f, transformOrigin = origin) + fadeOut(tween(180)),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                held[0]?.let { shown ->
                    SheetCard(shown, units, onClose, onNickname, onPin, actions)
                }
            }
        }
    }
}

@Composable
private fun SheetCard(
    device: Device,
    units: DistanceUnit,
    onClose: () -> Unit,
    onNickname: (String, String?) -> Unit,
    onPin: (String, Boolean) -> Unit,
    actions: SheetActions,
) {
    val colors = Blip.colors
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    var editing by remember { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(500)
        }
    }
    LaunchedEffect(device.id) { drag.snapTo(0f) }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.88f)
                .offset { IntOffset(0, drag.value.roundToInt()) },
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            color = colors.card,
            contentColor = colors.onBackground,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { delta ->
                                scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) }
                            },
                            onDragStopped = { velocity ->
                                if (drag.value > with(density) { 110.dp.toPx() } || velocity > 1800f) {
                                    onClose()
                                } else {
                                    drag.animateTo(0f, spring(dampingRatio = 0.8f))
                                }
                            },
                        ),
                ) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .background(colors.divider, RoundedCornerShape(2.dp)),
                        )
                    }
                    SheetHeader(device, onEdit = { editing = true }, onPin = { onPin(device.id, !device.pinned) }, onClose)
                }
                HorizontalDivider(color = colors.divider)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    ActionRow(device, actions)
                    Overview(device, units, now, actions.onForgetDirection)
                    device.sections.filter { it.facts.isNotEmpty() }.forEach { section ->
                        Column {
                            Text(
                                text = section.title.uppercase(),
                                modifier = Modifier.padding(bottom = 8.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.muted,
                            )
                            section.facts.forEach { FactRow(it) }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    if (editing) {
        NicknameDialog(
            current = device.nickname.orEmpty(),
            onSave = {
                onNickname(device.id, it)
                editing = false
            },
            onDismiss = { editing = false },
        )
    }
}

@Composable
private fun SheetHeader(device: Device, onEdit: () -> Unit, onPin: () -> Unit, onClose: () -> Unit) {
    val colors = Blip.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            iconFor(device.type),
            contentDescription = device.type.label,
            tint = colors.accent,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = device.displayName,
                maxLines = 2,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = shortSource(device.source) + (device.vendor?.let { " · $it" } ?: ""),
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Outlined.Edit, contentDescription = "Edit nickname", modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onPin) {
            Icon(
                if (device.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = if (device.pinned) "Unpin" else "Pin",
                tint = if (device.pinned) colors.accent else colors.onBackground,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Outlined.Close, contentDescription = "Close", modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Overview(device: Device, units: DistanceUnit, now: Long, onForgetDirection: (String) -> Unit) {
    val colors = Blip.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = device.distance?.let { formatDistance(it, units) } ?: when (device.source) {
                        DeviceSource.LAN -> "On your network"
                        DeviceSource.CELL -> "Far away"
                        DeviceSource.GNSS -> "In orbit"
                        else -> "No distance"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Medium,
                )
                device.distance?.let {
                    Text(
                        text = when {
                            it.measured && it.confidence < 0.7f -> "measured, coarse"
                            it.measured -> "measured"
                            else -> "estimated · ${confidenceLabel(it.confidence)} confidence"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.measured) colors.accent else colors.muted,
                    )
                    if (!it.measured || it.confidence < 0.7f) {
                        Text(
                            text = "could be ${formatLength(it.lowMeters, units)} to ${formatLength(it.highMeters, units)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.muted,
                        )
                    }
                }
            }
            device.rssi?.let {
                Column(horizontalAlignment = Alignment.End) {
                    Text("$it dBm", style = MaterialTheme.typography.titleMedium)
                    Text("signal", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
            }
        }

        if (device.rssiHistory.isNotEmpty()) SignalGraph(device.rssiHistory, now)

        Column {
            device.typeGuess?.let {
                FactRow(Fact("Type", "${it.type.label} (guess, ${(it.confidence * 100).roundToInt()}%)"))
                FactRow(Fact("Based on", it.reason))
            }
            device.tracker?.let { FactRow(Fact("Tracker", it.kind.label)) }
            DirectionRow(device, now, onForgetDirection)
            FactRow(Fact("Last heard", agoLabel(device.lastSeen, now)))
            FactRow(Fact("First seen", dateLabel(device.firstSeen)))
            FactRow(Fact("Times seen", device.timesSeen.toString()))
            if (device.mergedAddresses > 0) {
                FactRow(Fact("Rotating address", "${device.mergedAddresses} merged by matching broadcast"))
            }
        }
    }
}

@Composable
private fun SignalGraph(history: List<RssiSample>, now: Long) {
    val colors = Blip.colors
    val measurer = rememberTextMeasurer()
    val style = remember(colors.muted) { TextStyle(fontFamily = PlexMono, fontSize = 9.sp, color = colors.muted) }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(104.dp),
    ) {
        val top = 4.dp.toPx()
        val bottom = size.height - 4.dp.toPx()
        val yFor = { dbm: Float ->
            val amount = (GRAPH_TOP_DBM - dbm.coerceIn(GRAPH_BOTTOM_DBM, GRAPH_TOP_DBM)) / (GRAPH_TOP_DBM - GRAPH_BOTTOM_DBM)
            top + (bottom - top) * amount
        }
        for (dbm in intArrayOf(-50, -70, -90)) {
            val y = yFor(dbm.toFloat())
            drawLine(colors.divider, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            drawText(measurer.measure("$dbm", style), topLeft = Offset(0f, y + 1.dp.toPx()))
        }
        val visible = history.filter { now - it.timeMs <= GRAPH_WINDOW_MS }
        if (visible.isEmpty()) return@Canvas
        val xFor = { time: Long -> size.width * (1f - ((now - time) / GRAPH_WINDOW_MS).coerceIn(0f, 1f)) }
        if (visible.size == 1) {
            drawCircle(colors.accent, 2.5.dp.toPx(), Offset(xFor(visible[0].timeMs), yFor(visible[0].rssi.toFloat())))
            return@Canvas
        }
        val path = Path()
        visible.forEachIndexed { index, sample ->
            val x = xFor(sample.timeMs)
            val y = yFor(sample.rssi.toFloat())
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path,
            colors.accent,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun FactRow(fact: Fact) {
    val context = LocalContext.current
    val colors = Blip.colors
    val long = fact.value.length > 24
    val copy = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(fact.label, fact.value))
    }
    val base = if (fact.copyable) {
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Copy ${fact.label}") { copy() }
    } else {
        Modifier.fillMaxWidth()
    }
    if (long) {
        Column(base.padding(vertical = 5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fact.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                if (fact.copyable) CopyGlyph()
            }
            Text(fact.value, style = MaterialTheme.typography.bodySmall)
        }
    } else {
        Row(base.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fact.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            Text(fact.value, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
            if (fact.copyable) {
                Spacer(Modifier.width(6.dp))
                CopyGlyph()
            }
        }
    }
}

@Composable
private fun CopyGlyph() {
    Icon(
        Icons.Outlined.ContentCopy,
        contentDescription = null,
        tint = Blip.colors.muted,
        modifier = Modifier.size(13.dp),
    )
}

@Composable
private fun NicknameDialog(current: String, onSave: (String?) -> Unit, onDismiss: () -> Unit) {
    val colors = Blip.colors
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        title = { Text("Nickname", style = MaterialTheme.typography.titleMedium) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(40) },
                singleLine = true,
                placeholder = { Text("My earbuds") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    cursorColor = colors.accent,
                ),
            )
        },
        confirmButton = { SmallAction("Save") { onSave(text) } },
        dismissButton = {
            if (current.isNotEmpty()) SmallAction("Remove") { onSave(null) } else SmallAction("Cancel", onDismiss)
        },
    )
}

private fun agoLabel(time: Long, now: Long): String {
    val seconds = ((now - time) / 1000).coerceAtLeast(0)
    return when {
        seconds < 3 -> "Now"
        seconds < 60 -> "$seconds s ago"
        else -> DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

private fun dateLabel(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

/** What the sheet can start for a device. The checks decide which buttons appear. */
class SheetActions(
    val canFindIt: (Device) -> Boolean,
    val sweepBlock: (Device) -> SweepBlock?,
    val onFindIt: (Device) -> Unit,
    val onFindDirection: (Device) -> Unit,
    val onForgetDirection: (String) -> Unit,
)

@Composable
private fun ActionRow(device: Device, actions: SheetActions) {
    val findIt = actions.canFindIt(device)
    val block = actions.sweepBlock(device)
    if (!findIt && (block == null || block == SweepBlock.NO_SIGNAL)) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (findIt) PrimaryButton("Find it", onClick = { actions.onFindIt(device) }, modifier = Modifier.weight(1f))
            if (block == null) OutlineButton("Find direction", Modifier.weight(1f)) { actions.onFindDirection(device) }
        }
        if (block != null && block != SweepBlock.NO_SIGNAL) {
            Text(
                text = "No direction sweep: " + block.message.replaceFirstChar { it.lowercase() },
                style = MaterialTheme.typography.bodySmall,
                color = Blip.colors.muted,
            )
        }
    }
}

@Composable
private fun DirectionRow(device: Device, now: Long, onForget: (String) -> Unit) {
    val direction = device.direction
    when {
        direction == null -> FactRow(Fact("Direction", "Unknown, radar angle is for display"))
        direction.source == DirectionSource.SATELLITE ->
            FactRow(Fact("Direction", "${direction.degrees.roundToInt()}° from north"))
        else -> {
            val minutes = ((now - direction.timeMs) / 60_000L).coerceAtLeast(0)
            FactRow(
                Fact(
                    "Direction",
                    "About ${HeadingMath.cardinal(direction.degrees)} (${direction.degrees.roundToInt()}°), " +
                        "from your sweep ${if (minutes == 0L) "just now" else "$minutes min ago"}, " +
                        "${confidenceLabel(direction.confidence)} confidence",
                ),
            )
            Row {
                Spacer(Modifier.weight(1f))
                SmallAction("Forget direction") { onForget(device.id) }
            }
        }
    }
}

@Composable
private fun OutlineButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Blip.colors
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 50.dp),
        shape = CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.accent),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
