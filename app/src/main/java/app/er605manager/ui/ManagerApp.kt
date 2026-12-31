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
    Page.Home -> "Home"; Page.Devices -> "Devices"; Page.Network -> "Network"; Page.Vpn -> "VPN"
    Page.More -> "More"; Page.Ports -> "Port forwarding"; Page.Firmware -> "Firmware update"; Page.Backup -> "Backup"
    Page.Restarts -> "Scheduled restarts"; Page.Usage -> "Data usage"; Page.Limits -> "Speed limits"; Page.Balance -> "Load balancing"
    Page.Upnp -> "UPnP"; Page.Blocked -> "Blocked devices"; Page.Firewall -> "Firewall"; Page.Settings -> "Settings"
}

private fun Page.title() = when (this) {
    Page.Vpn -> "VPN and DDNS"; Page.Balance -> "Balancing and failover"; else -> label()
}

private fun Page.icon(selected: Boolean) = when (this) {
    Page.Home -> if (selected) R.drawable.ic_home_fill else R.drawable.ic_home
    Page.Devices -> if (selected) R.drawable.ic_devices_fill else R.drawable.ic_devices
    Page.Network -> if (selected) R.drawable.ic_network_fill else R.drawable.ic_network
    Page.Vpn -> if (selected) R.drawable.ic_vpn_fill else R.drawable.ic_vpn
    else -> if (selected) R.drawable.ic_more_fill else R.drawable.ic_more
}

@Composable
fun ManagerApp(model: MainViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    // Kept here so that a restart or update returns to the page it began on.
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var beforeSettings by rememberSaveable { mutableStateOf(Page.Home) }
    if (state.phase == Phase.SignIn) page = Page.Home
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        if (state.locked) LockScreen(model) else when (state.phase) {
            Phase.SignIn -> SignInScreen(state, model)
            Phase.Connecting -> Waiting("Connecting to ${model.saved.host}")
            Phase.Restarting -> Waiting("Restarting the router", "This takes about two minutes. The internet and this app come back by themselves.", offWifi = !state.linked)
            Phase.Updating -> Updating(state.upload, offWifi = !state.linked)
            Phase.Ready, Phase.Lost -> Main(state, model, page, beforeSettings) {
                if (it == Page.Settings) beforeSettings = page
                page = it
            }
        }
    }
    if (!state.locked) state.trust?.let { TrustDialog(it, model::answerTrust) }
}

@Composable
private fun Updating(upload: Float?, offWifi: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Column(
        Modifier.fillMaxSize().padding(40.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        if (upload != null && upload < 1f) CircularProgressIndicator({ upload }, Modifier.size(72.dp), strokeWidth = 8.dp)
        else LoadingIndicator(Modifier.size(72.dp))
        Text(
            if (upload == null) "Installing the update" else if (upload < 1f) "Sending the update" else "The router is checking the file",
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
        )
        Text(
            "Don't unplug the router. It restarts by itself, and this takes about four minutes.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        if (offWifi) OffWifi()
    }
}

@Composable
private fun Waiting(title: String, text: String? = null, offWifi: Boolean = false) {
    Column(
        Modifier.fillMaxSize().padding(40.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        LoadingIndicator(Modifier.size(72.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (text != null) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (offWifi) OffWifi()
    }
}

/** Android lets only the person reconnect Wi-Fi, so the most the app can do is bring up the switch. */
@Composable
private fun OffWifi() {
    Text("Your phone has left Wi-Fi. Reconnect to your home Wi-Fi, and the app carries on from there.", textAlign = TextAlign.Center)
    WifiButton()
}

@Composable
private fun WifiButton() {
    val context = androidx.compose.ui.platform.LocalContext.current
    FilledTonalButton({
        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.Panel.ACTION_WIFI)) }
            .onFailure { runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)) } }
    }) { Text("Choose Wi-Fi") }
}

/** Takes the place of every page but Settings, because old readings would pass for current ones. */
@Composable
private fun Away(state: UiState, model: MainViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        AppIcon(R.drawable.ic_wifi_off, modifier = Modifier.size(56.dp))
        Text("Can't reach your router", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(state.error.orEmpty(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center)
        Text("The app keeps trying by itself.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WifiButton()
            Button(model::connect, enabled = !state.reconnecting) { Text(if (state.reconnecting) "Trying" else "Try now") }
        }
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
private fun Main(state: UiState, model: MainViewModel, page: Page, beforeSettings: Page, open: (Page) -> Unit) {
    val up = if (page == Page.Settings) beforeSettings else if (page.tab) Page.Home else Page.More
    var adding by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(page) { model.show(page) }
    androidx.activity.compose.BackHandler(page != Page.Home) { open(up) }
    BackupSaver(state, model)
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
                navigationIcon = { if (!page.tab) IconButton({ open(up) }) { AppIcon(R.drawable.ic_back, "Back") } },
                actions = { if (page != Page.Settings) IconButton({ open(Page.Settings) }) { AppIcon(R.drawable.ic_settings, "Settings") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            val label = when {
                !state.canEdit -> null
                page == Page.Ports && state.forwards != null -> "Add rule"
                page == Page.Firewall && state.firewall != null -> "Add rule"
                page == Page.Limits && state.limits != null -> "Add limit"
                page == Page.Restarts && state.restarts != null -> "Add schedule"
                else -> null
            }
            if (label != null) ExtendedFloatingActionButton(
                text = { Text(label) }, icon = { AppIcon(R.drawable.ic_add, label) }, onClick = { adding = true },
            )
        },
        bottomBar = {
            ShortNavigationBar {
                val current = (if (page == Page.Settings) beforeSettings else page).let { if (it.tab) it else Page.More }
                Page.entries.filter { it.tab }.forEach { item ->
                    ShortNavigationBarItem(
                        selected = current == item, onClick = { open(item) },
                        icon = { AppIcon(item.icon(current == item)) }, label = { Text(item.label()) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            val away = state.phase == Phase.Lost && state.away
            if (state.phase == Phase.Lost && !away) Box(Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp)) {
                ErrorCard(state.error.orEmpty()) {
                    FilledTonalButton(model::connect, enabled = !state.reconnecting) { Text(if (state.reconnecting) "Trying" else "Retry") }
                }
            }
            if (away && page != Page.Settings) Away(state, model) else when (page) {
                Page.Home -> HomePage(state, model, { open(Page.Network) }) { open(Page.Firmware) }
                Page.Devices -> DevicesPage(state, model)
                Page.Ports -> PortsPage(state, model, adding) { adding = false }
                Page.Network -> NetworkPage(state, model)
                Page.Vpn -> VpnPage(state, model)
                Page.More -> MorePage(state, model, open)
                Page.Firmware -> FirmwarePage(state, model) { open(Page.Backup) }
                Page.Backup -> BackupPage(state, model)
                Page.Firewall -> FirewallPage(state, model, adding) { adding = false }
                Page.Blocked -> BlockedPage(state, model)
                Page.Restarts -> RestartsPage(state, model, adding) { adding = false }
                Page.Usage -> UsagePage(state, model)
                Page.Limits -> LimitsPage(state, model, adding) { adding = false }
                Page.Balance -> BalancePage(state, model)
                Page.Upnp -> UpnpPage(state, model)
                Page.Settings -> SettingsPage(state, model)
            }
        }
    }
}
