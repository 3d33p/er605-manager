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
fun AppIcon(@DrawableRes id: Int, description: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), description, modifier, tint)
}

/** A titled group. */
@Composable
fun Section(
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    if (!note.isNullOrEmpty()) Text(
                        note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                action()
            }
            content()
        }
    }
}

@Composable
fun Detail(label: String, value: String) {
    if (value.isEmpty()) return
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

@Composable
fun Pill(text: String, good: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier, CircleShape,
        color = if (good) colors.primaryContainer else colors.surfaceContainerHighest,
        contentColor = if (good) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** Rows that belong together share one rounded outline with small gaps between them. */
fun groupShape(index: Int, count: Int): Shape {
    val top = if (index == 0) 24.dp else 6.dp
    val bottom = if (index == count - 1) 24.dp else 6.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

@Composable
fun ListRow(
    title: String,
    detail: String,
    shape: Shape,
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape, colors.surfaceContainerLow) {
        Row(
            Modifier
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .heightIn(min = 72.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                Modifier.size(40.dp), CircleShape,
                color = if (highlighted) colors.primaryContainer else colors.surfaceContainerHighest,
                contentColor = if (highlighted) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ) { Box(contentAlignment = Alignment.Center) { AppIcon(icon, modifier = Modifier.size(22.dp)) } }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            trailing()
        }
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    error: String? = null,
    hint: String? = null,
    enabled: Boolean = true,
    secret: Boolean = false,
) {
    var hidden by rememberSaveable { mutableStateOf(true) }
    TextField(
        value = value, onValueChange = onChange, enabled = enabled,
        label = { Text(label, maxLines = 1) },
        isError = error != null,
        supportingText = (error ?: hint)?.let { { Text(it) } },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
        ),
        visualTransformation = if (secret && hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (!secret) null else ({
            IconButton({ hidden = !hidden }) {
                AppIcon(if (hidden) R.drawable.ic_show else R.drawable.ic_hide, if (hidden) "Show password" else "Hide password")
            }
        }),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboard,
            autoCorrectEnabled = false, imeAction = ImeAction.Next,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
            .clickable(enabled, role = Role.Switch) { onChange(!checked) }
            .semantics { toggleableState = androidx.compose.ui.state.ToggleableState(checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, null, enabled = enabled)
    }
}

/** Single choice from a few options, or several when [many]. */
@Composable
fun Choices(options: List<Pair<String, String>>, selected: Set<String>, many: Boolean = false, onChange: (Set<String>) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (key, label) ->
            val on = key in selected
            FilterChip(
                on,
                onClick = { onChange(if (!many) setOf(key) else if (on) selected - key else selected + key) },
                label = { Text(label) },
                leadingIcon = if (on) ({ AppIcon(R.drawable.ic_check, modifier = Modifier.size(18.dp)) }) else null,
            )
        }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, danger: Boolean = false, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                { onAnswer(true) },
                colors = if (danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.textButtonColors(),
            ) { Text(action) }
        },
        dismissButton = { TextButton({ onAnswer(false) }) { Text("Cancel") } },
    )
}

/** A bottom sheet with a form, a save button and an optional delete button. */
@Composable
fun EditSheet(
    title: String, note: String?, saving: Boolean, canSave: Boolean, onSave: () -> Unit, onClose: () -> Unit,
    deleteLabel: String? = null, onDelete: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
            if (!BuildConfig.EDITING) {
                Text("This version is view-only. Saving comes in the next one.", color = MaterialTheme.colorScheme.primary)
                return@Column
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (deleteLabel != null) OutlinedButton(
                    onDelete, Modifier.heightIn(min = 56.dp), enabled = !saving,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(deleteLabel) }
                Button(onSave, Modifier.weight(1f).heightIn(min = 56.dp), enabled = canSave && !saving) {
                    if (saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp) else Text("Save")
                }
            }
        }
    }
}

@Composable
fun Empty(@DrawableRes icon: Int, title: String, text: String) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIcon(icon, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun Loading() = Box(Modifier.fillMaxWidth().padding(64.dp), Alignment.Center) { LoadingIndicator(Modifier.size(56.dp)) }

@Composable
fun GroupTitle(text: String) = Text(
    text, Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

/** The scrolling body shared by every page. */
@Composable
fun PageList(state: UiState, model: MainViewModel, bottomSpace: Boolean = false, content: LazyListScope.() -> Unit) {
    PullToRefresh(state.refreshing, { model.refresh() }) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, if (bottomSpace) 104.dp else 24.dp),
            content = content,
        )
    }
}

@Composable
private fun PullToRefresh(refreshing: Boolean, onRefresh: () -> Unit, content: @Composable BoxScope.() -> Unit) =
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(refreshing, onRefresh, Modifier.fillMaxSize(), content = content)
