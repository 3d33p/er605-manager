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
fun UsagePage(state: UiState, model: MainViewModel) {
    var ask by remember { mutableStateOf(false) }
    var byTotal by rememberSaveable { mutableStateOf(false) }
    val ready = !state.saving && state.canEdit
    val order = if (byTotal) compareByDescending<Usage> { it.total } else compareByDescending<Usage> { it.down + it.up }.thenByDescending { it.total }
    val list = state.usage.sortedWith(order.thenBy { ipNumber(it.ip) })
    PageList(state, model) {
        if (state.counting == null || state.limits == null) {
            item { Loading() }
            return@PageList
        }
        item {
            Section(
                "Monitor devices",
                note = when {
                    state.usageOn -> "The router counts what each device uses. Turn this off when you're done, because it keeps the router's processor busier."
                    state.usagePartly -> "Only partly set up, so the router misses most traffic. Turn this on to finish."
                    else -> "Off. Nothing is being counted."
                },
                action = {
                    Switch(
                        state.usageOn, { if (it) ask = true else model.setUsage(false) },
                        Modifier.semantics { contentDescription = "Monitor devices" }, enabled = ready,
                    )
                },
            ) {
                if (state.usagePartly) TextButton({ model.setUsage(false) }, enabled = ready) { Text("Clear it instead") }
                if (state.usageOn) {
                    Detail("Download now", rate(list.sumOf { it.down }))
                    Detail("Upload now", rate(list.sumOf { it.up }))
                    Detail("Data used", dataSize(list.sumOf { it.total }))
                }
            }
        }
        if (!state.usageOn) return@PageList
        if (list.isEmpty()) {
            item { Empty(R.drawable.ic_usage, "Nothing yet", "Devices appear here as soon as they use the network.") }
            return@PageList
        }
        item {
            Box(Modifier.padding(top = 12.dp, bottom = 8.dp)) {
                Choices(listOf("speed" to "Fastest now", "total" to "Most data"), setOf(if (byTotal) "total" else "speed")) { byTotal = it.first() == "total" }
            }
        }
        itemsIndexed(list, key = { _, u -> u.ip }) { i, u ->
            val reserved = state.reservations.find { it.ip == u.ip }
            val mac = reserved?.mac ?: state.devices.orEmpty().find { it.ip == u.ip }?.mac
            val name = state.nameAt(u.ip)
            ListRow(
                name ?: u.ip, "↓ ${rate(u.down)}   ↑ ${rate(u.up)}" + if (name != null) "\n${u.ip}" else "", groupShape(i, list.size),
                state.iconOf(mac) ?: R.drawable.ic_devices, Modifier.padding(bottom = 2.dp), highlighted = reserved != null,
            ) { Text(dataSize(u.total), style = MaterialTheme.typography.titleMedium) }
        }
    }
    if (ask) Confirm(
        "Turn on monitoring?",
        "The router normally sends traffic down a shortcut that skips its counters. To count everything, the app gives each network a limit of 999 Mbps, " +
            "which makes the processor handle it all. Very fast connections may slow down.\n\n" +
            "It stays on after you close the app. Turning it off removes the limits again.",
        "Turn on",
    ) {
        ask = false
        if (it) model.setUsage(true)
    }
}
