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
fun PortsPage(state: UiState, model: MainViewModel, adding: Boolean, onAddClosed: () -> Unit) {
    var editing by remember { mutableStateOf<Forward?>(null) }
    val rules = state.forwards
    PageList(state, model, bottomSpace = true) {
        if (rules == null) item { Loading() }
        else if (rules.isEmpty()) item {
            Empty(R.drawable.ic_ports, "No port forwards", if (BuildConfig.EDITING) "Add a rule to reach a device at home from the internet, such as a game server." else "Rules you set on the router's web page appear here. Adding them here comes in the next version.")
        } else itemsIndexed(rules) { i, r ->
            ListRow(
                r.name, "${if (r.protocol == "ALL") "TCP+UDP" else r.protocol} ${r.external}  →  ${r.ip}:${r.internal}", groupShape(i, rules.size), R.drawable.ic_ports,
                Modifier.padding(bottom = 2.dp), highlighted = r.enabled, onClick = { editing = r },
            ) {
                Switch(r.enabled, { model.toggleForward(r, it) }, Modifier.semantics { contentDescription = r.name }, enabled = !state.saving && state.canEdit)
            }
        }
    }
    if (adding) RuleSheet(null, state, model, onAddClosed)
    editing?.let { RuleSheet(it, state, model) { editing = null } }
}

@Composable
private fun RuleSheet(old: Forward?, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    val wans = state.home?.wans.orEmpty()
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var external by remember { mutableStateOf(old?.external.orEmpty()) }
    var internal by remember { mutableStateOf(old?.internal.orEmpty()) }
    var ip by remember { mutableStateOf(old?.ip.orEmpty()) }
    var protocol by remember { mutableStateOf(old?.protocol ?: "ALL") }
    var chosen by remember { mutableStateOf(old?.wans?.toSet() ?: wans.map { it.id }.toSet()) }
    var askDelete by remember { mutableStateOf(false) }
    val target = internal.ifEmpty { external }
    val errors = listOf(
        Check.name(name) ?: if (state.forwards.orEmpty().any { it.name == name && it.index != old?.index }) "Another rule has this name" else null,
        Check.ports(external), Check.portPair(external, target), Check.ip(ip),
    )
    fun shown(value: String, error: String?) = error.takeIf { value.isNotEmpty() }
    EditSheet(
        if (old == null) "New rule" else "Edit rule", "Anyone on the internet can reach the port you open.",
        state.saving, canSave = errors.all { it == null } && chosen.isNotEmpty() && state.canEdit,
        onSave = {
            val order = wans.map { it.id }.filter { it in chosen } + chosen.filter { c -> wans.none { it.id == c } }
            model.saveForward(old, Change.forward(old, name, external, target, ip, protocol, order, old?.enabled ?: true), onClose)
        },
        onClose = onClose, deleteLabel = if (old != null) "Delete" else null, onDelete = { askDelete = true },
    ) {
        Field("Name", name, { name = it }, error = shown(name, errors[0]), hint = "Letters, digits, - and _")
        Field("Send to device", ip, { ip = it }, keyboard = KeyboardType.Decimal, error = shown(ip, errors[3]), hint = "The device's local address")
        val picks = state.reservations.filter { it.note.isNotEmpty() }
        if (picks.isNotEmpty()) Choices(picks.map { it.ip to it.note }, setOf(ip)) { ip = it.first() }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Outside port", external, { external = it }, Modifier.weight(1f), KeyboardType.Ascii, shown(external, errors[1]))
            Field("Device port", internal, { internal = it }, Modifier.weight(1f), KeyboardType.Ascii, shown(internal, errors[2]), hint = "Same if empty")
        }
        Choices(listOf("ALL" to "TCP and UDP", "TCP" to "TCP", "UDP" to "UDP"), setOf(protocol)) { protocol = it.first() }
        Text("Open on", style = MaterialTheme.typography.titleSmall)
        Choices(wans.map { it.id to it.label }, chosen, many = true) { chosen = it }
    }
    if (askDelete && old != null) Confirm("Delete ${old.name}?", "Connections through this port stop working.", "Delete", danger = true) {
        askDelete = false
        if (it) model.deleteForward(old, onClose)
    }
}
