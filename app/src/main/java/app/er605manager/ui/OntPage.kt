package app.er605manager.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.er605manager.*
import app.er605manager.R
import app.er605manager.core.*

private fun power(value: Double?) = if (value == null) "--" else "%.2f dBm".format(value)

/** What Home adds to a connection's row. Empty unless an ONT is set up for it. */
fun UiState.fibreLine(wan: String): String {
    val ont = onts[wan]?.takeIf { ontOn } ?: return ""
    return "\n" + when {
        ont.problem != null -> "Fibre: can't read the ONT"
        ont.reading != null -> "RX ${power(ont.reading.rx)}"
        else -> "Reading the ONT"
    }
}

/** A label for Home, only when the signal needs attention. */
@Composable
fun FibreWarning(state: UiState, wan: String) {
    val ont = state.onts[wan]?.takeIf { state.ontOn && it.problem == null } ?: return
    ont.reading?.signal?.takeIf { it != Signal.Good }?.let { SignalPill(it) }
}

@Composable
private fun SignalPill(signal: Signal) = Pill(signal.label, signal == Signal.Good, bad = signal == Signal.Low || signal == Signal.Strong || signal == Signal.None)

@Composable
fun OntCard(wan: String, state: UiState, model: MainViewModel) {
    val ont = state.onts[wan]?.takeIf { state.ontOn } ?: return
    val r = ont.reading
    Section(
        "${state.wanName(wan)} fibre", Modifier.padding(bottom = 12.dp), note = "ONT at ${ont.setup.host}",
        action = { if (ont.busy) LoadingIndicator(Modifier.size(36.dp)) else if (r != null && ont.problem == null) SignalPill(r.signal) },
    ) {
        ont.problem?.let { problem ->
            Text(problem, color = MaterialTheme.colorScheme.error)
            if (ont.inUse) FilledTonalButton({ model.readOnt(wan, takeOver = true) }, enabled = state.canEdit && !ont.busy) { Text("Sign them out and read") }
        }
        if (r == null) return@Section
        Text("RX ${power(r.rx)}", style = MaterialTheme.typography.headlineSmall)
        Text(
            when (r.signal) {
                Signal.Good -> "In the range this ONT is made for."
                Signal.Weak -> "Close to the lowest it's rated for, which is ${RX_LIMIT.toInt()} dBm."
                Signal.Low -> "Below the lowest it's rated for, which is ${RX_LIMIT.toInt()} dBm. Expect dropouts, and call the provider."
                Signal.Strong -> "Stronger than it's rated for, which can cause errors."
                Signal.None -> "No light is reaching it. Check the fibre, then call the provider."
            },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (ont.history.size > 1) RxChart(ont.history)
        Detail("Status", r.status)
        Detail("Type", r.type)
        Detail("TX power", power(r.tx))
        Detail("Temperature", "%.1f °C".format(r.temperature))
        Detail("Supply voltage", "%.2f V".format(r.volts))
        Detail("Bias current", "%.2f mA".format(r.bias))
        Detail("CPU", r.cpu?.let { "$it%" }.orEmpty())
        Detail("Memory", r.memory?.let { "$it%" }.orEmpty())
        Detail("Uptime", duration(r.uptime))
        Detail("Model", r.model)
        Detail("Firmware", r.firmware)
        Detail("Last read", java.time.Instant.ofEpochMilli(ont.readAt).stamp())
    }
}

private fun java.time.Instant.stamp(): String =
    java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm").format(atZone(java.time.ZoneId.systemDefault()))

/** RX over time, with the ONT's limit as a dashed line. */
@Composable
private fun RxChart(points: List<RxPoint>) {
    val line = MaterialTheme.colorScheme.primary
    val limit = MaterialTheme.colorScheme.error
    val low = points.minOf { it.dbm }
    val high = points.maxOf { it.dbm }
    val bottom = minOf(low, RX_LIMIT) - 1
    val top = maxOf(high, RX_LIMIT) + 1
    val start = points.first().time
    val span = (points.last().time - start).coerceAtLeast(1)
    val words = "RX history, lowest ${power(low)}, highest ${power(high)}"
    Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = words }) {
        fun y(value: Double) = (size.height * (top - value) / (top - bottom)).toFloat()
        drawLine(
            limit, Offset(0f, y(RX_LIMIT)), Offset(size.width, y(RX_LIMIT)), 1.5.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx())),
        )
        val path = Path()
        points.forEachIndexed { i, p ->
            val x = size.width * (p.time - start) / span
            if (i == 0) path.moveTo(x, y(p.dbm)) else path.lineTo(x, y(p.dbm))
        }
        drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Text(
        "Between ${power(low)} and ${power(high)} since ${java.time.Instant.ofEpochSecond(start).stamp()}",
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The part of Settings where ONTs are added. */
@Composable
fun OntSettings(state: UiState, model: MainViewModel) {
    var editing by remember { mutableStateOf<String?>(null) }
    val wans = state.home?.wans.orEmpty().map { it.id }.let { it + (state.onts.keys - it.toSet()) }
    Section(
        "Fibre ONTs", Modifier.padding(top = 12.dp), note = "Shows the light level your TP-Link XZ000-G7 ONTs receive.",
        action = { Switch(state.ontOn, model::switchOnts, Modifier.semantics { contentDescription = "Fibre ONTs" }) },
    ) {}
    if (state.ontOn) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        wans.forEachIndexed { i, wan ->
            val ont = state.onts[wan]
            ListRow(
                state.wanName(wan), if (ont == null) "Not set up" else ont.setup.host + (ont.problem?.let { "\n$it" }.orEmpty()), groupShape(i, wans.size),
                R.drawable.ic_fibre, highlighted = ont != null, onClick = { editing = wan },
            ) { AppIcon(if (ont == null) R.drawable.ic_add else R.drawable.ic_edit) }
        }
    }
    editing?.let { OntSheet(it, state, model) { editing = null } }
}

@Composable
private fun OntSheet(wan: String, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val old = state.onts[wan]?.setup
    var host by remember { mutableStateOf(old?.host.orEmpty()) }
    var same by remember { mutableStateOf(old?.same ?: false) }
    var password by remember { mutableStateOf("") }
    // A saved password belongs to the address it was typed for.
    val kept = old != null && !old.same && old.host == host.trim()
    val error = OntClient.problem(host.trim()) ?: if (state.onts.any { it.key != wan && it.value.setup.host == host.trim() }) "Another connection uses this address" else null
    EditSheet(
        "ONT on ${state.wanName(wan)}", "The address and password of the ONT's own web page.", saving = false,
        canSave = error == null && (same || password.isNotEmpty() || kept),
        onSave = {
            model.saveOnt(wan, OntSetup(host.trim(), same), password.ifEmpty { null })
            onClose()
        },
        onClose = onClose, deleteLabel = if (old != null) "Remove" else null,
        onDelete = {
            model.removeOnt(wan)
            onClose()
        },
    ) {
        Field("ONT address", host, { host = it }, keyboard = KeyboardType.Decimal, error = error.takeIf { host.isNotEmpty() }, hint = "Such as 192.168.10.1")
        SwitchRow("Use the router's password", same) { same = it }
        if (!same) Field("ONT password", password, { password = it }, secret = true, hint = if (kept) "Leave empty to keep the saved one" else null)
        Text(
            if (same) "The ONT has no encryption, so your router's password would travel to it as plain text. A different password for the ONT is safer."
            else "The app stores it encrypted, but the ONT itself has no encryption, so don't use a password you use elsewhere.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
