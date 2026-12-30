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
fun UpnpPage(state: UiState, model: MainViewModel) {
    var ask by remember { mutableStateOf(false) }
    val upnp = state.upnp
    val ready = !state.saving && state.canEdit
    val lans = state.home?.lans.orEmpty().map { it.id to it.label }
    val wans = state.home?.wans.orEmpty().map { it.id to it.label }
    PageList(state, model) {
        if (upnp == null) {
            item { Loading() }
            return@PageList
        }
        item {
            Section(
                "UPnP", note = "Lets apps and game consoles open the ports they need by themselves.",
                action = {
                    Switch(
                        upnp.on, { if (it) ask = true else model.saveUpnp(false, upnp.networks, upnp.wans, "UPnP is off") },
                        Modifier.semantics { contentDescription = "UPnP" }, enabled = ready,
                    )
                },
            ) {
                if (!upnp.on) return@Section
                // Taking the last one away would leave UPnP on but doing nothing.
                Text("Networks that can use it", style = MaterialTheme.typography.titleSmall)
                Choices(lans, upnp.networks.toSet(), many = true) { new ->
                    if (ready && new.isNotEmpty()) model.saveUpnp(true, lans.map { it.first }.filter { it in new }, upnp.wans, "UPnP saved")
                }
                Text("Opens ports on", style = MaterialTheme.typography.titleSmall)
                Choices(wans, upnp.wans.toSet(), many = true) { new ->
                    if (ready && new.isNotEmpty()) model.saveUpnp(true, upnp.networks, wans.map { it.first }.filter { it in new }, "UPnP saved")
                }
            }
        }
        if (upnp.on) {
            item { GroupTitle("Open now (${upnp.opened.size})") }
            if (upnp.opened.isEmpty()) item { Section("Nothing open", note = "Ports appear here while an app is using them.") {} }
            itemsIndexed(upnp.opened) { i, p ->
                ListRow(p.name, "${p.protocol} ${p.external}  →  ${p.ip}:${p.internal}" + state.nameAt(p.ip)?.let { "\n$it" }.orEmpty(), groupShape(i, upnp.opened.size), R.drawable.ic_upnp, Modifier.padding(bottom = 2.dp))
            }
        }
    }
    if (ask && upnp != null) Confirm(
        "Turn on UPnP?", "Any device on the chosen networks can then open ports to the internet without asking you.", "Turn on",
    ) {
        ask = false
        val networks = upnp.networks.ifEmpty { lans.take(1).map { l -> l.first } }
        if (it) model.saveUpnp(true, networks, upnp.wans.ifEmpty { wans.map { w -> w.first } }, "UPnP is on")
    }
}
