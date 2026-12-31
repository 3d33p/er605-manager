package app.er605manager.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** One entry of a list on the router. Edits send the whole original record back. */
interface Entry {
    val raw: JsonObject
    val index: Int
}

data class Wan(
    val id: String, val label: String, val online: Boolean, val linked: Boolean, val type: String,
    val ip: String, val mask: String, val gateway: String, val dns: List<String>, val mac: String,
    /** The router's own name for it, when [label] was given in the app. */
    val routerLabel: String = label,
)

data class Lan(val id: String, val label: String, val ip: String, val mask: String)

data class Home(
    val wans: List<Wan>, val lans: List<Lan>, val cpu: Int, val memory: Int,
    val cpuHistory: List<Int>, val uptime: Long, val ports: List<EthernetPort>,
) {
    val online get() = wans.any { it.online }

    /** Shows the names given in the app, by the router's id for each connection. */
    fun named(names: Map<String, String>) = copy(wans = wans.map { it.copy(label = names[it.id] ?: it.routerLabel) })
}

/** A socket on the router. [speed] is null with nothing plugged in. */
data class EthernetPort(val number: String, val speed: String?)

data class About(val model: String, val hardware: String, val firmware: String)

data class Reservation(
    override val raw: JsonObject, override val index: Int,
    val id: String, val mac: String, val ip: String, val note: String, val lan: String, val enabled: Boolean,
) : Entry

data class Blocked(override val raw: JsonObject, override val index: Int, val name: String, val mac: String) : Entry

/** The router's MAC filter. [self] is the address this phone is connected with. */
data class Blocking(val on: Boolean, val allowList: Boolean, val scope: String, val self: String, val list: List<Blocked>)

data class Device(
    val name: String, val ip: String, val mac: String, val lan: Lan?, val leaseLeft: String?, val reservation: Reservation?,
    val listed: Blocked? = null,
    /** What the router calls it, when [name] was given in the app. */
    val routerName: String? = null,
    val leaseSeconds: Long? = null,
    /** What the device calls itself when it asks for an address. Nothing on the router can change it. */
    val ownName: String = "",
) {
    /**
     * What saving [typed] should write on the router, or null when it needn't change. A name that was only ever
     * on the router is left alone, and so is one that's typed back to exactly what the router has.
     */
    fun noteFor(typed: String): String? {
        val old = reservation ?: return null
        val renamed = typed.trim() != name.takeIf { it != UNNAMED }.orEmpty()
        val wanted = routerNote(typed)
        val fromApp = if (renamed) typed.trim() != old.note else routerName != null
        return wanted.takeIf { it.isNotEmpty() && it != old.note && fromApp }
    }
}

data class Dhcp(
    override val raw: JsonObject, override val index: Int,
    val name: String, val ip: String, val mask: String, val vlan: String, val enabled: Boolean,
    val start: String, val end: String, val ranges: Int, val leaseMinutes: String, val dns1: String, val dns2: String,
) : Entry

data class Forward(
    override val raw: JsonObject, override val index: Int,
    val name: String, val external: String, val internal: String, val ip: String,
    val protocol: String, val wans: List<String>, val enabled: Boolean,
) : Entry

data class Tunnel(
    val name: String, val address: String, val port: String,
    val enabled: Boolean, val received: String, val sent: String,
    /** The same tunnel on the router's VPN server page, which is where it's switched on and off. */
    val server: VpnServer?,
)

data class VpnServer(override val raw: JsonObject, override val index: Int) : Entry

data class Peer(
    val sid: String, val name: String, val address: String, val enabled: Boolean,
    val lastSeen: String, val received: String, val sent: String,
)

/** A cap on a network or a device, in Kbps. */
data class SpeedLimit(
    override val raw: JsonObject, override val index: Int,
    val name: String, val label: String, val network: Boolean, val target: String,
    val down: Int, val up: Int, val shared: Boolean, val enabled: Boolean,
) : Entry {
    val forUsage get() = name.startsWith(USAGE)
}

data class Limits(val on: Boolean, val global: JsonObject, val list: List<SpeedLimit>) {
    /** Limits that belong to the person, without the ones Data usage adds. */
    val own get() = list.filter { !it.forUsage }
    val forUsage get() = list.filter { it.forUsage }

    /** The router can hold limits back until a connection is busy, and then it doesn't count everything. */
    val waits get() = global.on("threshold_enable")

    /** Networks whose traffic no working limit takes in, by their names. */
    fun uncovered(lans: List<Lan>) = lans.filter { lan -> list.none { it.enabled && it.network && it.target == lan.label } }
}

/** What one address is using, in KB a second, and what it has used, in bytes. Down is towards the device. */
data class Usage(val ip: String, val down: Long, val up: Long, val total: Long)

/** The router's per-address counters. [ip] and [mask] are the range it watches. */
data class Counting(val on: Boolean, val ip: String, val mask: String)

/** An entry the app only needs to find by its name. */
data class Named(override val raw: JsonObject, override val index: Int, val name: String) : Entry

/** One end of a firewall rule. The router marks "everyone except" by adding _REV to the name. */
data class Side(val kind: String, val value: String) {
    val network get() = kind == "network"
    val except get() = value.endsWith("_REV")
    val base get() = value.removeSuffix("_REV")
}

/** A firewall rule. The first one that matches decides. */
data class Rule(
    override val raw: JsonObject, override val index: Int,
    val name: String, val block: Boolean, val service: String, val zones: List<String>, val from: Side, val to: Side,
    /** False for the router's own rules and kinds that only its web page can edit. */
    val editable: Boolean, val own: Boolean,
) : Entry {
    /** Blocking the router itself from the inside could shut out this app and the web page. */
    val risky get() = risky(block, zones, to)

    companion object {
        fun risky(block: Boolean, zones: List<String>, to: Side) = block && zones.any { it == "VNET" || it == "ALL" } &&
            !to.network && to.value != "Me_REV" && (to.base == "Me" || to.except || to.value in listOf("Any", "IPGROUP_ANY"))
    }
}

/** An address or range the router knows by name. */
data class Address(override val raw: JsonObject, override val index: Int, val name: String, val scope: String) : Entry {
    /** Set when it's just one device. */
    val ip get() = scope.removeSuffix("/32").split("-").distinct().singleOrNull()?.takeIf { ipNumber(it) != null }

    /** Whether it takes in most of [lan], so it stands for the network and not for chosen devices. */
    fun covers(lan: Lan): Boolean {
        val mask = ipNumber(lan.mask) ?: return false
        val first = (ipNumber(lan.ip) ?: return false) and mask
        val size = 0x1_0000_0000L - mask
        val (from, to) = if ('/' in scope) {
            val bits = scope.substringAfter('/')
            val own = bits.toIntOrNull()?.takeIf { it in 0..32 }?.let { 0x1_0000_0000L - (1L shl (32 - it)) } ?: ipNumber(bits) ?: return false
            val start = (ipNumber(scope.substringBefore('/')) ?: return false) and own
            start to start + 0xFFFF_FFFFL - own
        } else (ipNumber(scope.substringBefore('-')) ?: return false) to (ipNumber(scope.substringAfter('-')) ?: return false)
        return minOf(to, first + size - 1) - maxOf(from, first) + 1 > size / 2
    }
}

data class AddressGroup(
    override val raw: JsonObject, override val index: Int, val name: String, val members: List<String>, val system: Boolean,
) : Entry

data class Firewall(val rules: List<Rule>, val groups: List<AddressGroup>, val addresses: List<Address>, val services: List<String>) {
    /** The router's word for anyone, which depends on its firmware. */
    val anyone get() = if (groups.any { it.name == "IPGROUP_ANY" }) "IPGROUP_ANY" else "Any"
}

/** One connection's part of the traffic when load balancing is on. */
data class Share(val raw: JsonObject, val name: String, val weight: String)

/** Takes over with [backup] when [primary] goes down. */
data class Backup(
    override val raw: JsonObject, override val index: Int,
    val primary: List<String>, val primaryLabel: String, val backup: String, val backupLabel: String,
    val mode: String, val enabled: Boolean,
) : Entry

data class Balance(
    val on: Boolean, val steady: Boolean, val shares: List<Share>, val backups: List<Backup>, val lines: List<Pair<String, String>>,
)

data class OpenedPort(val name: String, val protocol: String, val ip: String, val external: String, val internal: String)

data class Upnp(val on: Boolean, val networks: List<String>, val wans: List<String>, val opened: List<OpenedPort>)

enum class Every(val code: String) { Day("1"), Week("2"), Month("3") }

/** Days count from 0, starting on Sunday or the 1st. */
data class Restart(
    override val raw: JsonObject, override val index: Int,
    val name: String, val every: Every, val day: Int, val hour: Int, val minute: Int, val next: String, val enabled: Boolean,
) : Entry

data class Ddns(
    override val raw: JsonObject, override val index: Int,
    val service: DdnsService, val domain: String, val wan: String, val state: String, val enabled: Boolean,
) : Entry

enum class DdnsService(val grid: Grid, val label: String) {
    NoIp(Grid.NoIp, "No-IP"), DynDns(Grid.DynDns, "DynDNS"), PeanutHull(Grid.PeanutHull, "Peanut Hull"),
    Comexe(Grid.Comexe, "Comexe"), Custom(Grid.CustomDdns, "Custom"),
}

object Parse {
    fun home(interfaces: JsonElement?, usage: JsonElement?, time: JsonElement?, switch: JsonElement?): Home {
        val all = interfaces.asObject().objects("normal")
        val load = usage.asObject()
        val cores = load["cpu_usage"].asObject().values.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
        val history = load["cpu_log"].asObject().values.filterIsInstance<JsonArray>()
            .map { core -> core.map { (it as? JsonPrimitive)?.intOrNull ?: 0 } }
        val length = history.minOfOrNull { it.size } ?: 0
        return Home(
            wans = all.filter { it.text("t_name").startsWith("WAN") || it.text("t_name").contains("USB") }.map(::wan),
            lans = all.filter { it.text("t_name").startsWith("LAN") }
                .map { Lan(it.text("t_name"), it.text("t_label"), it.text("ipaddr"), it.text("netmask")) },
            cpu = cores.averageInt(),
            memory = load["mem_usage"].asObject().text("mem").toIntOrNull() ?: 0,
            cpuHistory = List(length) { i -> history.map { it[i] }.averageInt() },
            uptime = time.asObject().text("run").toLongOrNull() ?: 0,
            ports = ports(switch),
        )
    }

    private fun wan(o: JsonObject) = Wan(
        id = o.text("t_name"),
        label = o.text("t_label").ifEmpty { o.text("t_name") },
        online = o.on("online_state"),
        linked = o.on("t_isup"),
        type = when (val p = o.text("t_proto")) {
            "static" -> "Static IP"
            "dhcp" -> "Dynamic IP"
            "pppoe" -> "PPPoE"
            else -> p.uppercase()
        },
        ip = o.text("ipaddr"), mask = o.text("netmask"),
        gateway = o.text("gateway").ifEmpty { o.text("gwaddr") },
        dns = listOf(o.text("dns1"), o.text("dns2")).filter { it.isNotEmpty() && it != "0.0.0.0" }.distinct(),
        mac = o.text("macaddr"),
    )

    fun about(o: JsonElement?) = o.asObject().let {
        About(it.text("model"), it.text("hardware_version"), it.text("firmware_version"))
    }

    fun reservations(e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        Reservation(o, i, o.text("id"), normalMac(o.text("mac")), o.text("ip"), unescapeNote(o.text("note")),
            o.text("interface"), o.on("enable"))
    }

    /** Devices with a current lease, followed by reserved ones that have none. */
    fun devices(leases: JsonElement?, reservations: List<Reservation>, lans: List<Lan>): List<Device> {
        val byMac = reservations.associateBy { it.mac }
        val leased = leases.asObjects().map { o ->
            val mac = normalMac(o.text("macaddr"))
            val saved = byMac[mac]
            Device(
                name = saved?.note?.ifEmpty { null } ?: unescapeNote(o.text("name")).ifEmpty { UNNAMED },
                ip = o.text("ipaddr"), mac = mac, lan = lans.find { inSubnet(o.text("ipaddr"), it.ip, it.mask) },
                leaseLeft = shortLease(o.text("leasetime")), reservation = saved, leaseSeconds = leaseSeconds(o.text("leasetime")),
                ownName = unescapeNote(o.text("name")),
            )
        }
        val seen = leased.mapTo(HashSet()) { it.mac }
        val others = reservations.filter { it.mac !in seen }.map { r ->
            Device(r.note.ifEmpty { UNNAMED }, r.ip, r.mac, lans.find { it.id == r.lan }, null, r)
        }
        return leased.sortedBy { ipNumber(it.ip) ?: 0 } + others.sortedBy { ipNumber(it.ip) ?: 0 }
    }

    fun blocking(mode: JsonElement?, list: JsonElement?): Blocking? {
        val o = mode as? JsonObject ?: return null
        return Blocking(
            o.on("enable"), o.text("filter_mode") == "white", o.texts("interfaces").firstOrNull() ?: o.text("interfaces").ifEmpty { "ALL" },
            normalMac(o.text("host_mac")),
            list.asObjects().mapIndexed { i, e -> Blocked(e, i, e.text("name"), normalMac(e.text("mac"))) },
        )
    }

    /** Marks devices on the block list, and adds the ones that aren't connected or reserved. */
    fun withBlocks(devices: List<Device>, blocking: Blocking?): List<Device> {
        val listed = blocking?.list.orEmpty().associateBy { it.mac }
        val known = devices.mapTo(HashSet()) { it.mac }
        return devices.map { it.copy(listed = listed[it.mac]) } +
            listed.values.filter { it.mac !in known }.map { Device(it.name, "", it.mac, null, null, null, it) }
    }

    fun dhcp(e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        val pools = o.objects("ipRangePool")
        // Older firmware has a single range in two plain fields.
        Dhcp(
            o, i, o.text("name"), o.text("ipaddr"), o.text("netmask"), o.text("vlanid"), o.on("enable"),
            pools.firstOrNull()?.text("start") ?: o.text("ipaddr_start"),
            pools.firstOrNull()?.text("end") ?: o.text("ipaddr_end"),
            pools.size.coerceAtLeast(1), o.text("leasetime"), o.text("pri_dns"), o.text("snd_dns"),
        )
    }

    fun forwards(e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        Forward(o, i, unescapeNote(o.text("name")), o.text("external_port"), o.text("internal_port"), o.text("ipaddr"),
            o.text("protocol").uppercase(), o.texts("interface"), o.on("enable"))
    }

    fun tunnels(e: JsonElement?, servers: JsonElement?): List<Tunnel> {
        val all = servers.asObjects().mapIndexed { i, o -> VpnServer(o, i) }
        return e.asObjects().map { o ->
            val sid = o.text("sid")
            Tunnel(
                o.text("name"), o.text("local_ipaddr"), o.text("listen_port"), o.on("status"), o.text("rx"), o.text("tx"),
                all.singleOrNull { sid.isNotEmpty() && it.raw.text("sid") == sid && it.raw.text("vpn_type") == "wireguard" },
            )
        }
    }

    fun ports(e: JsonElement?) = e.asObjects().map { o ->
        EthernetPort(o.text("port"), o.text("speed").takeIf { o.text("state") == "connected" })
    }

    fun peers(e: JsonElement?) = e.asObjects().map { o ->
        Peer(
            o.text("sid"),
            unescapeNote(o.text("client_name").ifEmpty { o.text("name") }).ifEmpty { "Peer ${o.text("id")}" },
            o.text("localIp").ifEmpty { o.text("allowed_address") }, o.on("status"),
            shortAgo(o.text("last_handshake")), o.text("rx"), o.text("tx"),
        )
    }

    fun limits(global: JsonElement?, rules: JsonElement?) = Limits(
        global.asObject().on("qos_enable"), global.asObject(),
        rules.asObjects().mapIndexed { i, o ->
            val network = o.text("source_type") == "network"
            SpeedLimit(
                o, i, o.text("name"), unescapeNote(o.text("comment")).ifEmpty { o.text("name") }, network,
                o.list(if (network) "network" else "ip_group").joinToString(), o.text("rate_max_mate").toIntOrNull() ?: 0,
                o.text("rate_max").toIntOrNull() ?: 0, o.text("mode") != "priv", o.on("enable"),
            )
        },
    )

    fun counting(e: JsonElement?) = e.asObject().let { Counting(it.on("status"), it.text("ip"), it.text("mask")) }

    /** Some firmware versions list an address more than once, with the same counters. */
    fun usage(e: JsonElement?, lans: List<Lan>): List<Usage> = e.asObjects().map { o ->
        fun number(key: String) = o.text(key).toDoubleOrNull()?.toLong() ?: 0
        Usage(o.text("addr"), number("rx_bps"), number("tx_bps"), number("rx_bytes") + number("tx_bytes"))
    }.filter { u -> lans.any { inSubnet(u.ip, it.ip, it.mask) && u.ip != it.ip } }
        .groupBy { it.ip }.map { (_, same) -> same.maxBy { it.total } }

    fun firewall(rules: JsonElement?, groups: JsonElement?, addresses: JsonElement?, services: JsonElement?) = Firewall(
        rules.asObjects().mapIndexed { i, o ->
            fun side(kind: String, group: String, network: String) = o.text(kind).ifEmpty { "ipgroup" }.let { Side(it, o.text(if (it == "network") network else group)) }
            val from = side("is_src", "src", "srcIf")
            val to = side("is_dst", "dest", "destIf")
            val own = o.text("user") != "0"
            val zones = o.list("zone")
            Rule(
                o, i, o.text("name"), o.text("policy") == "DROP", o.text("service").ifEmpty { "ALL" }, zones, from, to,
                own && o.text("iptype") != "ipv6" && zones.size == 1 && listOf(from, to).all { it.kind in listOf("ipgroup", "network") }, own,
            )
        },
        groups.asObjects().mapIndexed { i, o -> AddressGroup(o, i, o.text("name"), o.list("rule_scope"), o.text("flag") in listOf("system", "network")) },
        addresses.asObjects().mapIndexed { i, o ->
            Address(o, i, o.text("name"), if (o.text("type") == "mask") o.text("scope_mask").ifEmpty { o.text("scope") } else o.text("scope"))
        },
        services.asObjects().map { it.text("name") }.filter { it.isNotEmpty() },
    )

    fun named(e: JsonElement?) = e.asObjects().mapIndexed { i, o -> Named(o, i, o.text("name")) }

    fun balance(global: JsonElement?, backups: JsonElement?, lines: JsonElement?): Balance {
        val o = global.asObject()
        return Balance(
            o.on("global_state"), o.on("special_state"), o.objects("weights").map { Share(it, it.text("name"), it.text("weight")) },
            backups.asObjects().mapIndexed { i, b ->
                val primary = b.list("master_iface")
                Backup(
                    b, i, primary, b.list("t_master_label").ifEmpty { primary }.joinToString(" and "),
                    b.text("slave_iface"), b.text("t_slave_label").ifEmpty { b.text("slave_iface") }, b.text("mode"), b.on("state"),
                )
            },
            lines.asObjects().filter { it.on("balance") }.map { it.text("interface") to it.text("t_label").ifEmpty { it.text("interface") } },
        )
    }

    fun upnp(global: JsonElement?, opened: JsonElement?): Upnp? {
        val o = global as? JsonObject ?: return null
        return Upnp(o.on("state"), o.list("server_iface"), o.list("external_iface"), opened.asObjects().map {
            OpenedPort(
                unescapeNote(it.text("serviceName")).ifEmpty { "Unnamed app" }, it.text("protocal").ifEmpty { it.text("protocol") }.uppercase(),
                it.text("internalClient"), it.text("externalPort"), it.text("internalPort"),
            )
        })
    }

    fun restarts(e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        val every = Every.entries.find { it.code == o.text("timing_type") } ?: Every.Day
        val day = if (every == Every.Month) o.text("day_of_month") else o.text("day_of_week")
        Restart(
            o, i, o.text("name"), every, day.toIntOrNull() ?: 0, o.text("hour").toIntOrNull() ?: 0,
            o.text("minute").toIntOrNull() ?: 0, o.text("next_execute"), o.on("status"),
        )
    }

    fun ddns(service: DdnsService, e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        Ddns(o, i, service, o.text("domain").ifEmpty { o.text("name") },
            o.text("t_label").ifEmpty { o.text("interface") },
            o.text("connState").ifEmpty { o.text("state") }, o.on("enable"))
    }
}

object Check {
    fun ip(value: String) = if (ipNumber(value) == null) "Enter an address like 192.168.0.10" else null

    fun ipIn(value: String, lanIp: String, mask: String): String? = ip(value) ?: when {
        !inSubnet(value, lanIp, mask) -> "Must be on the same network as $lanIp"
        value == lanIp -> "That's the router's own address"
        else -> {
            val m = ipNumber(mask)!!
            val host = ipNumber(value)!! and m.inv() and 0xFFFFFFFFL
            if (host == 0L || host == (m.inv() and 0xFFFFFFFFL)) "That address is reserved by the network" else null
        }
    }

    fun mac(value: String) =
        if (Regex("([0-9A-F]{2}-){5}[0-9A-F]{2}").matches(normalMac(value))) null else "Enter a MAC like AA-BB-CC-11-22-33"

    private fun ranges(value: String): List<IntRange>? = value.split(",").map { part ->
        val ends = part.split("-").map { p -> p.takeIf { it.matches(Regex("[1-9][0-9]{0,4}")) }?.toInt()?.takeIf { it <= 65535 } ?: return null }
        if (ends.size > 2 || ends.first() > ends.last()) return null
        ends.first()..ends.last()
    }.takeIf { it.size <= 3 }

    fun ports(value: String) = if (ranges(value) != null) null else "Enter a port, or a range like 5000-5010"

    /** The outside and device ranges have to be the same length. */
    fun portPair(external: String, internal: String): String? = ports(internal) ?: run {
        val sizes = ranges(external)?.map { it.count() }
        if (sizes != null && sizes != ranges(internal)!!.map { it.count() }) "Must cover as many ports as the outside" else null
    }

    fun name(value: String) = when {
        value.isBlank() -> "Enter a name"
        !Regex("[A-Za-z0-9_]{1,32}").matches(value) -> "Use up to 32 letters, digits and _"
        else -> null
    }

    /** The router's own rule for backup passwords. Empty means no password. */
    fun backupPassword(value: String) = when {
        value.isEmpty() -> null
        value.length !in 10..64 -> "Use 10 to 64 characters"
        value.any { it == '`' || it.code !in 32..126 } -> "Use plain letters, digits and symbols, without `"
        value.all { it.isLetterOrDigit() } -> "Include at least one symbol"
        else -> null
    }

    /** Speeds are typed in Mbps. Empty means the highest. */
    fun speed(value: String) = when {
        value.isBlank() -> null
        kbps(value).let { it == null || it !in 100..NO_LIMIT } -> "Enter 0.1 to 1000"
        else -> null
    }

    fun share(value: String) = if (value.toIntOrNull()?.let { it >= 0 } == true) null else "Enter a whole number"

    /** A name or address, without a port. */
    fun host(value: String) =
        if (Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?").matches(value)) null else "Enter a name or address"

    fun lease(value: String) =
        if (value.toIntOrNull()?.let { it in 1..10080 } == true) null else "Enter 1 to 10080 minutes"
}

/** The highest speed the router takes, which works as no limit. */
const val NO_LIMIT = 1_000_000

fun kbps(mbps: String): Int? = if (mbps.isBlank()) NO_LIMIT else mbps.trim().toBigDecimalOrNull()
    ?.takeIf { it.signum() > 0 && it <= 1_000_000.toBigDecimal() }?.multiply(1000.toBigDecimal())?.toInt()

fun mbps(kbps: Int): String = kbps.toBigDecimal().movePointLeft(3).stripTrailingZeros().toPlainString()

fun ipNumber(ip: String): Long? {
    val parts = ip.split(".")
    if (parts.size != 4) return null
    return parts.fold(0L) { acc, p ->
        val n = p.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } ?: return null
        acc * 256 + n
    }
}

fun inSubnet(ip: String, network: String, mask: String): Boolean {
    val m = ipNumber(mask) ?: return false
    return (ipNumber(ip) ?: return false) and m == (ipNumber(network) ?: return false) and m
}

const val UNNAMED = "Unnamed device"

/** Starts the names of the limits that Data usage adds. */
const val USAGE = "usage_"

/** High enough not to slow anything down by itself. It was tested on a real router, unlike 1000. */
const val USAGE_SPEED = 999_000

/** The smallest range that takes in every network, or just the first one when they have little in common. */
fun rangeOf(lans: List<Lan>): Pair<String, String>? {
    fun text(n: Long) = listOf(24, 16, 8, 0).joinToString(".") { (n shr it and 255).toString() }
    val known = lans.mapNotNull { lan -> ipNumber(lan.ip)?.let { ip -> ipNumber(lan.mask)?.let { ip to it } } }
    val first = known.firstOrNull() ?: return null
    val mask = (known.minOf { (_, m) -> java.lang.Long.bitCount(m) } downTo 8).map { 0xFFFF_FFFFL shl (32 - it) and 0xFFFF_FFFFL }
        .firstOrNull { m -> known.all { (ip, _) -> ip and m == first.first and m } } ?: first.second
    return text(first.first and mask) to text(mask)
}

/** From KB a second, the way downloads usually show it. */
fun rate(kb: Long) = if (kb < 1024) "$kb KB/s" else "%.1f MB/s".format(java.util.Locale.ROOT, kb / 1024.0)

fun dataSize(bytes: Long): String {
    val kb = bytes / 1024.0
    return when {
        kb < 1024 -> "%.0f KB".format(java.util.Locale.ROOT, kb)
        kb < 1024 * 1024 -> "%.0f MB".format(java.util.Locale.ROOT, kb / 1024)
        else -> "%.2f GB".format(java.util.Locale.ROOT, kb / 1024 / 1024)
    }
}

/** Phones make up addresses like this for privacy, and may switch to a new one. */
fun isPrivateMac(mac: String) = mac.getOrNull(1) in listOf('2', '6', 'A', 'E')

fun normalMac(mac: String) = mac.trim().uppercase().replace(':', '-')

private fun List<Int>.averageInt() = if (isEmpty()) 0 else average().toInt()

/** `18:21:18` becomes `18 h 21 min`. */
fun shortLease(value: String): String? {
    return duration((leaseSeconds(value) ?: return value.ifEmpty { null }) / 60 * 60)
}

fun leaseSeconds(value: String): Long? =
    value.split(":").mapNotNull { it.trim().toLongOrNull() }.takeIf { it.size == 3 }?.let { (h, m, s) -> h * 3600 + m * 60 + s }

fun duration(seconds: Long): String {
    val d = seconds / 86400
    val h = seconds % 86400 / 3600
    val m = seconds % 3600 / 60
    return when {
        d > 0 -> if (h > 0) "$d d $h h" else "$d d"
        h > 0 -> if (m > 0) "$h h $m min" else "$h h"
        m > 0 -> "$m min"
        else -> "under a minute"
    }
}

/** `3 days, 18 hours, 56 minutes, 23 seconds ago` becomes `3 days ago`. */
fun shortAgo(value: String): String {
    val v = value.trim()
    if (v.isEmpty() || v == "0") return "Never connected"
    return v.substringBefore(",").removeSuffix("ago").trim() + " ago"
}
