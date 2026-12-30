package app.er605manager

import android.app.Application
import android.telephony.TelephonyManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.er605manager.core.About
import app.er605manager.core.Blocked
import app.er605manager.core.Blocking
import app.er605manager.core.Change
import app.er605manager.core.Ddns
import app.er605manager.core.DdnsService
import app.er605manager.core.Device
import app.er605manager.core.Dhcp
import app.er605manager.core.Firmware
import app.er605manager.core.FirmwareProblem
import app.er605manager.core.FirmwareSource
import app.er605manager.core.Forward
import app.er605manager.core.Grid
import app.er605manager.core.Hardware
import app.er605manager.core.Home
import app.er605manager.core.Parse
import app.er605manager.core.Peer
import app.er605manager.core.Release
import app.er605manager.core.Reservation
import app.er605manager.core.RouterClient
import app.er605manager.core.RouterException
import app.er605manager.core.Site
import app.er605manager.core.Tunnel
import app.er605manager.core.blockName
import app.er605manager.core.with
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

enum class Phase { SignIn, Connecting, Ready, Lost, Restarting, Updating }

/** Pages with [tab] are in the bottom bar. The others open from More. */
enum class Page(val tab: Boolean = true) { Home, Devices, Network, Vpn, More, Ports(false), Firmware(false), Backup(false) }

/** Asks before the password is first sent to a router, or when its certificate has changed. */
data class TrustQuestion(val pin: String, val changed: Boolean)

sealed interface UpdateCheck {
    data object Checking : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Available(val release: Release) : UpdateCheck
    data object Failed : UpdateCheck
}

/** A firmware file on its way to the router. */
sealed interface Download {
    data class Running(val progress: Float) : Download
    data class Failed(val reason: String) : Download

    /** Downloaded and confirmed to be for this router. */
    class Checked(val release: Release, val file: ByteArray) : Download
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
    val site: Site = Site.Worldwide,
    val update: UpdateCheck? = null,
    val download: Download? = null,
    /** How much of the firmware has been uploaded. Null once the router is installing it. */
    val upload: Float? = null,
    /** Settings read from the router, waiting to be saved to a file. */
    val backup: ByteArray? = null,
    val backedUp: Boolean = false,
    val blocking: Blocking? = null,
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
    private val _state = MutableStateFlow(UiState(theme = saved.theme, site = saved.site ?: Site.of(country(app))))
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
        if (current != null && phase != Phase.Restarting && phase != Phase.Updating && _state.value.trust == null) connect()
    }

    /** The router allows one sign-in at a time, so leaving the app frees it for the web page. */
    fun onStop() {
        polling?.cancel()
        if (_state.value.phase == Phase.Restarting || _state.value.phase == Phase.Updating) return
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
        _state.update { UiState(theme = it.theme, site = it.site) }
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
                download = it.download.takeIf { _ -> it.about == about },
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
                _state.update { UiState(theme = it.theme, site = it.site, error = e.message) }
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
                val blocking = Parse.blocking(
                    router.readIfPresent("admin/mac_filter", "mode"), router.readIfPresent("admin/mac_filter", "black_list"),
                )
                val devices = Parse.devices(router.read("admin/dhcps", "client"), reservations, _state.value.home?.lans.orEmpty())
                _state.update { it.copy(devices = Parse.withBlocks(devices, blocking), reservations = reservations, blocking = blocking) }
            }
            Page.More, Page.Firmware, Page.Backup -> Unit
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

    fun block(device: Device, onDone: () -> Unit) {
        val blocking = _state.value.blocking ?: return
        if (blocking.allowList && blocking.on || device.mac == blocking.self) return
        change("${device.name} is blocked", onDone) { router ->
            if (device.listed == null) {
                val new = JsonObject(emptyMap()).with("name" to blockName(device.name, blocking.list.map { it.name }), "mac" to device.mac)
                router.send(Grid.Blocked, Grid.Blocked.add(blocking.list.size, new))
            }
            if (!blocking.on) router.saveForm(
                "admin/mac_filter", "mode",
                JsonObject(emptyMap()).with("enable" to "on", "filter_mode" to "black", "interfaces" to blocking.scope),
            )
        }
    }

    fun unblock(entry: Blocked, name: String, onDone: () -> Unit) =
        change("$name can connect again", onDone) { it.send(Grid.Blocked, Grid.Blocked.delete(entry)) }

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

    /** Replaced in the emulator test, which shouldn't depend on TP-Link's site or wait for a real restart. */
    internal var fetch: suspend (String, (Float) -> Unit) -> ByteArray = FirmwareSource::download
    internal var installTime = 190_000L
    internal var restartTime = 60_000L
    internal var askWhereToSave = true

    /** Where the phone is, from its mobile network if it has one, or else its region setting. */
    private fun country(app: Application): String =
        app.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.ifEmpty { null } ?: Locale.getDefault().country

    fun chooseSite(site: Site) {
        saved.site = site
        _state.update { it.copy(site = site, update = null, download = null) }
    }

    /** Asks TP-Link's site, because the router can't check for updates by itself. */
    fun checkForUpdate() {
        val about = _state.value.about ?: return
        val hardware = Hardware.of(about.hardware) ?: return
        viewModelScope.launch {
            _state.update { it.copy(update = UpdateCheck.Checking, download = null) }
            val newest = try {
                FirmwareSource.newest(fetch(hardware.page(_state.value.site)) {}.decodeToString(), hardware)
            } catch (_: IOException) {
                null
            }
            val installed = Firmware.installed(about.firmware)
            val result = when {
                newest == null || installed == null -> UpdateCheck.Failed
                newest.firmware > installed -> UpdateCheck.Available(newest)
                else -> UpdateCheck.UpToDate
            }
            _state.update { it.copy(update = result) }
        }
    }

    fun downloadUpdate() {
        val release = (_state.value.update as? UpdateCheck.Available)?.release ?: return
        val hardware = Hardware.of(_state.value.about?.hardware.orEmpty()) ?: return
        val url = release.url ?: return
        if (_state.value.download is Download.Running) return
        _state.update { it.copy(download = Download.Running(0f)) }
        viewModelScope.launch {
            val result = try {
                val zip = fetch(url) { p -> _state.update { it.copy(download = Download.Running(p)) } }
                Download.Checked(release, withContext(Dispatchers.Default) { FirmwareSource.unpack(zip, release, hardware) })
            } catch (e: FirmwareProblem) {
                Download.Failed(e.message!!)
            } catch (_: IOException) {
                Download.Failed("The download failed. Check your internet connection.")
            }
            _state.update { it.copy(download = result) }
        }
    }

    /** Reads the settings first. The screen then asks where to save them. */
    fun backUp(password: String) {
        val router = client ?: return
        if (_state.value.saving || !_state.value.canEdit) return
        viewModelScope.launch {
            _state.update { it.copy(saving = true) }
            try {
                val file = router.backup(password)
                _state.update { it.copy(backup = file) }
            } catch (e: RouterException.Rejected) {
                _messages.send(e.message!!)
            } catch (e: Exception) {
                fail(e)
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    /** Writes the backup with [write], or drops it when the person didn't choose a place. */
    fun saveBackup(write: ((ByteArray) -> Unit)?) {
        val file = _state.value.backup ?: return
        _state.update { it.copy(backup = null) }
        if (write == null) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { write(file) }.isSuccess }
            if (ok) _state.update { it.copy(backedUp = true) }
            _messages.send(if (ok) "Backup saved" else "Couldn't save the backup there")
        }
    }

    /** Only ever installs a file that has passed every check for this router. */
    fun installUpdate() {
        val checked = _state.value.download as? Download.Checked ?: return
        val about = _state.value.about ?: return
        val router = client ?: return
        val login = current ?: return
        if (!_state.value.canEdit || _state.value.saving) return
        polling?.cancel()
        _state.update { it.copy(phase = Phase.Updating, upload = 0f) }
        connecting = viewModelScope.launch {
            try {
                router.install(checked.file, about) { p -> _state.update { it.copy(upload = p) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RouterException.Rejected) {
                _state.update { it.copy(phase = Phase.Ready, download = Download.Failed(e.message!!)) }
                startPolling()
                return@launch
            } catch (e: Exception) {
                fail(e)
                return@launch
            }
            _state.update { it.copy(upload = null) }
            comeBack(login, installTime)
            val now = Firmware.installed(_state.value.about?.firmware.orEmpty())
            if (_state.value.phase == Phase.Ready) _messages.send(
                if (now == checked.release.firmware) "The router now runs ${now.version}"
                else "The router is back, but still on ${now?.version}. The update didn't install.",
            )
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
            _state.update { it.copy(phase = Phase.Restarting) }
            comeBack(login, restartTime)
        }
    }

    /** Waits for the router to go down and start again, then signs back in. */
    private suspend fun comeBack(login: SignIn, wait: Long) {
        client = null
        saved.session = null
        delay(wait)
        repeat(60) {
            try {
                return open(login)
            } catch (_: RouterException.Unreachable) {
                delay(5_000)
            } catch (_: RouterException.Unexpected) {
                delay(5_000)
            } catch (e: Exception) {
                return fail(e)
            }
        }
        fail(RouterException.Unreachable(login.host))
    }
}
