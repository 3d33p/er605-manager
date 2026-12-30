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

private val WEEK = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

@Composable
fun RestartsPage(state: UiState, model: MainViewModel, adding: Boolean, onAddClosed: () -> Unit) {
    var editing by remember { mutableStateOf<Restart?>(null) }
    val list = state.restarts
    PageList(state, model, bottomSpace = true) {
        if (list == null) item { Loading() }
        else if (list.isEmpty()) item {
            Empty(R.drawable.ic_schedule, "No scheduled restarts", "Add one to restart the router by itself, such as every Sunday night.")
        } else itemsIndexed(list) { i, r ->
            ListRow(
                r.words(), if (r.enabled && r.next.isNotEmpty()) "Next on ${r.next}" else if (r.enabled) "On" else "Off", groupShape(i, list.size), R.drawable.ic_schedule,
                Modifier.padding(bottom = 2.dp), highlighted = r.enabled, onClick = { editing = r },
            ) { Switch(r.enabled, { model.toggleRestart(r, it) }, Modifier.semantics { contentDescription = r.words() }, enabled = !state.saving && state.canEdit) }
        }
    }
    if (adding) RestartSheet(null, state, model, onAddClosed)
    editing?.let { RestartSheet(it, state, model) { editing = null } }
}

private fun Restart.words(): String {
    val time = "%02d:%02d".format(hour, minute)
    return when (every) {
        Every.Day -> "Every day at $time"
        Every.Week -> "Every ${WEEK.getOrElse(day) { "week" }} at $time"
        Every.Month -> "Day ${day + 1} of the month at $time"
    }
}

@Composable
private fun RestartSheet(old: Restart?, state: UiState, model: MainViewModel, onClose: () -> Unit) {
    var every by remember { mutableStateOf(old?.every ?: Every.Week) }
    var weekday by remember { mutableIntStateOf(old?.day?.takeIf { old.every == Every.Week } ?: 0) }
    var date by remember { mutableStateOf(((old?.day?.takeIf { old.every == Every.Month } ?: 0) + 1).toString()) }
    val time = rememberTimePickerState(old?.hour ?: 4, old?.minute ?: 0, is24Hour = true)
    val dateError = if (date.toIntOrNull()?.let { it in 1..31 } == true) null else "Enter 1 to 31"
    EditSheet(
        if (old == null) "New schedule" else "Edit schedule", "Everyone loses the internet for about two minutes each time.",
        state.saving, canSave = state.canEdit && (every != Every.Month || dateError == null),
        onSave = {
            val day = when (every) { Every.Day -> 0; Every.Week -> weekday; Every.Month -> date.toInt() - 1 }
            model.saveRestart(old, every, day, time.hour, time.minute, onClose)
        },
        onClose = onClose, deleteLabel = if (old != null) "Delete" else null, onDelete = { old?.let { model.deleteRestart(it, onClose) } },
    ) {
        Choices(listOf(Every.Day.name to "Every day", Every.Week.name to "Every week", Every.Month.name to "Every month"), setOf(every.name)) {
            every = Every.valueOf(it.first())
        }
        if (every == Every.Week) Choices(WEEK.mapIndexed { i, name -> "$i" to name }, setOf("$weekday")) { weekday = it.first().toInt() }
        if (every == Every.Month) Field(
            "Day of the month", date, { date = it }, keyboard = KeyboardType.Number, error = dateError,
            hint = if ((date.toIntOrNull() ?: 0) > 28) "Some months don't have this day" else null,
        )
        TimeInput(time, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp))
        Text(
            "In 24-hour time, by the router's own clock.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
