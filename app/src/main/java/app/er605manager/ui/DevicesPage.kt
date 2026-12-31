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
    val devices = state.named
    val shown = devices.orEmpty().filter {
        (lan.isEmpty() || it.lan?.id == lan) &&
            (query.isBlank() || listOf(it.name, it.routerName.orEmpty(), it.ip, it.mac, it.mac.replace('-', ':')).any { v -> v.contains(query.trim(), true) })
    }
    val (leased, away) = shown.partition { it.leaseLeft != null }
    val (absent, blocked) = away.partition { it.reservation != null }
    val filtering = state.blocking?.on == true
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
        group("Active leases (${leased.size})", leased, filtering, state) { editing = it }
        group("Reserved, no active lease (${absent.size})", absent, filtering, state) { editing = it }
        group("On the block list (${blocked.size})", blocked, filtering, state) { editing = it }
    }
    editing?.let { DeviceSheet(it, state, model) { editing = null } }
}

private fun LazyListScope.group(title: String, devices: List<Device>, filtering: Boolean, state: UiState, onClick: (Device) -> Unit) {
    if (devices.isEmpty()) return
    item { GroupTitle(title) }
    itemsIndexed(devices, key = { _, d -> "$title${d.mac}${d.ip}" }) { i, d ->
        ListRow(
            d.name, listOfNotNull(d.ip.ifEmpty { d.mac.replace('-', ':') }, d.lan?.label).joinToString("  ·  "), groupShape(i, devices.size),
            state.iconOf(d.mac) ?: if (d.listed != null && filtering) R.drawable.ic_block else usualIcon(d),
            Modifier.padding(bottom = 2.dp), highlighted = d.reservation != null, onClick = { onClick(d) },
        ) { if (d.listed != null && filtering) Pill("Blocked", false) else if (d.reservation != null) Pill("Reserved", true) }
    }
}

@Composable
fun DeviceSheet(device: Device, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val old = device.reservation
    val lan = device.lan
    var name by remember { mutableStateOf(device.name.takeIf { it != UNNAMED }.orEmpty()) }
    var ip by remember { mutableStateOf(old?.ip ?: device.ip) }
    val renamed = name.trim() != device.name.takeIf { it != UNNAMED }.orEmpty()
    // The router only keeps names for reserved devices, and one from the app has to be written its way.
    val change = if (lan == null) null else device.noteFor(name)
    val note = change ?: routerNote(name)
    val writes = change != null
    val taken = state.reservations.any { it.ip == ip && it.mac != device.mac }
    val error = when {
        lan == null -> "This address isn't on a known network"
        taken -> "Another device has this address reserved"
        else -> Check.ipIn(ip, lan.ip, lan.mask)
    }
    EditSheet(
        device.name,
        if (lan == null) null else if (old == null) "Reserve an address so this device always gets the same one." else "This device always gets the address below.".takeIf { lan != null },
        state.saving, saveLabel = if (lan != null && old == null) "Reserve" else "Save",
        canSave = if (lan == null) renamed else if (old == null) error == null && state.canEdit else (renamed || writes || ip != old.ip) && (ip == old.ip || error == null) && (state.canEdit || ip == old.ip && !writes),
        onSave = {
            if (renamed) model.rename(device, name)
            when {
                lan != null && ip != old?.ip -> model.reserve(old, device.mac, ip, if (old == null || writes) note else old.note, lan.id, onClose)
                old != null && writes -> model.saveNote(old, note, onClose)
                else -> onClose()
            }
        },
        onClose = onClose,
        deleteLabel = if (old != null) "Unreserve" else null, onDelete = { old?.let { model.unreserve(it, onClose) } },
    ) {
        Field(
            "Name", name, { if (it.length <= 50) name = it },
            hint = when {
                writes -> if (old?.note.isNullOrEmpty()) "Save also names it $note on the router" else "On the router it's ${old?.note}. Save changes that to $note"
                old != null && device.routerName != null -> "On the router it's ${old.note}. Leave empty to use that name here too"
                old != null -> "Saved in this app and on the router"
                renamed && lan != null && note.isNotEmpty() -> "Reserve also names it $note on the router. Save name keeps it in this app"
                device.routerName != null -> "Only in this app. Leave empty to use the router's name, ${device.routerName}"
                else -> "Only in this app until you reserve an address"
            },
        )
        IconPicker(device, state, model)
        if (isPrivateMac(device.mac)) Text(
            "This device uses a private MAC address. If it changes to a new one, it shows up as a new device without this name.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (renamed && lan != null && old == null) FilledTonalButton(
            {
                model.rename(device, name)
                onClose()
            },
            Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text("Save name") }
        Detail("MAC address", device.mac.replace('-', ':'))
        Detail("Calls itself", device.ownName)
        BlockControl(device, state, model, onClose)
        if (lan == null) return@EditSheet
        Detail("Network", lan.label)
        state.leaseBegan(device)?.let { Detail("Joined or renewed", moment(it)) }
        Detail("Lease ends in", device.leaseLeft.orEmpty())
        state.leaseMinutes(device)?.let { Detail("Lease time on ${lan.label}", duration(it * 60)) }
        Field("Reserved address", ip, { ip = it }, keyboard = KeyboardType.Decimal, error = error, hint = "The device switches over when it reconnects")
    }
}

@Composable
private fun BlockControl(device: Device, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val blocking = state.blocking ?: return
    var ask by remember { mutableStateOf(false) }
    val entry = device.listed
    val note = when {
        blocking.on && blocking.allowList -> "The router only lets in devices on an allow list, so the app can't block one here."
        device.mac == blocking.self -> "This is the phone you're using, so it can't be blocked from here."
        else -> null
    }
    if (note != null) return Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (entry != null && blocking.on) FilledTonalButton(
        { model.unblock(entry, device.name, onClose) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = state.canEdit && !state.saving,
    ) { Text("Unblock") }
    else OutlinedButton(
        { ask = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = state.canEdit && !state.saving,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) {
        AppIcon(R.drawable.ic_block)
        Spacer(Modifier.width(8.dp))
        Text("Block")
    }
    val others = blocking.list.count { it.mac != device.mac }
    if (ask) Confirm(
        "Block ${device.name}?",
        (if (blocking.scope == "WAN") "It loses internet access until you unblock it." else "It can't use the router or the internet until you unblock it.") +
            (if (!blocking.on && others > 0) " Blocking is off right now, so this also blocks the $others other device${if (others == 1) "" else "s"} already on the router's list." else "") +
            " A phone that uses a private or random MAC address can get around this.",
        "Block", danger = true,
    ) {
        ask = false
        if (it) model.block(device, onClose)
    }
}

/** `2:05 PM` today, and with the date on any other day. */
@Composable
private fun moment(time: Long): String {
    val today = android.text.format.DateUtils.isToday(time)
    val clock = android.text.format.DateUtils.formatDateTime(
        androidx.compose.ui.platform.LocalContext.current, time,
        android.text.format.DateUtils.FORMAT_SHOW_TIME or
            if (today) 0 else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH,
    )
    return if (today) "Today, $clock" else clock
}
