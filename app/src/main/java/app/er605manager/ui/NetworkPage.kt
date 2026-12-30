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
fun NetworkPage(state: UiState, model: MainViewModel) {
    var editing by remember { mutableStateOf<Dhcp?>(null) }
    var naming by remember { mutableStateOf<Wan?>(null) }
    val networks = state.dhcp
    PageList(state, model) {
        if (networks == null) {
            item { Loading() }
            return@PageList
        }
        item { GroupTitle("Local networks") }
        items(networks) { n ->
            Section(
                n.name, Modifier.padding(bottom = 12.dp), note = "${n.ip}  ·  VLAN ${n.vlan}",
                action = { FilledTonalIconButton({ editing = n }, enabled = state.canEdit) { AppIcon(R.drawable.ic_edit, "Edit ${n.name}") } },
            ) {
                Detail("Gives out addresses", if (n.enabled) "On" else "Off")
                if (n.enabled) {
                    Detail("Address range", "${n.start} to ${n.end.substringAfterLast('.')}" + if (n.ranges > 1) " and ${n.ranges - 1} more" else "")
                    Detail("Lease time", n.leaseMinutes.toLongOrNull()?.let { duration(it * 60) } ?: n.leaseMinutes)
                    Detail("DNS", listOf(n.dns1, n.dns2).filter { it.isNotEmpty() }.joinToString().ifEmpty { "Router" })
                }
            }
        }
        item { GroupTitle("Internet connections") }
        items(state.home?.wans.orEmpty()) { w ->
            Section(
                w.label, Modifier.padding(bottom = 12.dp), note = listOfNotNull(w.routerLabel.takeIf { it != w.label }, w.type).joinToString("  ·  "),
                action = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(if (w.online) "Online" else "Down", w.online)
                        FilledTonalIconButton({ naming = w }) { AppIcon(R.drawable.ic_edit, "Rename ${w.label}") }
                    }
                },
            ) {
                Detail("Address", w.ip)
                Detail("Subnet mask", w.mask)
                Detail("Gateway", w.gateway)
                Detail("DNS", w.dns.joinToString())
                Detail("MAC address", w.mac.replace('-', ':'))
            }
            OntCard(w.id, state, model)
        }
    }
    editing?.let { DhcpSheet(it, state, model) { editing = null } }
    naming?.let { WanSheet(it, state, model) { naming = null } }
}

@Composable
private fun WanSheet(wan: Wan, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf(wan.label) }
    val taken = state.home?.wans.orEmpty().any { it.id != wan.id && name.trim() in listOf(it.label, it.routerLabel) }
    EditSheet(
        "Rename ${wan.label}", "Such as your provider's name. The connection's settings can only be changed on the router's web page.", saving = false,
        canSave = !taken && name.trim() != wan.label,
        onSave = {
            model.renameWan(wan, name)
            onClose()
        },
        onClose = onClose,
    ) {
        Field(
            "Name", name, { if (it.length <= 24) name = it }, error = if (taken) "Another connection has this name" else null,
            hint = "Only in this app. Leave empty to use the router's name, ${wan.routerLabel}",
        )
    }
}

@Composable
private fun DhcpSheet(old: Dhcp, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var on by remember { mutableStateOf(old.enabled) }
    var start by remember { mutableStateOf(old.start) }
    var end by remember { mutableStateOf(old.end) }
    var lease by remember { mutableStateOf(old.leaseMinutes) }
    var dns1 by remember { mutableStateOf(old.dns1) }
    var dns2 by remember { mutableStateOf(old.dns2) }
    var askOff by remember { mutableStateOf(false) }
    val startError = Check.ipIn(start, old.ip, old.mask)
    val endError = Check.ipIn(end, old.ip, old.mask)
        ?: if (startError == null && ipNumber(end)!! < ipNumber(start)!!) "Must come after the first address" else null
    val leaseError = Check.lease(lease)
    val dns1Error = if (dns1.isEmpty()) (if (dns2.isEmpty()) null else "Fill this one in first") else Check.ip(dns1)
    val dns2Error = if (dns2.isEmpty()) null else Check.ip(dns2)
    fun save() = model.saveDhcp(old, Change.dhcp(old, on, start, end, lease, dns1, dns2), onClose)
    EditSheet(
        "${old.name} network", "The router's own address and VLAN can only be changed on its web page.",
        state.saving, canSave = listOf(startError, endError, leaseError, dns1Error, dns2Error).all { it == null } && state.canEdit,
        onSave = { if (old.enabled && !on) askOff = true else save() }, onClose = onClose,
    ) {
        SwitchRow("Give out addresses (DHCP)", on) { on = it }
        Field("First address", start, { start = it }, keyboard = KeyboardType.Decimal, error = startError, enabled = on)
        Field("Last address", end, { end = it }, keyboard = KeyboardType.Decimal, error = endError, enabled = on)
        Field("Lease time in minutes", lease, { lease = it }, keyboard = KeyboardType.Number, error = leaseError, enabled = on)
        Field("DNS server", dns1, { dns1 = it }, keyboard = KeyboardType.Decimal, error = dns1Error, enabled = on)
        Field("Second DNS server (optional)", dns2, { dns2 = it }, keyboard = KeyboardType.Decimal, error = dns2Error, enabled = on)
    }
    if (askOff) Confirm(
        "Turn off DHCP on ${old.name}?",
        "Devices won't get an address when they next connect, including this phone, unless something else on the network gives them out.",
        "Turn off", danger = true,
    ) {
        askOff = false
        if (it) save()
    }
}
