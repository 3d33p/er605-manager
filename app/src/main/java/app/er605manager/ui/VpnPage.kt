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
fun VpnPage(state: UiState, model: MainViewModel) {
    var turnOff by remember { mutableStateOf<Tunnel?>(null) }
    var addTo by remember { mutableStateOf<String?>(null) }
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    fun serverOf(sid: String?) = state.servers.find { sid != null && sid in WireGuard.ids(it) }
    val tunnels = state.tunnels
    val ready = !state.saving && state.canEdit
    PageList(state, model) {
        if (tunnels == null) {
            item { Loading() }
            return@PageList
        }
        item { GroupTitle("WireGuard") }
        if (tunnels.isEmpty()) item { Section("No WireGuard server", note = "Set one up on the router's web page and it appears here.") {} }
        items(tunnels) { t ->
            Section(
                t.name, Modifier.padding(bottom = 12.dp), note = "${t.address}  ·  port ${t.port}",
                action = {
                    Switch(t.enabled, { if (it) model.toggleTunnel(t, true) else turnOff = t }, Modifier.semantics { contentDescription = t.name }, enabled = ready && t.server != null)
                },
            ) {
                Detail("Received", t.received)
                Detail("Sent", t.sent)
                t.server?.let { s ->
                    FilledTonalButton({ addTo = s.raw.text("sid") }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = ready) {
                        AppIcon(R.drawable.ic_qr)
                        Spacer(Modifier.width(8.dp))
                        Text("Add a device")
                    }
                }
            }
        }
        if (state.peers.isNotEmpty()) item { GroupTitle("Peers") }
        itemsIndexed(state.peers) { i, p ->
            ListRow(
                p.name, "${p.address.substringBefore('/')}  ·  ${p.lastSeen}", groupShape(i, state.peers.size), R.drawable.ic_devices,
                Modifier.padding(bottom = 2.dp), highlighted = p.enabled, onClick = if (serverOf(p.sid) == null) null else ({ shown = p.sid }),
            ) { if (!p.enabled) Pill("Off", false) }
        }
        item { GroupTitle("Dynamic DNS") }
        if (state.ddns.isEmpty()) item { Section("No dynamic DNS", note = "Add a service on the router's web page and it appears here.") {} }
        items(state.namedDdns) { d ->
            Section(
                d.domain, Modifier.padding(bottom = 12.dp), note = listOf(d.service.label, d.wan).filter { it.isNotEmpty() }.joinToString("  ·  "),
                action = { Switch(d.enabled, { model.toggleDdns(d, it) }, Modifier.semantics { contentDescription = d.domain }, enabled = ready) },
            ) { Detail("Status", d.state) }
        }
    }
    state.servers.find { it.raw.text("sid") == addTo }?.let { s ->
        AddPeerSheet(s, state, model, { addTo = null; shown = it }) { addTo = null }
    }
    val server = serverOf(shown)
    val peer = state.peers.find { it.sid == shown }
    if (server != null && peer != null) PeerSheet(peer, server, state, model) { shown = null }
    turnOff?.let { t ->
        Confirm("Turn off ${t.name}?", "If you're connected through this VPN now, you'll lose access until it's turned on again from home.", "Turn off", danger = true) {
            turnOff = null
            if (it) model.toggleTunnel(t, false)
        }
    }
}
