package app.er605manager.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import app.er605manager.*
import app.er605manager.R

/** Covers the whole app, and nothing connects to the router until it's gone. */
@Composable
fun LockScreen(model: MainViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var prompt by remember { mutableStateOf<android.os.CancellationSignal?>(null) }
    var secure by remember { mutableStateOf(true) }
    fun ask() {
        secure = AppLock.available(context)
        prompt?.cancel()
        prompt = if (secure) AppLock.ask(context, "Unlock ER605 Manager", model::unlock) else null
    }
    LaunchedEffect(Unit) { lifecycle.withResumed { ask() } }
    DisposableEffect(Unit) { onDispose { prompt?.cancel() } }
    Column(
        Modifier.fillMaxSize().padding(40.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        AppIcon(R.drawable.ic_dev_lock, modifier = Modifier.size(56.dp))
        Text("ER605 Manager is locked", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (!secure) Text("This phone has no screen lock any more. Set one up in the phone's settings to open the app.", textAlign = TextAlign.Center)
        Button({ ask() }, Modifier.heightIn(min = 52.dp)) { Text("Unlock") }
    }
}

@Composable
fun LockSetting(state: UiState, model: MainViewModel) {
    val context = LocalContext.current
    Section(
        "App lock", Modifier.padding(top = 12.dp),
        note = "Asks for your fingerprint, face or screen lock when you open the app, or come back after a minute away.",
        action = {
            Switch(
                state.lockOn, { on ->
                    // Turning it off needs the owner just as much as turning it on.
                    if (AppLock.available(context)) AppLock.ask(context, if (on) "Turn on app lock" else "Turn off app lock") { model.setLock(on) }
                    else model.say("Set up a screen lock on this phone first")
                },
                Modifier.semantics { contentDescription = "App lock" },
            )
        },
    ) {}
}
