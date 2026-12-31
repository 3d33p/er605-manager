package app.er605manager

import android.app.Application
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.er605manager.core.*
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

/** Pages with [tab] are in the bottom bar. Settings opens from the top bar, and the others from More. */
enum class Page(val tab: Boolean = true) {
    Home, Devices, Network, Vpn, More,
    Ports(false), Blocked(false), Firmware(false), Backup(false), Restarts(false), Usage(false), Limits(false), Balance(false), Upnp(false), Firewall(false), Settings(false),
}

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

/** An ONT being monitored. [problem] is why the last try failed, and [reading] is the last one that worked. */
data class OntState(
    val setup: OntSetup, val reading: OntReading? = null, val readAt: Long = 0, val triedAt: Long = 0, val busy: Boolean = false,
    val problem: String? = null, val inUse: Boolean = false,
    /** Not on the same network, as over a VPN. It stays out of the way until it answers again. */
    val away: Boolean = false, val history: List<RxPoint> = emptyList(),
)

data class UiState(
    val phase: Phase = Phase.SignIn,
    val theme: Theme = Theme.System,
    val error: String? = null,
    /** The router can't be reached from the network the phone is on. */
    val away: Boolean = false,
    /** Trying again after losing the router. [error] still says what went wrong last time. */
    val reconnecting: Boolean = false,
    /** On Wi-Fi or a VPN, so there may be a way to the router. */
    val linked: Boolean = true,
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
    val backupSame: Boolean = false,
    val skipped: Int = 0,
    val blocking: Blocking? = null,
    val devices: List<Device>? = null,
    /** Names given in the app, by MAC address. */
    val names: Map<String, String> = emptyMap(),
    val icons: Map<String, String> = emptyMap(),
    val lockOn: Boolean = false,
    val locked: Boolean = false,
    val reservations: List<Reservation> = emptyList(),
    /** When [devices] was read, by this phone's clock. */
    val devicesAt: Long = 0,
    val forwards: List<Forward>? = null,
    val dhcp: List<Dhcp>? = null,
    val tunnels: List<Tunnel>? = null,
    val peers: List<Peer> = emptyList(),
    val servers: List<VpnServer> = emptyList(),
    val ddns: List<Ddns> = emptyList(),
    val limits: Limits? = null,
    val counting: Counting? = null,
    val usage: List<Usage> = emptyList(),
    val balance: Balance? = null,
    val upnp: Upnp? = null,
    val firewall: Firewall? = null,
    val restarts: List<Restart>? = null,
    val ontOn: Boolean = false,
    val onts: Map<String, OntState> = emptyMap(),
) {
    val canEdit get() = phase == Phase.Ready

    /** Counting everything. Without a limit on a network, most of its traffic takes a shortcut past the counters. */
    val usageOn get() = counting?.on == true && limits?.let { it.on && !it.waits && it.uncovered(home?.lans.orEmpty()).isEmpty() } == true

    /** Left over from a change that didn't finish, or set up on the web page. */
    val usagePartly get() = !usageOn && (counting?.on == true || limits?.forUsage.orEmpty().isNotEmpty())

    fun wanName(id: String) = home?.wans?.find { it.id == id }?.label ?: id

    /** For places where the router sends its own label. */
    private fun wanLabel(label: String) = home?.wans?.find { it.routerLabel == label || it.id == label }?.label ?: label

    /** An ONT worth showing with its connection. */
    fun ontOf(wan: String): OntState? = onts[wan]?.takeIf { ontOn && !it.away && (it.reading != null || it.problem != null) }

    val namedBalance get() = balance?.let { b ->
        b.copy(
            shares = b.shares.map { it.copy(name = wanLabel(it.name)) },
            backups = b.backups.map { it.copy(primaryLabel = it.primary.joinToString(" and ", transform = ::wanLabel), backupLabel = wanLabel(it.backup)) },
            lines = b.lines.map { (id, _) -> id to wanLabel(id) },
        )
    }

    /** Names one end of a firewall rule in plain words. */
    fun sideName(side: Side): String {
        val name = when (side.base) {
            "Any", "IPGROUP_ANY" -> "Anyone"
            "Me" -> "The router"
            else -> side.base.ifEmpty { "Set on the web page" }
        }
        return if (side.except) "Everyone except ${name.replaceFirstChar { if (side.base == "Me") it.lowercase() else it.toString() }}" else name
    }

    /** The router's own groups, and any that stand for a whole local network. */
    fun readOnly(group: AddressGroup): Boolean {
        val members = group.members.map { name -> firewall?.addresses?.find { it.name == name } }
        return group.system || home?.lans.orEmpty().any { lan ->
            members.isNotEmpty() && members.all { it != null && it.ip == null } &&
                (group.name.equals("IPGROUP_${lan.label}", ignoreCase = true) || members.any { it!!.covers(lan) })
        }
    }

    fun zoneName(zone: String) = when (zone) {
        "LAN" -> "Local to internet"
        "VNET" -> "Between local networks"
        "ALL" -> "All traffic"
        else -> "Coming in from ${wanLabel(zone)}"
    }

    val namedDdns get() = ddns.map { it.copy(wan = wanLabel(it.wan)) }

    /** Forgets everything about the router, but not what belongs to the app. */
    fun signedOut(error: String? = null) =
        UiState(theme = theme, site = site, names = names, icons = icons, lockOn = lockOn, locked = locked, ontOn = ontOn, onts = onts, error = error, backupSame = backupSame, skipped = skipped)

    /** The devices with the names given in the app. */
    val named: List<Device>? get() = devices?.map { d -> names[d.mac]?.let { d.copy(name = it, routerName = d.name) } ?: d }

    /** Whoever has this address reserved, or else is using it now. */
    fun nameAt(ip: String): String? {
        val reserved = reservations.find { it.ip == ip }
        val name = if (reserved != null) names[reserved.mac] ?: reserved.note else named.orEmpty().find { it.ip == ip }?.name
        return name?.takeIf { it.isNotEmpty() && it != UNNAMED }
    }

    /** Minutes that addresses on a device's network last. */
    fun leaseMinutes(device: Device) = dhcp.orEmpty().find { it.ip == device.lan?.ip }?.leaseMinutes?.toLongOrNull()?.takeIf { it > 0 }

    /** When the current lease began, in milliseconds. Unknown if the network's lease time was shortened since. */
    fun leaseBegan(device: Device): Long? {
        val gone = (leaseMinutes(device) ?: return null) * 60 - (device.leaseSeconds ?: return null)
        return if (gone < 0) null else devicesAt - gone * 1000
    }

    fun macOf(limit: SpeedLimit) = limit.target.takeIf { it.startsWith(LIMIT) }?.removePrefix(LIMIT)?.replace('_', '.')
        ?.let { ip -> reservations.find { it.ip == ip }?.mac }

    /** A device's limit is tied to its address, which is part of the name the app gave the limit. */
    fun nameOf(limit: SpeedLimit): String =
        (if (limit.network || !limit.target.startsWith(LIMIT)) null else nameAt(limit.target.removePrefix(LIMIT).replace('_', '.'))) ?: limit.label
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private data class SignIn(val host: String, val user: String, val password: String, val remember: Boolean)

    val saved = SavedRouter(app)
    private val _state = MutableStateFlow(UiState(theme = saved.theme, site = saved.site ?: Site.of(country(app)), names = saved.names, icons = saved.icons, lockOn = saved.lock, locked = saved.lock, ontOn = saved.ontOn, onts = savedOnts(), backupSame = saved.backupSame, skipped = saved.skipped))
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
    private var retrying: Job? = null
    private var noticing: Job? = null
    private var started = false
    private var leftAt: Long? = null
    private var checking: Job? = null
    private var checkedAt = 0L
    internal var lockAfter = 60_000L

    /** A sign-in went out but its answer never came, so the router may count this phone as signed in. */
    private var lostSignIn = false
    private val network = HomeNetwork(app)

    init {
        saved.password()?.let { current = SignIn(saved.host, saved.user, it, true) }
    }

    fun onStart() {
        started = true
        network.start { viewModelScope.launch { networkChanged() } }
        val away = leftAt?.let { SystemClock.elapsedRealtime() - it }
        leftAt = null
        _state.update { if (it.lockOn && away != null && away >= lockAfter) it.copy(locked = true) else it }
        if (!_state.value.locked) begin()
    }

    fun unlock() {
        leftAt = null
        _state.update { it.copy(locked = false) }
        if (started) begin()
    }

    fun setLock(on: Boolean) {
        saved.lock = on
        _state.update { it.copy(lockOn = on) }
    }

    fun say(message: String) {
        _messages.trySend(message)
    }

    private fun begin() {
        val phase = _state.value.phase
        // Still signed in, for example after a very quick switch. A second sign-in would be refused.
        if (client != null && phase == Phase.Ready) return startPolling()
        if (current != null && phase != Phase.Restarting && phase != Phase.Updating && _state.value.trust == null) connect()
    }

    /** The router allows one sign-in at a time, so leaving the app frees it for the web page. */
    fun onStop() {
        started = false
        // Choosing where to save a backup can take a while, and locking then would lose it.
        leftAt = SystemClock.elapsedRealtime().takeIf { _state.value.backup == null }
        polling?.cancel()
        retrying?.cancel()
        if (_state.value.phase == Phase.Restarting || _state.value.phase == Phase.Updating) return
        connecting?.cancel()
        leave()
        network.stop()
    }

    override fun onCleared() = network.stop()

    private fun networkChanged() {
        val linked = network.onWifi || network.onVpn
        _state.update { it.copy(linked = linked) }
        noticing?.cancel()
        // Networks come back in a burst, so wait for it to settle and then try once.
        noticing = viewModelScope.launch {
            delay(1_000)
            if (started && !_state.value.locked && linked && _state.value.phase == Phase.Lost && _state.value.away) connect()
        }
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
        saved.onts.keys.forEach { saved.saveOntPassword(it, null) }
        current = null
        leave()
        _state.update { it.signedOut() }
    }

    fun connect() {
        val login = current ?: return
        val before = connecting
        before?.cancel()
        polling?.cancel()
        retrying?.cancel()
        connecting = viewModelScope.launch {
            _state.update {
                // Keeps what's on the screen, with its message, until this try has an answer.
                if (it.phase == Phase.Lost) it.copy(reconnecting = true)
                else it.copy(phase = if (it.home != null) it.phase else Phase.Connecting, error = null)
            }
            try {
                // The last try may be halfway through signing in, and its session has to be known to be closed.
                before?.join()
                leave()
                leaving?.join()
                open(login)
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private suspend fun open(login: SignIn) {
        var router = RouterClient(login.host, pin, network::open)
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
            router = RouterClient(login.host, pin, network::open)
            // Even if this try is called off now, a session the router opens must not be forgotten.
            withContext(NonCancellable) {
                try {
                    router.signIn(login.user, login.password)
                } catch (e: RouterException.Unreachable) {
                    lostSignIn = true
                    throw e
                }
                lostSignIn = false
                client = router
                saved.session = router.session
            }
        }
        client = router
        saved.session = router.session
        saved.save(login.host, login.user, login.password.takeIf { login.remember }, pin!!)
        val about = Parse.about(router.read("admin/firmware", "upgrade"))
        val home = readHome(router)
        _state.update { it.copy(
                phase = Phase.Ready, home = home, about = about, error = null, away = false, reconnecting = false,
                update = it.update.takeIf { _ -> it.about == about },
                download = it.download.takeIf { _ -> it.about == about },
            ) }
        startPolling()
        val known = _state.value.update.let { it is UpdateCheck.Available || it == UpdateCheck.UpToDate }
        if (!known || SystemClock.elapsedRealtime() - checkedAt > 6 * 3_600_000L) checkForUpdate(quiet = true)
    }

    private suspend fun readHome(router: RouterClient) = Parse.home(
        router.read("admin/interface", "status2"),
        router.readIfPresent("admin/sys_status", "all_usage"),
        router.readIfPresent("admin/time", "settings"),
        router.readIfPresent("admin/switch", "state"),
    ).named(saved.wanNames)

    private fun startPolling() {
        polling?.cancel()
        polling = viewModelScope.launch {
            try {
                if (page != Page.Home) load(page)
                while (isActive) {
                    readOnts()
                    delay(if (page == Page.Usage) 3_000 else 5_000)
                    val router = client ?: break
                    if (page == Page.Usage && !_state.value.saving && _state.value.counting?.on == true) readUsage(router)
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
                _state.update { it.copy(trust = TrustQuestion(e.pin, changed = pin != null), error = null, away = false, reconnecting = false) }
            // Trying a refused password again could lock the router, so ask for it instead.
            is RouterException.SignInRefused, is RouterException.Locked -> {
                saved.forgetPassword()
                current = null
                _state.update { it.signedOut(e.message) }
            }
            is RouterException.Unreachable -> {
                // A first sign-in stays on the form, since the address may be wrong.
                val known = _state.value.home != null || saved.password() != null
                _state.update { it.copy(phase = if (known) Phase.Lost else Phase.SignIn, error = whyAway(), away = known, reconnecting = false) }
                if (known) tryLater()
            }
            is RouterException.InUse if lostSignIn -> {
                _state.update { it.copy(
                    phase = Phase.Lost, away = false, reconnecting = false,
                    error = "The router still counts this phone's last sign-in as open. It closes by itself after a few minutes, and the app keeps trying.",
                ) }
                tryLater()
            }
            else -> _state.update {
                it.copy(phase = if (it.home == null) Phase.SignIn else Phase.Lost, error = e.message ?: "Something went wrong.", away = false, reconnecting = false)
            }
        }
    }

    private fun tryLater() {
        retrying?.cancel()
        if (started) retrying = viewModelScope.launch {
            delay(15_000)
            connect()
        }
    }

    private fun whyAway(): String {
        val host = current?.host ?: saved.host
        return when {
            network.onVpn -> "Your VPN is on, but the router at $host doesn't answer through it."
            network.onWifi -> "The router at $host doesn't answer on this Wi-Fi. Guest networks are usually kept apart from it, so switch to your main Wi-Fi."
            else -> "You're not on Wi-Fi. Connect to your home Wi-Fi, or turn on your VPN to reach the router at $host."
        }
    }

    fun show(target: Page) {
        page = target
        if (_state.value.phase == Phase.Ready) refresh(quiet = true)
    }

    fun refresh(quiet: Boolean = false) {
        viewModelScope.launch {
            if (!quiet) _state.update { it.copy(refreshing = true) }
            if (!quiet && page in listOf(Page.Home, Page.Network)) readOnts(force = true)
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
            Page.Devices, Page.Blocked -> {
                val dhcp = Parse.dhcp(router.read("admin/dhcps", "lan"))
                loadDevices(router)
                _state.update { it.copy(dhcp = dhcp) }
            }
            Page.More, Page.Firmware, Page.Backup, Page.Settings -> Unit
            Page.Usage -> {
                val limits = readLimits(router)
                val counting = Parse.counting(router.read("admin/ipstats", "setting"))
                loadDevices(router)
                _state.update { it.copy(limits = limits, counting = counting, usage = if (counting.on) it.usage else emptyList()) }
                if (counting.on) readUsage(router)
            }
            Page.Limits -> {
                val limits = readLimits(router)
                loadDevices(router)
                _state.update { it.copy(limits = limits) }
            }
            Page.Balance -> {
                val balance = Parse.balance(
                    router.read("admin/balance", "load_balance"), router.read("admin/balance", "line_backup"),
                    router.read("admin/balance", "interface"),
                )
                _state.update { it.copy(balance = balance) }
            }
            Page.Firewall -> {
                val firewall = Parse.firewall(
                    router.read(Grid.Rules.path, Grid.Rules.form), router.read(Grid.Groups.path, Grid.Groups.form),
                    router.read(Grid.Addresses.path, Grid.Addresses.form), router.readIfPresent("admin/service", "service"),
                )
                loadDevices(router)
                _state.update { it.copy(firewall = firewall) }
            }
            Page.Upnp -> {
                val upnp = Parse.upnp(router.read("admin/upnp", "upnp_global"), router.readIfPresent("admin/upnp", "server_rule"))
                loadDevices(router)
                _state.update { it.copy(upnp = upnp) }
            }
            Page.Restarts -> Parse.restarts(router.read("admin/reboot_schedule", "reboot_schedule"))
                .let { list -> _state.update { it.copy(restarts = list) } }
            Page.Ports -> {
                val list = Parse.forwards(router.read("admin/nat", "vs"))
                loadDevices(router)
                _state.update { it.copy(forwards = list) }
            }
            Page.Network -> Parse.dhcp(router.read("admin/dhcps", "lan")).let { list -> _state.update { it.copy(dhcp = list) } }
            Page.Vpn -> {
                val servers = router.readIfPresent("admin/vpn_server", "vpn_server")
                val tunnels = Parse.tunnels(router.readIfPresent("admin/wireguard", "wireguard"), servers)
                val peers = Parse.peers(router.readIfPresent("admin/wireguard", "peers"))
                val ddns = DdnsService.entries.flatMap { Parse.ddns(it, router.readIfPresent(it.grid.path, it.grid.form)) }
                _state.update { it.copy(tunnels = tunnels, peers = peers, ddns = ddns, servers = tunnels.mapNotNull { t -> t.server }) }
            }
        }
    }

    private suspend fun readLimits(router: RouterClient) = Parse.limits(router.read("admin/qos", "global"), router.read("admin/qos", "rule"))

    private suspend fun readUsage(router: RouterClient) {
        val usage = Parse.usage(router.read("admin/ipstats", "list"), _state.value.home?.lans.orEmpty())
        _state.update { it.copy(usage = usage) }
    }

    private suspend fun loadDevices(router: RouterClient) {
        val reservations = Parse.reservations(router.read("admin/dhcps", "reservation"))
        val blocking = Parse.blocking(
            router.readIfPresent("admin/mac_filter", "mode"), router.readIfPresent("admin/mac_filter", "black_list"),
        )
        val devices = Parse.devices(router.read("admin/dhcps", "client"), reservations, _state.value.home?.lans.orEmpty())
        val now = System.currentTimeMillis()
        _state.update { it.copy(devicesAt = now, devices = Parse.withBlocks(devices, blocking), reservations = reservations, blocking = blocking) }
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
            } catch (e: RouterException.NotKept) {
                _messages.send(e.message!!)
                runCatching { load(target) }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    /** Names a device in the app only. An empty name goes back to the router's. */
    fun rename(device: Device, name: String) {
        val new = name.trim()
        val names = if (new.isEmpty() || new == (device.routerName ?: device.name)) saved.names - device.mac else saved.names + (device.mac to new)
        saved.names = names
        _state.update { it.copy(names = names) }
        _messages.trySend(if (device.mac in names) "Named $new" else "Using the router's name")
    }

    /** Names an internet connection in the app only. An empty name goes back to the router's. */
    fun renameWan(wan: Wan, name: String) {
        val new = name.trim()
        val names = if (new.isEmpty() || new == wan.routerLabel) saved.wanNames - wan.id else saved.wanNames + (wan.id to new)
        saved.wanNames = names
        _state.update { it.copy(home = it.home?.named(names)) }
        _messages.trySend(if (wan.id in names) "Named $new" else "Using the router's name")
    }

    fun setIcon(mac: String, icon: String?) {
        saved.icons = if (icon == null) saved.icons - mac else saved.icons + (mac to icon)
        _state.update { it.copy(icons = saved.icons) }
    }

    fun reserve(old: Reservation?, mac: String, ip: String, note: String, lan: String, onDone: () -> Unit) =
        change("Reserved $ip", onDone) { router ->
            val new = Change.reservation(old, mac, ip, note, lan)
            val grid = Grid.Reservations
            router.send(grid, if (old == null) grid.add(_state.value.reservations.size, new) else grid.edit(old, new))
        }

    /** Changes only what the router calls a reserved device. */
    fun saveNote(old: Reservation, note: String, onDone: () -> Unit) = change("Saved on the router as $note", onDone) {
        it.send(Grid.Reservations, Grid.Reservations.change(old, JsonObject(emptyMap()).with("note" to escapeNote(note))))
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

    /** [onAdded] gets the new device's id, so the screen can show its code. */
    fun addPeer(server: VpnServer, name: String, onAdded: (String) -> Unit) {
        var added = ""
        change("$name is added", { onAdded(added) }) { router ->
            val fresh = freshServer(router, server)
            val keys = router.read("admin/vpn_server", "private_key_client", JsonObject(emptyMap()).with("bindif" to fresh.raw.text("bindif")))
            val draft = WireGuard.draft(fresh, name, keys.asObject())
            val peer = WireGuard.complete(fresh, draft, router.send(Grid.VpnServers, Grid.VpnServers.tryPeer(fresh, draft)))
            added = peer.text("sid")
            savePeers(router, fresh, fresh.raw.objects("peers") + peer)
        }
    }

    fun removePeer(server: VpnServer, peer: Peer, onDone: () -> Unit) = change("${peer.name} is removed", onDone) { router ->
        val fresh = freshServer(router, server)
        savePeers(router, fresh, fresh.raw.objects("peers").filter { it.text("sid") != peer.sid })
    }

    /** The web page may have changed the list since it was shown, and saving replaces the whole list. */
    private suspend fun freshServer(router: RouterClient, server: VpnServer) =
        WireGuard.server(router.read("admin/vpn_server", "vpn_server"), server.raw.text("sid"))
            ?: throw RouterException.NotKept("That VPN server isn't on the router any more.")

    private suspend fun savePeers(router: RouterClient, server: VpnServer, peers: List<JsonObject>) {
        router.send(Grid.VpnServers, Grid.VpnServers.change(server, WireGuard.peers(peers)))
        val kept = WireGuard.ids(WireGuard.server(router.read("admin/vpn_server", "vpn_server"), server.raw.text("sid")))
        if (kept != peers.map { it.text("sid") }.toSet()) throw RouterException.NotKept(
            "The router's device list isn't what was sent. Check it on the router's web page before you change anything else.",
        )
    }

    fun setUsage(on: Boolean) = change(if (on) "Monitoring is on" else "Monitoring is off") { router ->
        if (!on) return@change stopUsage(router)
        val lans = _state.value.home?.lans.orEmpty()
        val (ip, mask) = rangeOf(lans) ?: throw RouterException.NotKept("The app couldn't read your networks. Pull down on Home and try again.")
        val limits = readLimits(router)
        // Monitoring needs the main switch, and that would bring these into force too.
        if (!limits.on && limits.own.any { it.enabled }) throw RouterException.NotKept(
            "You have saved speed limits that are switched off, and monitoring would turn them on. Turn each one off or delete it in Speed limits first.",
        )
        if (limits.on && limits.waits) throw RouterException.NotKept(
            "Your speed limits only start when a connection is busy. Turn that option off on the router's web page first.",
        )
        try {
            addUsageLimits(router, restore = !limits.on)
            if (!limits.on) sendLimits(router, true, limits)
            router.saveForm("admin/ipstats", "setting", JsonObject(emptyMap()).with("status" to "on", "ip" to ip, "mask" to mask))
        } catch (e: RouterException.Rejected) {
            runCatching { stopUsage(router) }
            throw e
        }
    }

    private suspend fun stopUsage(router: RouterClient) {
        val counting = Parse.counting(router.read("admin/ipstats", "setting"))
        if (counting.on) router.saveForm(
            "admin/ipstats", "setting", JsonObject(emptyMap()).with("status" to "off", "ip" to counting.ip, "mask" to counting.mask),
        )
        val restore = removeUsageLimits(router)
        // With no limits left, leaving them switched on would only keep the processor busy.
        val limits = readLimits(router)
        if (limits.on && (restore || limits.own.isEmpty())) sendLimits(router, false, limits)
    }

    /** One very high limit for each network that has none, so the router's processor sees and counts its traffic. */
    private suspend fun addUsageLimits(router: RouterClient, restore: Boolean) {
        val limits = readLimits(router)
        val names = limits.list.map { it.name }.toMutableList()
        for (lan in limits.uncovered(_state.value.home?.lans.orEmpty())) {
            val name = USAGE + blockName(lan.label, names.map { it.removePrefix(USAGE) })
            val note = if (restore) LIMITS_WERE_OFF else "Data usage"
            router.send(Grid.Limits, Grid.Limits.add(names.size, Change.limit(null, name, note, true, lan.label, USAGE_SPEED, USAGE_SPEED, true)))
            names += name
        }
    }

    /** Returns whether speed limits were off before monitoring began. */
    private suspend fun removeUsageLimits(router: RouterClient): Boolean {
        var restore = false
        // Entries move up when one goes, so the list is read again each time.
        repeat(64) {
            val next = readLimits(router).forUsage.lastOrNull() ?: return restore
            if (next.label == LIMITS_WERE_OFF) restore = true
            router.send(Grid.Limits, Grid.Limits.delete(next))
        }
        throw RouterException.NotKept("The router didn't remove the limits that monitoring added. Check Bandwidth Control on its web page.")
    }

    /** A network can lose the limit of the person's own that monitoring was relying on. */
    private suspend fun keepCounting(router: RouterClient) {
        if (_state.value.limits?.on == true && Parse.counting(router.readIfPresent("admin/ipstats", "setting")).on) addUsageLimits(router, restore = false)
    }

    fun switchLimits(on: Boolean) = change("Speed limits are ${onOff(on)}") { sendLimits(it, on) }

    private suspend fun sendLimits(router: RouterClient, on: Boolean, limits: Limits? = _state.value.limits) {
        val now = limits?.global ?: return
        router.saveForm("admin/qos", "global", JsonObject(emptyMap()).with(
            "qos_enable" to if (on) "on" else "off",
            "threshold_enable" to if (on && now.on("threshold_enable")) "on" else "off",
            "qos_threshold" to if (on) now.text("qos_threshold").ifEmpty { "0" } else "0",
        ))
    }

    /** Limits one device by its reserved address, through an address group the router needs for that. */
    fun limitDevice(device: Reservation, down: Int, up: Int, onDone: () -> Unit) = change("Limit saved", onDone) { router ->
        val name = LIMIT + device.ip.replace('.', '_')
        val addresses = Parse.named(router.read(Grid.Addresses.path, Grid.Addresses.form))
        if (addresses.none { it.name == name }) router.send(Grid.Addresses, Grid.Addresses.add(addresses.size, Change.address(name, device.ip)))
        val groups = Parse.named(router.read(Grid.Groups.path, Grid.Groups.form))
        if (groups.none { it.name == name }) router.send(Grid.Groups, Grid.Groups.add(groups.size, Change.group(name, listOf(name))))
        addLimit(router, Change.limit(null, name, _state.value.nameAt(device.ip) ?: device.ip, false, name, down, up, true))
    }

    fun limitNetwork(lan: Lan, down: Int, up: Int, shared: Boolean, onDone: () -> Unit) = change("Limit saved", onDone) { router ->
        val name = blockName(LIMIT + lan.label, _state.value.limits?.list.orEmpty().map { it.name })
        addLimit(router, Change.limit(null, name, lan.label, true, lan.label, down, up, shared))
    }

    private suspend fun addLimit(router: RouterClient, new: JsonObject) {
        val limits = _state.value.limits ?: return
        router.send(Grid.Limits, Grid.Limits.add(limits.list.size, new))
        // The first limit that matches may be the one that counts, so the person's own have to come first.
        if (limits.forUsage.isNotEmpty()) {
            val restore = limits.forUsage.any { it.label == LIMITS_WERE_OFF } && limits.own.isNotEmpty()
            removeUsageLimits(router)
            addUsageLimits(router, restore)
        }
        // A first limit would otherwise do nothing. With others there, the person may have them off on purpose.
        if (!limits.on && limits.list.isEmpty()) sendLimits(router, true)
    }

    fun editLimit(old: SpeedLimit, down: Int, up: Int, shared: Boolean, onDone: () -> Unit) = change("Limit saved", onDone) {
        // The screen shows the app's name for a device, but the router keeps the note it has.
        val label = _state.value.limits?.list?.getOrNull(old.index)?.label ?: old.label
        it.send(Grid.Limits, Grid.Limits.edit(old, Change.limit(old, old.name, label, old.network, old.target, down, up, shared)))
    }

    fun toggleLimit(limit: SpeedLimit, on: Boolean) =
        change("The limit for ${limit.label} is ${onOff(on)}") {
            it.send(Grid.Limits, Grid.Limits.switch(limit, "enable", on))
            keepCounting(it)
        }

    fun deleteLimit(limit: SpeedLimit, onDone: () -> Unit) = change("Limit removed", onDone) { router ->
        router.send(Grid.Limits, Grid.Limits.delete(limit))
        keepCounting(router)
        val shared = _state.value.limits?.list.orEmpty().any { it.index != limit.index && it.target == limit.target }
        if (limit.network || shared || !limit.target.startsWith(LIMIT)) return@change
        // Tidies up what the app made for this device. Something else may use it by now, so a refusal is fine.
        for (grid in listOf(Grid.Groups, Grid.Addresses)) try {
            Parse.named(router.read(grid.path, grid.form)).find { it.name == limit.target }?.let { router.send(grid, grid.delete(it)) }
        } catch (_: RouterException.Rejected) {
            break
        }
    }

    fun saveRule(old: Rule?, new: JsonObject, onDone: () -> Unit) = change("Rule saved", onDone) { router ->
        val grid = Grid.Rules
        router.send(grid, if (old == null) grid.add(_state.value.firewall?.rules.orEmpty().size, new) else grid.edit(old, new))
    }

    fun deleteRule(rule: Rule, onDone: () -> Unit) =
        change("Rule deleted", onDone) { it.send(Grid.Rules, Grid.Rules.delete(rule)) }

    /** [addresses] are names the router knows. Each of [devices] gets one first if it needs it. */
    fun saveGroup(old: AddressGroup?, name: String, addresses: List<String>, devices: List<String>, onDone: () -> Unit) =
        change("Group saved", onDone) { router ->
            val made = devices.map { ip ->
                val entry = "ip_" + ip.replace('.', '_')
                val list = Parse.named(router.read(Grid.Addresses.path, Grid.Addresses.form))
                if (list.none { it.name == entry }) router.send(Grid.Addresses, Grid.Addresses.add(list.size, Change.address(entry, ip)))
                entry
            }
            val new = Change.group(name, addresses + made, old)
            val grid = Grid.Groups
            router.send(grid, if (old == null) grid.add(_state.value.firewall?.groups.orEmpty().size, new) else grid.edit(old, new))
        }

    fun deleteGroup(group: AddressGroup, onDone: () -> Unit) =
        change("Group deleted", onDone) { it.send(Grid.Groups, Grid.Groups.delete(group)) }

    fun saveBalance(on: Boolean, steady: Boolean, weights: List<String>, done: String) {
        val shares = _state.value.balance?.shares ?: return
        change(done) { it.saveForm("admin/balance", "load_balance", Change.balance(on, steady, shares, weights)) }
    }

    fun saveFailover(old: Backup?, primary: List<String>, backup: String, anyDown: Boolean, onDone: () -> Unit) =
        change("Failover saved", onDone) { router ->
            val new = Change.backup(old, primary, backup, anyDown)
            val grid = Grid.Backups
            router.send(grid, if (old == null) grid.add(_state.value.balance?.backups.orEmpty().size, new) else grid.edit(old, new))
        }

    fun toggleFailover(entry: Backup, on: Boolean) =
        change("Failover is ${onOff(on)}") { it.send(Grid.Backups, Grid.Backups.switch(entry, "state", on)) }

    fun deleteFailover(entry: Backup, onDone: () -> Unit) =
        change("Failover removed", onDone) { it.send(Grid.Backups, Grid.Backups.delete(entry)) }

    fun saveUpnp(on: Boolean, networks: List<String>, wans: List<String>, done: String) =
        change(done) { it.saveForm("admin/upnp", "upnp_global", Change.upnp(on, networks, wans)) }

    fun saveRestart(old: Restart?, every: Every, day: Int, hour: Int, minute: Int, onDone: () -> Unit) =
        change("Schedule saved", onDone) { router ->
            val list = _state.value.restarts.orEmpty()
            val new = Change.restart(old, old?.name ?: blockName("Restart", list.map { it.name }), every, day, hour, minute)
            router.send(Grid.Restarts, if (old == null) Grid.Restarts.add(list.size, new) else Grid.Restarts.edit(old, new))
        }

    fun toggleRestart(entry: Restart, on: Boolean) =
        change("The schedule is ${onOff(on)}") { it.send(Grid.Restarts, Grid.Restarts.switch(entry, "status", on)) }

    fun deleteRestart(entry: Restart, onDone: () -> Unit) =
        change("Schedule removed", onDone) { it.send(Grid.Restarts, Grid.Restarts.delete(entry)) }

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
        checkForUpdate()
    }

    private fun savedOnts() = saved.onts.mapValues { (wan, setup) ->
        OntState(setup, history = saved.ontHistory(wan), problem = if (saved.ontRefused(wan)) OntException.Refused().message else null)
    }

    fun switchOnts(on: Boolean) {
        saved.ontOn = on
        _state.update { it.copy(ontOn = on) }
        readOnts()
    }

    /** A null [password] keeps the saved one. */
    fun saveOnt(wan: String, setup: OntSetup, password: String?) {
        if (setup.same) saved.saveOntPassword(wan, null) else if (password != null) saved.saveOntPassword(wan, password)
        if (saved.onts[wan]?.host != setup.host) saved.saveOntHistory(wan, emptyList())
        saved.setOntRefused(wan, false)
        saved.setOntOpen(wan, false)
        saved.onts += wan to setup
        _state.update { it.copy(onts = it.onts + (wan to OntState(setup, history = saved.ontHistory(wan)))) }
        readOnt(wan)
    }

    fun removeOnt(wan: String) {
        saved.onts -= wan
        saved.forgetOnt(wan)
        _state.update { it.copy(onts = it.onts - wan) }
    }

    private fun readOnts(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (_state.value.ontOn) _state.value.onts.forEach { (wan, ont) -> if (force || now - ont.triedAt > if (ont.away) 60_000 else 300_000) readOnt(wan) }
    }

    /** Signs in, reads and signs out again, because the ONT also has just one session for everyone. */
    fun readOnt(wan: String, takeOver: Boolean = false) {
        val setup = _state.value.onts[wan]?.takeIf { !it.busy }?.setup ?: return
        if (_state.value.phase != Phase.Ready || saved.ontRefused(wan)) return
        // Ignores the answer if the ONT was changed or removed while it was being read.
        fun set(change: (OntState) -> OntState) = _state.update { s ->
            val ont = s.onts[wan]?.takeIf { it.setup == setup } ?: return@update s
            s.copy(onts = s.onts + (wan to change(ont)))
        }
        val password = if (setup.same) current?.password else saved.ontPassword(wan)
        val now = System.currentTimeMillis()
        if (password == null) return set { it.copy(problem = "Enter this ONT's password in Settings.", triedAt = now) }
        set { it.copy(busy = true, triedAt = now) }
        viewModelScope.launch {
            val client = OntClient(setup.host, network::socket)
            val result = withContext(Dispatchers.IO) { runCatching { client.read(password, takeOver || saved.ontOpen(wan)) } }
            if (_state.value.onts[wan]?.setup != setup) return@launch
            saved.setOntOpen(wan, !client.signedOut)
            result.onSuccess { reading ->
                val history = OntReading.remember(saved.ontHistory(wan), now / 1000, reading.rxRaw)
                saved.saveOntHistory(wan, history)
                set { it.copy(reading = reading, readAt = now, busy = false, problem = null, inUse = false, away = false, history = history) }
            }.onFailure { e ->
                if (e is OntException.Refused) saved.setOntRefused(wan, true)
                val problem = if (e is OntException) e.message else "The connection to the ONT dropped."
                set { it.copy(busy = false, problem = problem, inUse = e is OntException.InUse, away = e is OntException.Unreachable || e is OntException.Unknown) }
            }
        }
    }

    /** Puts the notice on Home away until there's a newer version than this one. */
    fun skipUpdate(release: Release) {
        saved.skipped = release.firmware.build
        _state.update { it.copy(skipped = release.firmware.build) }
    }

    /**
     * Asks TP-Link's site, because the router can't check for updates by itself. The [quiet] check when the app
     * opens says nothing if it doesn't work out, and leaves a download alone.
     */
    fun checkForUpdate(quiet: Boolean = false) {
        val about = _state.value.about ?: return
        val hardware = Hardware.of(about.hardware) ?: return
        if (quiet && (_state.value.download != null || _state.value.update == UpdateCheck.Checking)) return
        checking?.cancel()
        checking = viewModelScope.launch {
            if (!quiet) _state.update { it.copy(update = UpdateCheck.Checking, download = null) }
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
            if (result != UpdateCheck.Failed) checkedAt = SystemClock.elapsedRealtime()
            _state.update { if (quiet && (result == UpdateCheck.Failed || it.download != null || it.about != about)) it else it.copy(update = result) }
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

    fun setBackupSame(on: Boolean) {
        saved.backupSame = on
        _state.update { it.copy(backupSame = on) }
    }

    /** Whether the router's own password also meets its rules for backups. */
    fun ownPasswordFits() = current?.password.orEmpty().let { it.isNotEmpty() && Check.backupPassword(it) == null }

    /** Reads the settings first. The screen then asks where to save them. A null [chosen] uses the router's own password. */
    fun backUp(chosen: String?) {
        val password = chosen ?: current?.password ?: return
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

    fun saveConfig(write: () -> Unit) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching(write).isSuccess }
            _messages.send(if (ok) "Saved. Delete the file once the device has it" else "Couldn't save the file there")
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
            if (!started) onStop()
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
            // It may have come back while the app was in the background, where it doesn't stay signed in.
            if (!started) onStop()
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
            } catch (e: RouterException.InUse) {
                if (!lostSignIn) return fail(e)
                delay(5_000)
            } catch (e: Exception) {
                return fail(e)
            }
        }
        fail(RouterException.Unreachable(login.host))
    }
}

/** Starts the names of everything the app makes for a speed limit. */
const val LIMIT = "limit_"

/** Marks the limits Data usage adds when it also had to turn speed limits on. */
private const val LIMITS_WERE_OFF = "Data usage. Speed limits were off before."
