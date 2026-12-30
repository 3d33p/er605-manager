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
fun HomePage(state: UiState, model: MainViewModel) {
    var askReboot by remember { mutableStateOf(false) }
    val home = state.home
    PageList(state, model) {
        if (home == null) {
            item { Loading() }
            return@PageList
        }
        item { StatusCard(home) }
        item { Spacer(Modifier.height(12.dp)) }
        item {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Gauge("CPU", home.cpu, Modifier.weight(1f).fillMaxHeight())
                Gauge("Memory", home.memory, Modifier.weight(1f).fillMaxHeight())
            }
        }
        if (home.cpuHistory.size > 1) item {
            Section("CPU load", Modifier.padding(top = 12.dp), note = "Recent history, average of all cores") { LoadChart(home.cpuHistory) }
        }
        item { GroupTitle("Internet connections") }
        itemsIndexed(home.wans) { i, wan ->
            ListRow(
                wan.label,
                listOf(wan.type, wan.ip).filter { it.isNotEmpty() }.joinToString("  ·  "),
                groupShape(i, home.wans.size),
                if (wan.online) R.drawable.ic_online else R.drawable.ic_offline,
                Modifier.padding(bottom = 2.dp), highlighted = wan.online,
            ) { Pill(if (wan.online) "Online" else if (wan.linked) "No internet" else "Down", wan.online) }
        }
        if (home.ports.isNotEmpty()) item {
            Section("Ethernet ports", Modifier.padding(top = 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { home.ports.forEach { Socket(it, Modifier.weight(1f)) } }
            }
        }
        item {
            Section("Router", Modifier.padding(top = 12.dp)) {
                Detail("Model", state.about?.hardware.orEmpty())
                Detail("Firmware", state.about?.firmware.orEmpty())
                Detail("Uptime", duration(home.uptime))
                state.about?.let { UpdatePanel(it, state.update, model::checkForUpdate) }
                FilledTonalButton({ askReboot = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = state.phase == Phase.Ready) {
                    AppIcon(R.drawable.ic_restart)
                    Spacer(Modifier.width(8.dp))
                    Text("Restart router")
                }
            }
        }
    }
    if (askReboot) Confirm(
        "Restart the router?", "Everyone loses internet and network access for about two minutes.", "Restart", danger = true,
    ) {
        askReboot = false
        if (it) model.reboot()
    }
}

@Composable
private fun StatusCard(home: Home) {
    val colors = MaterialTheme.colorScheme
    val active = home.wans.filter { it.online }
    val down = home.wans.filterNot { it.online }
    Surface(
        Modifier.fillMaxWidth(), RoundedCornerShape(32.dp),
        color = if (home.online) colors.primaryContainer else colors.errorContainer,
    ) {
        Row(Modifier.padding(24.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            Surface(
                Modifier.size(64.dp), RoundedCornerShape(22.dp),
                color = if (home.online) colors.primary else colors.error,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AppIcon(if (home.online) R.drawable.ic_online else R.drawable.ic_offline, modifier = Modifier.size(34.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(if (home.online) "Internet is on" else "No internet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        active.isEmpty() -> "All connections are down"
                        down.isEmpty() -> "All connections are up"
                        else -> "${active.joinToString { it.label }} is up, ${down.joinToString { it.label }} is down"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Composable
private fun Gauge(label: String, percent: Int, modifier: Modifier) {
    val progress by animateFloatAsState(percent / 100f, label = label)
    Surface(modifier.clearAndSetSemantics { contentDescription = "$label $percent percent" }, RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    { progress }, Modifier.size(96.dp), strokeWidth = 10.dp, strokeCap = StrokeCap.Round,
                    color = if (percent >= 90) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text("$percent%", style = MaterialTheme.typography.titleLarge)
            }
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun LoadChart(values: List<Int>) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = "CPU load, highest ${values.max()} percent" },
    ) {
        for (i in 0..2) drawLine(grid, Offset(0f, size.height * i / 2), Offset(size.width, size.height * i / 2), 1.dp.toPx())
        val step = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val y = size.height * (1 - v / 100f)
            if (i == 0) path.moveTo(0f, y) else path.lineTo(i * step, y)
        }
        val area = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(line.copy(alpha = 0.35f), line.copy(alpha = 0.02f))))
        drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text("Peak ${values.max()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Now ${values.last()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Socket(port: EthernetPort, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val speed = when (port.speed) {
        null -> "Empty"
        "1000M" -> "1 Gb/s"
        else -> port.speed.replace("M", " Mb/s")
    }
    Surface(
        modifier.clearAndSetSemantics { contentDescription = "Port ${port.number}, $speed" }, RoundedCornerShape(16.dp),
        color = if (port.speed != null) colors.primaryContainer else colors.surfaceContainerHighest,
        contentColor = if (port.speed != null) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Column(Modifier.padding(vertical = 12.dp, horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(port.number, style = MaterialTheme.typography.titleMedium)
            Text(speed, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

@Composable
private fun UpdatePanel(about: About, update: UpdateCheck?, onCheck: () -> Unit) {
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    val page = Firmware.page(about.hardware) ?: return
    val colors = MaterialTheme.colorScheme
    if (update is UpdateCheck.Available) {
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp), colors.primaryContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Firmware ${update.firmware.version} is available", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Download it, unzip it, then upload the .bin file on the router's web page under System Tools, Firmware. " +
                        "Back up the router first, and don't turn it off while it updates.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button({ browser.openUri(page) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Release notes and download") }
            }
        }
        return
    }
    val message = when (update) {
        UpdateCheck.UpToDate -> "You have the newest firmware."
        UpdateCheck.Failed -> "Couldn't find the newest version. Check your internet connection, or look on TP-Link's page."
        else -> null
    }
    if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    if (update == UpdateCheck.Failed) TextButton({ browser.openUri(page) }) { Text("Open TP-Link's page") }
    OutlinedButton(onCheck, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = update != UpdateCheck.Checking) {
        Text(if (update == UpdateCheck.Checking) "Checking" else "Check for firmware update")
    }
}
