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

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private fun Page.label() = when (this) {
    Page.Home -> "Home"; Page.Devices -> "Devices"; Page.Ports -> "Ports"; Page.Network -> "Network"; Page.Vpn -> "VPN"
}

private fun Page.title() = when (this) {
    Page.Ports -> "Port forwarding"; Page.Vpn -> "VPN and DDNS"; else -> label()
}

private fun Page.icon(selected: Boolean) = when (this) {
    Page.Home -> if (selected) R.drawable.ic_home_fill else R.drawable.ic_home
    Page.Devices -> if (selected) R.drawable.ic_devices_fill else R.drawable.ic_devices
    Page.Ports -> if (selected) R.drawable.ic_ports_fill else R.drawable.ic_ports
    Page.Network -> if (selected) R.drawable.ic_network_fill else R.drawable.ic_network
    Page.Vpn -> if (selected) R.drawable.ic_vpn_fill else R.drawable.ic_vpn
}

@Composable
fun ManagerApp(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when (state.phase) {
            Phase.SignIn -> SignInScreen(state, model)
            Phase.Connecting -> Waiting("Connecting to ${model.saved.host}")
            Phase.Restarting -> Waiting("Restarting the router", "This takes about two minutes. The internet and this app come back by themselves.")
            Phase.Ready, Phase.Lost -> Main(state, model)
        }
    }
    state.trust?.let { TrustDialog(it, model::answerTrust) }
}

@Composable
private fun Waiting(title: String, text: String? = null) {
    Column(
        Modifier.fillMaxSize().padding(40.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        LoadingIndicator(Modifier.size(72.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (text != null) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun TrustDialog(question: TrustQuestion, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        icon = { AppIcon(R.drawable.ic_key) },
        title = { Text(if (question.changed) "The router's certificate changed" else "Trust this router?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (question.changed) "This is normal after a firmware update or factory reset. If you did neither, " +
                        "something else may be answering at this address. Your password hasn't been sent."
                    else "The app will remember this router's certificate and warn you if it ever changes. " +
                        "Continue only on your own network. Your password hasn't been sent yet.",
                )
                Text(
                    question.pin.take(32).uppercase().chunked(4).joinToString(" "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton({ onAnswer(true) }) { Text(if (question.changed) "Trust new certificate" else "Trust") } },
        dismissButton = { TextButton({ onAnswer(false) }) { Text("Cancel") } },
    )
}

@Composable
private fun SignInScreen(state: UiState, model: MainViewModel) {
    var host by rememberSaveable { mutableStateOf(model.saved.host) }
    var user by rememberSaveable { mutableStateOf(model.saved.user) }
    var password by remember { mutableStateOf("") }
    var save by rememberSaveable { mutableStateOf(true) }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Surface(Modifier.size(72.dp), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.primaryContainer) {
            Box(contentAlignment = Alignment.Center) { AppIcon(R.drawable.ic_router, modifier = Modifier.size(36.dp)) }
        }
        Text("Sign in to your router", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        Text(
            "Use the same username and password as the router's web page.",
            Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.error?.let { ErrorCard(it) }
        Field("Router address", host, { host = it }, keyboard = KeyboardType.Uri)
        Field("Username", user, { user = it }, keyboard = KeyboardType.Ascii)
        Field("Password", password, { password = it }, secret = true)
        SwitchRow("Stay signed in", save) { save = it }
        Button(
            { model.signIn(host, user, password, save) },
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            enabled = host.isNotBlank() && user.isNotBlank() && password.isNotEmpty(),
        ) { Text("Sign in", style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun ErrorCard(text: String, action: @Composable () -> Unit = {}) {
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp), MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            action()
        }
    }
}

@Composable
private fun Main(state: UiState, model: MainViewModel) {
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var addRule by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var askSignOut by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(page) { model.show(page) }
    LaunchedEffect(model) { 
        model.messages.collect {
            snackbar.currentSnackbarData?.dismiss()
            launch { snackbar.showSnackbar(it) }
        }
     }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page.title()) },
                actions = { IconButton({ settings = true }) { AppIcon(R.drawable.ic_settings, "Settings") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (page == Page.Ports && state.canEdit && state.forwards != null) ExtendedFloatingActionButton(
                text = { Text("Add rule") }, icon = { AppIcon(R.drawable.ic_add, "Add rule") }, onClick = { addRule = true },
            )
        },
        bottomBar = {
            ShortNavigationBar {
                Page.entries.forEach { item ->
                    ShortNavigationBarItem(
                        selected = page == item, onClick = { page = item },
                        icon = { AppIcon(item.icon(page == item)) }, label = { Text(item.label()) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (state.phase == Phase.Lost) Box(Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp)) {
                ErrorCard(state.error.orEmpty()) { FilledTonalButton(model::connect) { Text("Retry") } }
            }
            when (page) {
                Page.Home -> HomePage(state, model)
                Page.Devices -> DevicesPage(state, model)
                Page.Ports -> PortsPage(state, model, addRule) { addRule = false }
                Page.Network -> NetworkPage(state, model)
                Page.Vpn -> VpnPage(state, model)
            }
        }
    }
    if (settings) SettingsSheet(state, model, onSignOut = { settings = false; askSignOut = true }) { settings = false }
    if (askSignOut) Confirm("Sign out?", "The app forgets your password. You can sign in again any time.", "Sign out") {
        askSignOut = false
        if (it) model.signOut()
    }
}

@Composable
private fun SettingsSheet(state: UiState, model: MainViewModel, onSignOut: () -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onClose) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Settings", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text("Theme", style = MaterialTheme.typography.titleSmall)
            Choices(
                listOf(Theme.System.name to "Same as phone", Theme.Light.name to "Light", Theme.Dark.name to "Dark"),
                setOf(state.theme.name),
            ) { model.setTheme(Theme.valueOf(it.first())) }
            Detail("Signed in to", model.saved.host)
            Detail("App version", BuildConfig.VERSION_NAME)
            OutlinedButton(onSignOut, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                AppIcon(R.drawable.ic_signout)
                Spacer(Modifier.width(8.dp))
                Text("Sign out")
            }
        }
    }
}
