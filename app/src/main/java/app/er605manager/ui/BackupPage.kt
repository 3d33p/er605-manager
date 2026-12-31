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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

@Composable
fun BackupPage(state: UiState, model: MainViewModel) {
    var password by remember { mutableStateOf("") }
    val fits = model.ownPasswordFits()
    val same = state.backupSame && fits
    val error = if (same) null else Check.backupPassword(password)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 24.dp)) {
        Section("Back up settings", note = "Saves everything set on the router to one file.") {
            SwitchRow("Use my router password", same, fits) { model.setBackupSame(it) }
            if (!fits) Text(
                "Your router password can't be used, because backups need 10 to 64 characters with at least one symbol.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (same) Text(
                "To restore this file, you need the password the router has today, even if you change it later.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            ) else Field(
                "Password (optional)", password, { password = it }, secret = true, error = error,
                hint = "The file holds your VPN keys and internet login, so a password is a good idea. You need it to restore.",
            )
            Button(
                { model.backUp(if (same) null else password) }, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                enabled = error == null && state.canEdit && !state.saving,
            ) { if (state.saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp) else Text("Back up") }
            Text(
                "To restore, use the router's web page: System Tools, Firmware, Backup & Restore.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks where to save a backup once the router has sent it. Stays active on every page. */
@Composable
fun BackupSaver(state: UiState, model: MainViewModel) {
    val files = androidx.compose.ui.platform.LocalContext.current.applicationContext.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        model.saveBackup(uri?.let { place -> { bytes -> files.openOutputStream(place, "wt")!!.use { it.write(bytes) } } })
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.backup != null) {
        if (state.backup == null) asked = false
        else if (!asked && model.askWhereToSave) {
            asked = true
            val version = Firmware.installed(state.about?.firmware.orEmpty())?.version.orEmpty()
            picker.launch("ER605-$version-backup-${java.time.LocalDate.now()}.bin")
        }
    }
}
