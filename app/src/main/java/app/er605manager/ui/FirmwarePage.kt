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
fun FirmwarePage(state: UiState, model: MainViewModel, onBackup: () -> Unit) {
    var askInstall by remember { mutableStateOf(false) }
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    val about = state.about ?: return
    val hardware = Hardware.of(about.hardware)
    val update = state.update
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("Installed") {
            Detail("Hardware", about.hardware)
            Detail("Firmware", about.firmware)
            if (hardware == null) {
                Note("The app doesn't recognise this hardware version, so it can't look for updates.")
                return@Section
            }
            Text("TP-Link site", style = MaterialTheme.typography.titleSmall)
            if (state.download !is Download.Running && update != UpdateCheck.Checking) {
                Choices(Site.entries.map { it.name to it.label }, setOf(state.site.name)) { model.chooseSite(Site.valueOf(it.first())) }
            } else Note(state.site.label)
            Note("Use the one for your country. TP-Link can offer different versions in each.")
            when (update) {
                UpdateCheck.UpToDate -> Note("You have the newest firmware on this site.")
                UpdateCheck.Failed -> Note("Couldn't find the newest version. Check your internet connection, or look on TP-Link's page.")
                else -> Unit
            }
            OutlinedButton(
                { model.checkForUpdate() }, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = update != UpdateCheck.Checking && state.download !is Download.Running,
            ) { Text(if (update == UpdateCheck.Checking) "Checking" else "Check for firmware update") }
            TextButton({ browser.openUri(hardware.page(state.site)) }, Modifier.fillMaxWidth()) { Text("Open TP-Link's page") }
        }
        if (update is UpdateCheck.Available) Section(
            "Firmware ${update.release.firmware.version}",
            note = "Build ${update.release.firmware.build}" + if (update.release.region.isEmpty()) "" else "  ·  Region ${update.release.region}",
        ) {
            if (update.release.minimum.isNotEmpty()) Note(update.release.minimum)
            when (val download = state.download) {
                null, is Download.Failed -> {
                    if (download is Download.Failed) Text(download.reason, color = MaterialTheme.colorScheme.error)
                    if (update.release.url == null) Note(
                        "The app couldn't match a download to your exact hardware, so it won't fetch one. Use TP-Link's page instead.",
                    ) else {
                        Note("The app downloads this from TP-Link's page for ${about.hardware} and checks the file. Nothing is installed yet.")
                        Button(model::downloadUpdate, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text(if (download == null) "Download and check" else "Try again")
                        }
                    }
                }
                is Download.Running -> {
                    Text("Downloading", style = MaterialTheme.typography.bodyLarge)
                    LinearProgressIndicator({ download.progress }, Modifier.fillMaxWidth())
                }
                is Download.Checked -> {
                    Passed("From TP-Link's page for ${about.hardware}")
                    Passed("Arrived complete and undamaged")
                    Passed("Labelled ${hardware?.model} v${hardware?.version?.substringBefore('.')}, ${download.release.region}, ${download.release.firmware.version}")
                    Note("The router checks the file again before it installs it.")
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    if (state.backedUp) Passed("Settings backed up") else {
                        Note("Save a backup before you install, in case something goes wrong.")
                        FilledTonalButton(onBackup, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Back up first") }
                    }
                    Button(
                        { askInstall = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = state.canEdit && state.backedUp && !state.saving,
                    ) { Text("Install") }
                }
            }
        }
        if (update is UpdateCheck.Available && update.release.notes.isNotEmpty()) Section("What's new", note = "TP-Link's release notes for ${update.release.firmware.version}") {
            update.release.notes.forEach { (heading, items) ->
                Text(heading, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                items.forEach { item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("•", style = MaterialTheme.typography.bodyMedium)
                        Text(item, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    val ready = state.download as? Download.Checked
    if (askInstall && ready != null) Confirm(
        "Install ${ready.release.firmware.version}?",
        "The internet goes down for about four minutes. Your settings are kept. Don't unplug the router while it updates, because that can break it. " +
            "Do this at home on Wi-Fi, not over the VPN.",
        "Install", danger = true,
    ) {
        askInstall = false
        if (it) model.installUpdate()
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Passed(text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    AppIcon(R.drawable.ic_check, tint = MaterialTheme.colorScheme.primary)
    Text(text, style = MaterialTheme.typography.bodyLarge)
}
