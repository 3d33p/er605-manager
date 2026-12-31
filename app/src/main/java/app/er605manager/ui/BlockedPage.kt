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

/** Blocked devices drop off the router's own client list once their lease ends, so this shows them all. */
@Composable
fun BlockedPage(state: UiState, model: MainViewModel) {
    var editing by remember { mutableStateOf<Device?>(null) }
    val blocking = state.blocking
    val devices = state.named
    val blocked = devices.orEmpty().filter { it.listed != null }
    PageList(state, model) {
        if (devices == null) {
            item { Loading() }
            return@PageList
        }
        if (blocked.isEmpty() || blocking == null) {
            item { Empty(R.drawable.ic_block, "No blocked devices", "To block one, open it on the Devices page. It stays listed here until you unblock it.") }
            return@PageList
        }
        if (!blocking.on || blocking.allowList) item {
            Section(
                "These devices aren't blocked right now", Modifier.padding(bottom = 12.dp),
                note = if (blocking.allowList) "The router uses an allow list instead, so this list has no effect."
                else "MAC filtering is off on the router. Blocking any device turns it on for all of these.",
            ) {}
        }
        itemsIndexed(blocked, key = { _, d -> d.mac }) { i, d ->
            ListRow(
                d.name, listOf(d.mac.replace('-', ':'), d.ip).filter { it.isNotEmpty() }.joinToString("\n"), groupShape(i, blocked.size),
                state.iconOf(d.mac) ?: R.drawable.ic_block, Modifier.padding(bottom = 2.dp), onClick = { editing = d },
            ) {
                TextButton({ model.unblock(d.listed!!, d.name) {} }, enabled = state.canEdit && !state.saving) {
                    Text(if (blocking.on && !blocking.allowList) "Unblock" else "Remove")
                }
            }
        }
    }
    editing?.let { DeviceSheet(it, state, model) { editing = null } }
}
