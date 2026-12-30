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
fun BalancePage(state: UiState, model: MainViewModel) {
    var editing by remember { mutableStateOf<Backup?>(null) }
    var adding by remember { mutableStateOf(false) }
    val balance = state.namedBalance
    val ready = !state.saving && state.canEdit
    PageList(state, model) {
        if (balance == null) {
            item { Loading() }
            return@PageList
        }
        item { Sharing(balance, ready, model) }
        item { GroupTitle("Failover") }
        if (balance.backups.isEmpty()) item {
            Section("No failover", note = "Keep one connection in reserve and switch to it when the main one goes down.") {}
        }
        itemsIndexed(balance.backups) { i, b ->
            ListRow(
                "${b.primaryLabel}  →  ${b.backupLabel}", b.meaning(), groupShape(i, balance.backups.size), R.drawable.ic_balance,
                Modifier.padding(bottom = 2.dp), highlighted = b.enabled, onClick = { editing = b },
            ) { Switch(b.enabled, { model.toggleFailover(b, it) }, Modifier.semantics { contentDescription = "Failover to ${b.backupLabel}" }, enabled = ready) }
        }
        if (balance.free(null).size > 1) item {
            FilledTonalButton({ adding = true }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp), enabled = ready) { Text("Add failover") }
        }
    }
    if (adding && balance != null) FailoverSheet(null, balance, state, model) { adding = false }
    if (balance != null) editing?.let { FailoverSheet(it, balance, state, model) { editing = null } }
}

private fun Backup.meaning() = when (mode) {
    "timer" -> "On a schedule set on the router's web page"
    "fault_one" -> if (primary.size > 1) "When any of them goes down" else "When $primaryLabel goes down"
    else -> if (primary.size > 1) "When all of them go down" else "When $primaryLabel goes down"
}

/** The router lets each connection be in one failover rule. */
private fun Balance.free(editing: Backup?): List<Pair<String, String>> {
    val used = backups.filter { it.index != editing?.index }.flatMap { it.primary + it.backup }
    return lines.filter { it.first !in used }
}

@Composable
private fun Sharing(balance: Balance, ready: Boolean, model: MainViewModel) {
    val saved = balance.shares.map { it.weight }
    var weights by remember(saved) { mutableStateOf(saved) }
    val total = weights.sumOf { it.toLongOrNull() ?: 0 }
    val valid = weights.all { Check.share(it) == null } && total > 0
    Section(
        "Load balancing", note = if (balance.on) "Traffic is spread over your connections." else "Off",
        action = {
            Switch(
                balance.on, { model.saveBalance(it, balance.steady, saved, "Load balancing is ${if (it) "on" else "off"}") },
                Modifier.semantics { contentDescription = "Load balancing" }, enabled = ready,
            )
        },
    ) {
        if (!balance.on) return@Section
        balance.shares.forEachIndexed { i, share ->
            val part = weights[i].toLongOrNull()
            Field(
                share.name, weights[i], { new -> weights = weights.mapIndexed { n, w -> if (n == i) new else w } }, keyboard = KeyboardType.Number,
                error = Check.share(weights[i]), hint = if (part != null && total > 0) "About ${(part * 100 + total / 2) / total}% of new connections" else null,
            )
        }
        if (weights != saved) Button(
            { model.saveBalance(true, balance.steady, weights, "Shares saved") }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = valid && ready,
        ) { Text("Save shares") }
        SwitchRow("Keep each device on one connection per site", balance.steady, ready) {
            model.saveBalance(true, it, saved, if (it) "Sites stay on one connection" else "Sites can use any connection")
        }
        Text(
            "The router calls this Application Optimized Routing. Banking and other sites can sign you out without it.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FailoverSheet(old: Backup?, balance: Balance, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val lines = balance.free(old)
    var primary by remember { mutableStateOf(old?.primary?.toSet() ?: setOf(lines.first().first)) }
    var backup by remember { mutableStateOf(old?.backup ?: lines.last().first) }
    var any by remember { mutableStateOf(old?.mode == "fault_one") }
    // Schedules use time ranges that only the web page can edit.
    val timed = old?.mode == "timer"
    EditSheet(
        if (old == null) "New failover" else "Edit failover", if (timed) "This one runs on a schedule, so edit it on the router's web page." else null,
        state.saving, canSave = primary.isNotEmpty() && backup !in primary && state.canEdit, saveLabel = if (timed) null else "Save",
        onSave = { model.saveFailover(old, lines.map { it.first }.filter { it in primary }, backup, any, onClose) }, onClose = onClose,
        deleteLabel = if (old != null) "Delete" else null, onDelete = { old?.let { model.deleteFailover(it, onClose) } },
    ) {
        if (timed) return@EditSheet
        Text("Main connection", style = MaterialTheme.typography.titleSmall)
        Choices(lines, primary, many = true) { primary = it }
        Text("Backup", style = MaterialTheme.typography.titleSmall)
        Choices(lines, setOf(backup)) { backup = it.first() }
        if (backup in primary) Text("Pick a different connection as the backup.", color = MaterialTheme.colorScheme.error)
        if (primary.size > 1) Choices(listOf("all" to "When all go down", "any" to "When any goes down"), setOf(if (any) "any" else "all")) { any = it.first() == "any" }
    }
}
