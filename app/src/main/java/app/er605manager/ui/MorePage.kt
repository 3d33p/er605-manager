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
    var askSignOut by remember { mutableStateOf(false) }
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
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { rows.forEachIndexed { i, row -> row(groupShape(i, rows.size)) } }
        GroupTitle("Network tools")
        ListRow("Port forwarding", "Reach a device at home from the internet", groupShape(0, 1), R.drawable.ic_ports, onClick = { open(Page.Ports) }) { Arrow() }
        GroupTitle("App")
        Section("Theme") {
            Choices(
                listOf(Theme.System.name to "Same as phone", Theme.Light.name to "Light", Theme.Dark.name to "Dark"),
                setOf(state.theme.name),
            ) { model.setTheme(Theme.valueOf(it.first())) }
        }
        Section("Account", Modifier.padding(top = 12.dp)) {
            Detail("Signed in to", model.saved.host)
            Detail("App version", BuildConfig.VERSION_NAME)
            OutlinedButton({ askSignOut = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                AppIcon(R.drawable.ic_signout)
                Spacer(Modifier.width(8.dp))
                Text("Sign out")
            }
        }
    }
    if (askReboot) Confirm(
        "Restart the router?", "Everyone loses internet and network access for about two minutes.", "Restart", danger = true,
    ) {
        askReboot = false
        if (it) model.reboot()
    }
    if (askSignOut) Confirm("Sign out?", "The app forgets your password. You can sign in again any time.", "Sign out") {
        askSignOut = false
        if (it) model.signOut()
    }
}

@Composable
private fun Arrow() = AppIcon(R.drawable.ic_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
