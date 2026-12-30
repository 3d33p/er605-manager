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
fun AddPeerSheet(server: VpnServer, state: UiState, model: MainViewModel, onAdded: (String) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val taken = server.raw.objects("peers").any { it.text("client_name") == name }
    val error = if (taken) "Another device has this name" else Check.name(name)
    EditSheet(
        "Add a device", "The router makes the keys and picks an address. You then scan a code with the WireGuard app on that device.",
        state.saving, canSave = error == null && state.canEdit, saveLabel = "Add", onSave = { model.addPeer(server, name, onAdded) }, onClose = onClose,
    ) {
        Field("Name", name, { name = it }, error = error.takeIf { name.isNotEmpty() }, hint = "Letters, digits and _")
        Text(
            "Saving can briefly interrupt devices that are connected now.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun PeerSheet(peer: Peer, server: VpnServer, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var host by rememberSaveable { mutableStateOf(WireGuard.address(server, state.ddns, state.home?.wans.orEmpty())) }
    var everything by rememberSaveable { mutableStateOf(false) }
    var dns by rememberSaveable { mutableStateOf("1.1.1.1") }
    var askRemove by remember { mutableStateOf(false) }
    // ONTs sit outside the home network, so they need their own way through the tunnel.
    val onts = if (state.ontOn) state.onts.values.map { it.setup.host.substringBefore(':') + "/32" } else emptyList()
    val networks = WireGuard.networks(server, state.home?.lans.orEmpty()) + onts
    val config = WireGuard.config(server, peer.sid, host.trim(), everything, networks, dns.trim())
    val valid = Check.host(host.trim()) == null && (!everything || Check.ip(dns.trim()) == null)
    val files = androidx.compose.ui.platform.LocalContext.current.applicationContext.contentResolver
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { place -> if (place != null && config != null) model.saveConfig { files.openOutputStream(place, "wt")!!.use { it.write(config.toByteArray()) } } }
    EditSheet(
        peer.name, "${peer.address.substringBefore('/')}  ·  ${peer.lastSeen}", state.saving, canSave = config != null && valid,
        saveLabel = if (config == null) null else "Save as file", onSave = { picker.launch(WireGuard.fileName(peer.name)) }, onClose = onClose,
        deleteLabel = "Remove", onDelete = { askRemove = true },
    ) {
        Detail("Received", peer.received)
        Detail("Sent", peer.sent)
        if (config == null) {
            Text("The router doesn't have this device's private key, so the app can't make a code for it.")
            return@EditSheet
        }
        if (valid) QrCode(config, "WireGuard code for ${peer.name}", Modifier.align(Alignment.CenterHorizontally))
        Text("In the WireGuard app, tap + and choose Scan from QR code.", style = MaterialTheme.typography.bodyMedium)
        Text(
            "It holds this device's private key. Anyone who gets it can join your network, so use it for this device only.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Choices(listOf("home" to "Home network only", "all" to "All internet traffic"), setOf(if (everything) "all" else "home")) { everything = it.first() == "all" }
        Field(
            "Your home address on the internet", host, { host = it }, keyboard = KeyboardType.Uri, error = Check.host(host.trim()),
            hint = if (isPrivate(host.trim())) "This is a private address, so it won't work from outside" else if (ipNumber(host.trim()) != null) "Change the code if this address ever changes" else null,
        )
        if (everything) Field("DNS server", dns, { dns = it }, keyboard = KeyboardType.Decimal, error = Check.ip(dns.trim()))
    }
    if (askRemove) Confirm("Remove ${peer.name}?", "It can't connect to your VPN any more. To bring it back, you'd add it again with a new code.", "Remove", danger = true) {
        askRemove = false
        if (it) model.removePeer(server, peer, onClose)
    }
}

/** Always black on white, because many scanners can't read light codes on dark. */
@Composable
private fun QrCode(text: String, description: String, modifier: Modifier = Modifier) {
    val code = remember(text) {
        com.google.zxing.qrcode.QRCodeWriter().encode(
            text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0),
        )
    }
    Surface(modifier.widthIn(max = 300.dp).fillMaxWidth().semantics { contentDescription = description }, RoundedCornerShape(20.dp), Color.White) {
        Canvas(Modifier.padding(20.dp).aspectRatio(1f)) {
            val cell = size.width / code.width
            for (y in 0 until code.height) for (x in 0 until code.width) if (code[x, y])
                // The overlap hides hairlines between neighbouring squares.
                drawRect(Color.Black, Offset(x * cell, y * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
