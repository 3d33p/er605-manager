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
fun MorePage(state: UiState, model: MainViewModel, open: (Page) -> Unit) {
    var askReboot by remember { mutableStateOf(false) }
    val firmware = Firmware.installed(state.about?.firmware.orEmpty())?.version.orEmpty()
    val newer = (state.update as? UpdateCheck.Available)?.release?.firmware?.version
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 24.dp)) {
        GroupTitle("Router")
        val rows = listOf<@Composable (Shape) -> Unit>(
            {
                ListRow("Firmware update", if (newer != null) "$newer is available" else "Version $firmware", it, R.drawable.ic_download, highlighted = newer != null, onClick = { open(Page.Firmware) }) { Arrow() }
            },
            { ListRow("Backup", "Save the router's settings to a file", it, R.drawable.ic_save, onClick = { open(Page.Backup) }) { Arrow() } },
            { ListRow("Restart router", "Up for ${duration(state.home?.uptime ?: 0)}", it, R.drawable.ic_restart, onClick = { if (state.canEdit) askReboot = true }) },
            { ListRow("Scheduled restarts", "Restart by itself at a set time", it, R.drawable.ic_schedule, onClick = { open(Page.Restarts) }) { Arrow() } },
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { rows.forEachIndexed { i, row -> row(groupShape(i, rows.size)) } }
        GroupTitle("Network tools")
        val tools = listOf<@Composable (Shape) -> Unit>(
            { ListRow("Blocked devices", "See and unblock them", it, R.drawable.ic_block, onClick = { open(Page.Blocked) }) { Arrow() } },
            { ListRow("Firewall", "Who can reach what", it, R.drawable.ic_firewall, onClick = { open(Page.Firewall) }) { Arrow() } },
            { ListRow("Data usage", "See which device is using your internet", it, R.drawable.ic_usage, onClick = { open(Page.Usage) }) { Arrow() } },
            { ListRow("Speed limits", "Cap a network or a device", it, R.drawable.ic_speed, onClick = { open(Page.Limits) }) { Arrow() } },
            { ListRow("Load balancing and failover", "Use your connections together, or keep one in reserve", it, R.drawable.ic_balance, onClick = { open(Page.Balance) }) { Arrow() } },
            { ListRow("UPnP", "Let apps and consoles open ports", it, R.drawable.ic_upnp, onClick = { open(Page.Upnp) }) { Arrow() } },
            { ListRow("Port forwarding", "Reach a device at home from the internet", it, R.drawable.ic_ports, onClick = { open(Page.Ports) }) { Arrow() } },
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { tools.forEachIndexed { i, row -> row(groupShape(i, tools.size)) } }
    }
    if (askReboot) Confirm(
        "Restart the router?", "Everyone loses internet and network access for about two minutes.", "Restart", danger = true,
    ) {
        askReboot = false
        if (it) model.reboot()
    }
}

@Composable
private fun Arrow() = AppIcon(R.drawable.ic_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
