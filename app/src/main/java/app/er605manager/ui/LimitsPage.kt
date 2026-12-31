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

@Composable
fun LimitsPage(state: UiState, model: MainViewModel, adding: Boolean, onAddClosed: () -> Unit) {
    var editing by remember { mutableStateOf<SpeedLimit?>(null) }
    val limits = state.limits
    val ready = !state.saving && state.canEdit
    PageList(state, model, bottomSpace = true) {
        if (limits == null) {
            item { Loading() }
            return@PageList
        }
        item {
            Section(
                "Speed limits", Modifier.padding(bottom = 12.dp),
                note = when {
                    limits.forUsage.isNotEmpty() -> "Limits below apply to internet traffic. Data usage needs this on, so turn that off first."
                    limits.on -> "Limits below apply to internet traffic."
                    else -> "Off. Nothing below is applied."
                },
                action = { Switch(limits.on, model::switchLimits, Modifier.semantics { contentDescription = "Speed limits" }, enabled = ready && limits.forUsage.isEmpty()) },
            ) {}
        }
        val own = limits.own
        if (own.isEmpty()) item {
            Empty(R.drawable.ic_speed, "No limits", "Add one to cap how much of your internet speed a network or device can use.")
        }
        itemsIndexed(own.map { it.copy(label = state.nameOf(it)) }) { i, limit ->
            ListRow(
                limit.label, "↓ ${speed(limit.down)}   ↑ ${speed(limit.up)}" + if (limit.shared) "" else "\nFor each device", groupShape(i, own.size),
                if (limit.network) R.drawable.ic_network else state.iconOf(state.macOf(limit)) ?: R.drawable.ic_devices, Modifier.padding(bottom = 2.dp),
                highlighted = limits.on && limit.enabled, onClick = { editing = limit },
            ) { Switch(limit.enabled, { model.toggleLimit(limit, it) }, Modifier.semantics { contentDescription = "Limit ${limit.label}" }, enabled = ready) }
        }
    }
    if (adding) LimitSheet(null, state, model, onAddClosed)
    editing?.let { LimitSheet(it, state, model) { editing = null } }
}

private fun speed(kbps: Int) = "${mbps(kbps)} Mbps"

@Composable
private fun LimitSheet(old: SpeedLimit?, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var network by remember { mutableStateOf(old?.network ?: false) }
    var pick by remember { mutableStateOf("") }
    var down by remember { mutableStateOf(old?.let { mbps(it.down) }.orEmpty()) }
    var up by remember { mutableStateOf(old?.let { mbps(it.up) }.orEmpty()) }
    var shared by remember { mutableStateOf(old?.shared ?: true) }
    var askDelete by remember { mutableStateOf(false) }
    val used = state.limits?.own.orEmpty()
    val devices = state.reservations.filter { r -> used.none { it.target == "limit_" + r.ip.replace('.', '_') } }
    val lans = state.home?.lans.orEmpty().filter { lan -> used.none { it.network && it.target == lan.label } }
    val valid = Check.speed(down) == null && Check.speed(up) == null && !(down.isBlank() && up.isBlank())
    EditSheet(
        old?.label ?: "New limit", if (old == null) null else if (old.network) "Limits this network." else "Limits this device.",
        state.saving, canSave = valid && state.canEdit && (old != null || pick.isNotEmpty()),
        onSave = {
            val d = kbps(down)!!
            val u = kbps(up)!!
            if (old != null) model.editLimit(old, d, u, shared, onClose)
            else if (network) lans.find { it.id == pick }?.let { model.limitNetwork(it, d, u, shared, onClose) }
            else devices.find { it.ip == pick }?.let { model.limitDevice(it, d, u, onClose) }
        },
        onClose = onClose, deleteLabel = if (old != null) "Delete" else null, onDelete = { askDelete = true },
    ) {
        if (old == null) {
            Choices(listOf("device" to "A device", "network" to "A whole network"), setOf(if (network) "network" else "device")) {
                network = it.first() == "network"
                pick = ""
            }
            if (network) Choices(lans.map { it.id to it.label }, setOf(pick)) { pick = it.first() }
            else if (devices.isEmpty()) Text("Reserve an address for the device on the Devices page first. The router limits devices by address.")
            else {
                Choices(devices.map { it.ip to (state.nameAt(it.ip) ?: it.ip) }, setOf(pick)) { pick = it.first() }
                Text(
                    "Only devices with a reserved address are listed, because the router limits by address.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Download Mbps", down, { down = it }, Modifier.weight(1f), KeyboardType.Decimal, Check.speed(down), hint = "Empty for 1000, the highest")
            Field("Upload Mbps", up, { up = it }, Modifier.weight(1f), KeyboardType.Decimal, Check.speed(up), hint = "Empty for 1000, the highest")
        }
        if (network) Choices(listOf("share" to "Shared by everyone", "priv" to "For each device"), setOf(if (shared) "share" else "priv")) {
            shared = it.first() == "share"
        }
    }
    if (askDelete && old != null) Confirm("Remove this limit?", "${old.label} can use the full speed again.", "Remove", danger = true) {
        askDelete = false
        if (it) model.deleteLimit(old, onClose)
    }
}
