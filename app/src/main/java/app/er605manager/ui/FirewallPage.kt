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
fun FirewallPage(state: UiState, model: MainViewModel, adding: Boolean, onAddClosed: () -> Unit) {
    var rule by remember { mutableStateOf<Rule?>(null) }
    var group by remember { mutableStateOf<AddressGroup?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    val firewall = state.firewall
    PageList(state, model, bottomSpace = true) {
        if (firewall == null) {
            item { Loading() }
            return@PageList
        }
        item { GroupTitle("Rules, checked from the top") }
        if (firewall.rules.isEmpty()) item { Section("No rules", note = "Everything is allowed between your networks and out to the internet.") {} }
        itemsIndexed(firewall.rules) { i, r ->
            ListRow(
                r.name, "${state.sideName(r.from)}  →  ${state.sideName(r.to)}\n${r.zones.joinToString(transform = state::zoneName)}" + (if (r.service == "ALL") "" else "  ·  ${r.service}") + if (r.own) "" else "  ·  Read only",
                groupShape(i, firewall.rules.size), if (r.block) R.drawable.ic_block else R.drawable.ic_check, Modifier.padding(bottom = 2.dp),
                highlighted = !r.block, onClick = if (r.own) ({ rule = r }) else null,
            ) { Pill(if (r.block) "Block" else "Allow", !r.block) }
        }
        val groups = firewall.groups.filter { !it.name.startsWith(LIMIT) }
        item { GroupTitle("Address groups") }
        itemsIndexed(groups) { i, g ->
            val locked = state.readOnly(g)
            ListRow(
                g.name, g.members.joinToString { state.addressName(it) }.ifEmpty { "Empty" }, groupShape(i, groups.size), R.drawable.ic_devices,
                Modifier.padding(bottom = 2.dp), onClick = if (locked) null else ({ group = g }),
            ) { if (locked) Pill("Read only", false) }
        }
        item {
            FilledTonalButton({ newGroup = true }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp), enabled = state.canEdit && !state.saving) { Text("New group") }
        }
    }
    if (firewall == null) return
    if (adding) RuleSheet(null, firewall, state, model, onAddClosed)
    rule?.let { RuleSheet(it, firewall, state, model) { rule = null } }
    if (newGroup) GroupSheet(null, firewall, state, model) { newGroup = false }
    group?.let { GroupSheet(it, firewall, state, model) { group = null } }
}

/** A device's name if the address is just that device, or else what the router calls it. */
private fun UiState.addressName(name: String): String =
    firewall?.addresses?.find { it.name == name }?.ip?.let { nameAt(it) ?: it } ?: name

@Composable
private fun RuleSheet(old: Rule?, firewall: Firewall, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var block by remember { mutableStateOf(old?.block ?: true) }
    var zone by remember { mutableStateOf(old?.zones?.firstOrNull() ?: "LAN") }
    var from by remember { mutableStateOf(old?.from ?: Side("ipgroup", "")) }
    var to by remember { mutableStateOf(old?.to ?: Side("ipgroup", "")) }
    var service by remember { mutableStateOf(old?.service ?: "ALL") }
    var position by remember { mutableStateOf("") }
    var askSave by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    val places = firewall.rules.size + if (old == null) 1 else 0
    val nameError = if (old != null) null else if (firewall.rules.any { it.name == name }) "Another rule has this name" else Check.name(name)
    val placeError = if (position.isEmpty() || position.toIntOrNull()?.let { it in 1..places } == true) null else "Enter 1 to $places"
    val sameNetwork = from.network && from == to && !from.except
    fun save() = model.saveRule(old, Change.rule(old, name, block, zone, from, to, service, position.toIntOrNull()), onClose)
    EditSheet(
        old?.name ?: "New rule", if (old?.editable == false) "This rule uses options that only the router's web page can edit." else "The first rule that matches decides, so order matters.",
        state.saving, canSave = nameError == null && placeError == null && from.value.isNotEmpty() && to.value.isNotEmpty() && !sameNetwork && state.canEdit,
        saveLabel = if (old?.editable == false) null else "Save", onSave = { if (Rule.risky(block, listOf(zone), to)) askSave = true else save() },
        onClose = onClose, deleteLabel = if (old != null) "Delete" else null, onDelete = { askDelete = true },
    ) {
        if (old?.editable == false) return@EditSheet
        if (old == null) Field("Name", name, { name = it }, error = nameError.takeIf { name.isNotEmpty() }, hint = "Letters, digits and _")
        Choices(listOf("block" to "Block", "allow" to "Allow"), setOf(if (block) "block" else "allow")) { block = it.first() == "block" }
        Text("Traffic", style = MaterialTheme.typography.titleSmall)
        Choices((listOf("LAN", "VNET", "ALL") + state.home?.wans.orEmpty().map { it.id } + zone).distinct().map { it to state.zoneName(it) }, setOf(zone)) {
            zone = it.first()
            // Whole networks only work between local networks, and the router can't be the far end of internet traffic.
            if (zone != "VNET" && from.network) from = Side("ipgroup", "")
            if (zone != "VNET" && to.network || zone == "LAN" && to.base == "Me") to = Side("ipgroup", "")
        }
        SidePicker("From", from, firewall, state, networks = zone == "VNET", router = false) { from = it }
        SidePicker("To", to, firewall, state, networks = zone == "VNET", router = zone != "LAN") { to = it }
        if (sameNetwork) Text("Pick two different networks.", color = MaterialTheme.colorScheme.error)
        Text("Service", style = MaterialTheme.typography.titleSmall)
        Choices((listOf("ALL") + service + firewall.services).distinct().map { it to if (it == "ALL") "Everything" else it }, setOf(service)) { service = it.first() }
        Field(
            "Position in the list", position, { position = it }, keyboard = KeyboardType.Number, error = placeError,
            hint = if (old == null) "Leave empty to add it last" else "Now ${old.index + 1}. Leave empty to keep it there",
        )
    }
    if (askSave) Confirm(
        "This rule could lock you out", "It can block devices from reaching the router itself, including this app, its web page and DNS. " +
            "Continue only if you're sure this phone isn't affected.", "Save anyway", danger = true,
    ) {
        askSave = false
        if (it) save()
    }
    if (askDelete && old != null) Confirm(
        "Delete ${old.name}?", if (old.block) "What it blocks will be allowed, unless another rule blocks it." else "What it allows may be blocked by a rule further down.", "Delete", danger = true,
    ) {
        askDelete = false
        if (it) model.deleteRule(old, onClose)
    }
}

@Composable
private fun SidePicker(title: String, side: Side, firewall: Firewall, state: UiState, networks: Boolean, router: Boolean, onChange: (Side) -> Unit) {
    val options = buildList {
        add(Side("ipgroup", firewall.anyone))
        if (router) add(Side("ipgroup", "Me"))
        if (networks) state.home?.lans.orEmpty().forEach { add(Side("network", it.label)) }
        firewall.groups.filter { it.name != firewall.anyone && !it.name.startsWith(LIMIT) }.forEach { add(Side("ipgroup", it.name)) }
        if (side.value.isNotEmpty()) add(side.copy(value = side.base))
    }.distinct()
    fun key(s: Side) = "${s.kind}:${s.base}"
    Text(title, style = MaterialTheme.typography.titleSmall)
    Choices(options.map { key(it) to if (it.network) "${it.value} network" else state.sideName(it) }, setOf(key(side))) { picked ->
        val new = options.first { key(it) == picked.first() }
        onChange(if (side.except && new.value != firewall.anyone) new.copy(value = new.value + "_REV") else new)
    }
    if (side.value.isNotEmpty() && side.base != firewall.anyone) SwitchRow("Everyone except this", side.except) {
        onChange(side.copy(value = if (it) side.base + "_REV" else side.base))
    }
}

@Composable
private fun GroupSheet(old: AddressGroup?, firewall: Firewall, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var chosen by remember { mutableStateOf(old?.members.orEmpty().toSet()) }
    var askDelete by remember { mutableStateOf(false) }
    // The app's own speed limit addresses stay out of the way unless this group already has one.
    val addresses = firewall.addresses.filter { it.name in chosen || it.name in old?.members.orEmpty() || !it.name.startsWith(LIMIT) }
    val devices = state.reservations.map { it.ip }.filter { ip -> addresses.none { it.ip == ip } }
    val used = firewall.rules.filter { r -> old != null && listOf(r.from, r.to).any { !it.network && it.base == old.name } }
    val error = if (old != null) null else if (firewall.groups.any { it.name == name }) "Another group has this name" else Check.name(name) ?: if (name.length > 28) "Use up to 28 characters" else null
    EditSheet(
        old?.name ?: "New group", if (used.isEmpty()) null else "Used by ${used.joinToString { it.name }}.", state.saving,
        canSave = error == null && chosen.isNotEmpty() && chosen != old?.members?.toSet() && state.canEdit,
        onSave = {
            val known = firewall.addresses.map { it.name }.toSet()
            model.saveGroup(old, name, chosen.filter { it in known || it in old?.members.orEmpty() }, chosen.filter { it in devices }, onClose)
        },
        onClose = onClose, deleteLabel = if (old != null && used.isEmpty()) "Delete" else null, onDelete = { askDelete = true },
    ) {
        if (old == null) Field("Name", name, { name = it }, error = error.takeIf { name.isNotEmpty() }, hint = "Letters, digits and _")
        fun flip(key: String) = { on: Boolean -> chosen = if (on) chosen + key else chosen - key }
        addresses.forEach { a -> SwitchRow(a.ip?.let { ip -> state.nameAt(ip)?.let { "$it ($ip)" } } ?: "${a.name} (${a.ip ?: a.scope})", a.name in chosen, onChange = flip(a.name)) }
        devices.forEach { ip -> SwitchRow("${state.nameAt(ip) ?: "Unnamed device"} ($ip)", ip in chosen, onChange = flip(ip)) }
        Text(
            "A device is listed once its address is reserved on the Devices page, because groups go by address.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (askDelete && old != null) Confirm("Delete ${old.name}?", "No rule uses this group.", "Delete", danger = true) {
        askDelete = false
        if (it) model.deleteGroup(old, onClose)
    }
}
