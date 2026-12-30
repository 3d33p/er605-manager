package app.er605manager

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.er605manager.core.About
import app.er605manager.core.Change
import app.er605manager.core.Ddns
import app.er605manager.core.DdnsService
import app.er605manager.core.Device
import app.er605manager.core.Dhcp
import app.er605manager.core.Firmware
import app.er605manager.core.Forward
import app.er605manager.core.Grid
import app.er605manager.core.Home
import app.er605manager.core.Parse
import app.er605manager.core.Peer
import app.er605manager.core.Reservation
import app.er605manager.core.RouterClient
import app.er605manager.core.RouterException
import app.er605manager.core.Tunnel
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

enum class Phase { SignIn, Connecting, Ready, Lost, Restarting }

enum class Page { Home, Devices, Ports, Network, Vpn }

/** Asks before the password is first sent to a router, or when its certificate has changed. */
data class TrustQuestion(val pin: String, val changed: Boolean)

sealed interface UpdateCheck {
    data object Checking : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Available(val firmware: Firmware) : UpdateCheck
    data object Failed : UpdateCheck
}

data class UiState(
    val phase: Phase = Phase.SignIn,
    val theme: Theme = Theme.System,
    val error: String? = null,
    val trust: TrustQuestion? = null,
    val refreshing: Boolean = false,
    val saving: Boolean = false,
    val home: Home? = null,
    val about: About? = null,
    val update: UpdateCheck? = null,
    val devices: List<Device>? = null,
    val reservations: List<Reservation> = emptyList(),
    val forwards: List<Forward>? = null,
    val dhcp: List<Dhcp>? = null,
    val tunnels: List<Tunnel>? = null,
    val peers: List<Peer> = emptyList(),
    val ddns: List<Ddns> = emptyList(),
) {
    val canEdit get() = phase == Phase.Ready
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private data class SignIn(val host: String, val user: String, val password: String, val remember: Boolean)

    val saved = SavedRouter(app)
    private val _state = MutableStateFlow(UiState(theme = saved.theme))
    val state = _state.asStateFlow()
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private var client: RouterClient? = null
    private var current: SignIn? = null
    private var pin: String? = saved.pin
    private var pinHost = saved.host
    private var page = Page.Home
    private var connecting: Job? = null
    private var polling: Job? = null
    private var leaving: Job? = null

    init {
        saved.password()?.let { current = SignIn(saved.host, saved.user, it, true) }
    }

    fun onStart() {
        val phase = _state.value.phase
        // Still signed in, for example after a very quick switch. A second sign-in would be refused.
        if (client != null && phase == Phase.Ready) return startPolling()
        if (current != null && phase != Phase.Restarting && _state.value.trust == null) connect()
    }

    /** The router allows one sign-in at a time, so leaving the app frees it for the web page. */
    fun onStop() {
        polling?.cancel()
        if (_state.value.phase == Phase.Restarting) return
        connecting?.cancel()
        leave()
    }

    private fun leave() {
        val old = client ?: return
        client = null
        leaving = viewModelScope.launch { if (old.signOut()) saved.session = null }
    }

    fun setTheme(theme: Theme) {
        saved.theme = theme
        _state.update { it.copy(theme = theme) }
    }

    fun signIn(host: String, user: String, password: String, remember: Boolean) {
        val address = host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        if (address != pinHost) pin = null
        pinHost = address
        current = SignIn(address, user.trim(), password, remember)
        connect()
    }

    fun answerTrust(yes: Boolean) {
        val question = _state.value.trust ?: return
        _state.update { it.copy(trust = null) }
        if (yes) {
            pin = question.pin
            connect()
        } else {
            _state.update { it.copy(phase = Phase.SignIn, error = null) }
        }
    }

    fun signOut() {
        polling?.cancel()
        connecting?.cancel()
        saved.forgetPassword()
        current = null
        leave()
        _state.update { UiState(theme = it.theme) }
    }

    fun connect() {
        val login = current ?: return
        connecting?.cancel()
        polling?.cancel()
        connecting = viewModelScope.launch {
            _state.update { it.copy(phase = if (it.home != null) it.phase else Phase.Connecting, error = null) }
            try {
                leave()
                leaving?.join()
                open(login)
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private suspend fun open(login: SignIn) {
        var router = RouterClient(login.host, pin)
        val earlier = saved.session
        val resumed = earlier != null && login.host == saved.host && try {
            router.resume(earlier)
            router.read("admin/time", "settings") != null
        } catch (_: RouterException.SignedOut) {
            false
        } catch (_: RouterException.Rejected) {
            false
        } catch (_: RouterException.Unexpected) {
            false
        }
        if (!resumed) {
            saved.session = null
            router = RouterClient(login.host, pin)
            router.signIn(login.user, login.password)
        }
        client = router
        saved.session = router.session
        saved.save(login.host, login.user, login.password.takeIf { login.remember }, pin!!)
        val about = Parse.about(router.read("admin/firmware", "upgrade"))
        val home = readHome(router)
        _state.update { it.copy(
                phase = Phase.Ready, home = home, about = about, error = null,
                update = it.update.takeIf { _ -> it.about == about },
            ) }
        startPolling()
    }

    private suspend fun readHome(router: RouterClient) = Parse.home(
        router.read("admin/interface", "status2"),
        router.readIfPresent("admin/sys_status", "all_usage"),
        router.readIfPresent("admin/time", "settings"),
        router.readIfPresent("admin/switch", "state"),
    )

    private fun startPolling() {
        polling?.cancel()
        polling = viewModelScope.launch {
            try {
                if (page != Page.Home) load(page)
                while (isActive) {
                    delay(5_000)
                    val router = client ?: break
                    if (page == Page.Home && !_state.value.saving) {
                        val home = readHome(router)
                        _state.update { it.copy(home = home) }
                    }
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private fun fail(e: Exception) {
        if (e is CancellationException) throw e
        polling?.cancel()
        when (e) {
            is RouterException.UnknownCertificate ->
                _state.update { it.copy(trust = TrustQuestion(e.pin, changed = pin != null), error = null) }
            // Trying a refused password again could lock the router, so ask for it instead.
            is RouterException.SignInRefused, is RouterException.Locked -> {
                saved.forgetPassword()
                current = null
                _state.update { UiState(theme = it.theme, error = e.message) }
            }
            else -> _state.update {
                it.copy(phase = if (it.home == null) Phase.SignIn else Phase.Lost, error = e.message ?: "Something went wrong.")
            }
        }
    }

    fun show(target: Page) {
        page = target
        if (_state.value.phase == Phase.Ready) refresh(quiet = true)
    }

    fun refresh(quiet: Boolean = false) {
        viewModelScope.launch {
            if (!quiet) _state.update { it.copy(refreshing = true) }
            try {
                load(page)
            } catch (e: Exception) {
                fail(e)
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    private suspend fun load(target: Page) {
        val router = client ?: return
        when (target) {
            Page.Home -> readHome(router).let { home -> _state.update { it.copy(home = home) } }
            Page.Devices -> {
                val reservations = Parse.reservations(router.read("admin/dhcps", "reservation"))
                val devices = Parse.devices(router.read("admin/dhcps", "client"), reservations, _state.value.home?.lans.orEmpty())
                _state.update { it.copy(devices = devices, reservations = reservations) }
            }
            Page.Ports -> Parse.forwards(router.read("admin/nat", "vs")).let { list -> _state.update { it.copy(forwards = list) } }
            Page.Network -> Parse.dhcp(router.read("admin/dhcps", "lan")).let { list -> _state.update { it.copy(dhcp = list) } }
            Page.Vpn -> {
                val tunnels = Parse.tunnels(
                    router.readIfPresent("admin/wireguard", "wireguard"),
                    router.readIfPresent("admin/vpn_server", "vpn_server"),
                )
                val peers = Parse.peers(router.readIfPresent("admin/wireguard", "peers"))
                val ddns = DdnsService.entries.flatMap { Parse.ddns(it, router.readIfPresent(it.grid.path, it.grid.form)) }
                _state.update { it.copy(tunnels = tunnels, peers = peers, ddns = ddns) }
            }
        }
    }

    /** Sends one change, then reads the page back so the screen shows what the router really kept. */
    private fun change(done: String, onDone: () -> Unit = {}, send: suspend (RouterClient) -> Unit) {
        val router = client ?: return
        if (_state.value.saving || !_state.value.canEdit) return
        val target = page
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            try {
                send(router)
                load(target)
                onDone()
                _messages.send(done)
            } catch (e: RouterException.Rejected) {
                _messages.send(e.message!!)
                runCatching { load(target) }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    fun reserve(old: Reservation?, mac: String, ip: String, note: String, lan: String, onDone: () -> Unit) =
        change("Reserved $ip", onDone) { router ->
            val new = Change.reservation(old, mac, ip, note, lan)
            val grid = Grid.Reservations
            router.send(grid, if (old == null) grid.add(_state.value.reservations.size, new) else grid.edit(old, new))
        }

    fun unreserve(entry: Reservation, onDone: () -> Unit) =
        change("Reservation removed", onDone) { it.send(Grid.Reservations, Grid.Reservations.delete(entry)) }

    fun saveForward(old: Forward?, new: JsonObject, onDone: () -> Unit) = change("Rule saved", onDone) { router ->
        val grid = Grid.Forwards
        router.send(grid, if (old == null) grid.add(_state.value.forwards.orEmpty().size, new) else grid.edit(old, new))
    }

    fun toggleForward(rule: Forward, on: Boolean) =
        change("${rule.name} is ${onOff(on)}") { it.send(Grid.Forwards, Grid.Forwards.switch(rule, "enable", on)) }

    fun deleteForward(rule: Forward, onDone: () -> Unit) =
        change("Rule deleted", onDone) { it.send(Grid.Forwards, Grid.Forwards.delete(rule)) }

    fun saveDhcp(old: Dhcp, new: JsonObject, onDone: () -> Unit) =
        change("Saved. Devices pick it up when they reconnect", onDone) { it.send(Grid.Lans, Grid.Lans.edit(old, new)) }

    fun toggleTunnel(tunnel: Tunnel, on: Boolean) {
        val server = tunnel.server ?: return
        change("${tunnel.name} is ${onOff(on)}") { it.send(Grid.VpnServers, Grid.VpnServers.switch(server, "status", on)) }
    }

    fun toggleDdns(entry: Ddns, on: Boolean) =
        change("${entry.domain} is ${onOff(on)}") { it.send(entry.service.grid, entry.service.grid.switch(entry, "enable", on)) }

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    /** Replaced in the emulator test, which shouldn't depend on TP-Link's site. */
    internal var readPage: suspend (String) -> String = Firmware::download

    /** Asks TP-Link's site, because the router can't check for updates by itself. */
    fun checkForUpdate() {
        val about = _state.value.about ?: return
        viewModelScope.launch {
            _state.update { it.copy(update = UpdateCheck.Checking) }
            val newest = try {
                Firmware.page(about.hardware)?.let { Firmware.newest(readPage(it), about.hardware) }
            } catch (_: IOException) {
                null
            }
            val installed = Firmware.installed(about.firmware)
            val result = when {
                newest == null || installed == null -> UpdateCheck.Failed
                newest > installed -> UpdateCheck.Available(newest)
                else -> UpdateCheck.UpToDate
            }
            _state.update { it.copy(update = result) }
        }
    }

    fun reboot() {
        val router = client ?: return
        val login = current ?: return
        polling?.cancel()
        connecting = viewModelScope.launch {
            try {
                router.reboot()
            } catch (e: RouterException.Rejected) {
                _messages.send(e.message!!)
                startPolling()
                return@launch
            } catch (_: RouterException) {
                // The router can drop the connection as it goes down.
            }
            client = null
            saved.session = null
            _state.update { it.copy(phase = Phase.Restarting) }
            delay(60_000)
            repeat(40) {
                try {
                    open(login)
                    return@launch
                } catch (_: RouterException.Unreachable) {
                    delay(5_000)
                } catch (_: RouterException.Unexpected) {
                    delay(5_000)
                } catch (e: Exception) {
                    fail(e)
                    return@launch
                }
            }
            fail(RouterException.Unreachable(login.host))
        }
    }
}
