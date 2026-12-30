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
fun DevicesPage(state: UiState, model: MainViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var lan by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Device?>(null) }
    val lans = state.home?.lans.orEmpty()
    val devices = state.devices
    val shown = devices.orEmpty().filter {
        (lan.isEmpty() || it.lan?.id == lan) &&
            (query.isBlank() || listOf(it.name, it.ip, it.mac, it.mac.replace('-', ':')).any { v -> v.contains(query.trim(), true) })
    }
    val (leased, absent) = shown.partition { it.leaseLeft != null }
    PageList(state, model) {
        if (devices == null) {
            item { Loading() }
            return@PageList
        }
        item { Field("Search by name, IP or MAC", query, { query = it }) }
        if (lans.size > 1) item {
            Box(Modifier.padding(top = 8.dp)) {
                Choices(listOf("" to "All") + lans.map { it.id to it.label }, setOf(lan)) { lan = it.first() }
            }
        }
        if (shown.isEmpty()) item {
            Empty(R.drawable.ic_devices, "No devices found", if (devices.isEmpty()) "Devices appear once the router gives them an address." else "Try another name or network.")
        }
        group("Active leases (${leased.size})", leased) { editing = it }
        group("Reserved, no active lease (${absent.size})", absent) { editing = it }
    }
    editing?.let { ReserveSheet(it, state, model) { editing = null } }
}

private fun LazyListScope.group(title: String, devices: List<Device>, onClick: (Device) -> Unit) {
    if (devices.isEmpty()) return
    item { GroupTitle(title) }
    itemsIndexed(devices, key = { _, d -> "$title${d.mac}${d.ip}" }) { i, d ->
        ListRow(
            d.name, listOfNotNull(d.ip, d.lan?.label).joinToString("  ·  "), groupShape(i, devices.size),
            if (d.reservation != null) R.drawable.ic_pin else R.drawable.ic_devices,
            Modifier.padding(bottom = 2.dp), highlighted = d.reservation != null, onClick = { onClick(d) },
        ) { if (d.reservation != null) Pill("Reserved", true) }
    }
}

@Composable
private fun ReserveSheet(device: Device, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val old = device.reservation
    val lan = device.lan
    var name by remember { mutableStateOf(device.name.takeIf { it != "Unnamed device" }.orEmpty()) }
    var ip by remember { mutableStateOf(device.ip) }
    val taken = state.reservations.any { it.ip == ip && it.mac != device.mac }
    val error = when {
        lan == null -> "This address isn't on a known network"
        taken -> "Another device has this address reserved"
        else -> Check.ipIn(ip, lan.ip, lan.mask)
    }
    EditSheet(
        device.name,
        if (old == null) "Reserve an address so this device always gets the same one." else "This device always gets the address below.",
        state.saving, canSave = error == null && state.canEdit,
        onSave = { model.reserve(old, device.mac, ip, name, lan!!.id, onClose) }, onClose = onClose,
        deleteLabel = if (old != null) "Remove" else null, onDelete = { old?.let { model.unreserve(it, onClose) } },
    ) {
        Detail("MAC address", device.mac.replace('-', ':'))
        Detail("Network", lan?.label.orEmpty())
        Detail("Lease ends in", device.leaseLeft.orEmpty())
        Field("Name", name, { if (it.length <= 50) name = it })
        Field("Reserved address", ip, { ip = it }, keyboard = KeyboardType.Decimal, error = error, hint = "The device switches over when it reconnects")
    }
}
