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
)

data class Lan(val id: String, val label: String, val ip: String, val mask: String)

data class Home(
    val wans: List<Wan>, val lans: List<Lan>, val cpu: Int, val memory: Int,
    val cpuHistory: List<Int>, val uptime: Long, val ports: List<EthernetPort>,
) {
    val online get() = wans.any { it.online }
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
)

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
    val name: String, val address: String, val enabled: Boolean,
    val lastSeen: String, val received: String, val sent: String,
)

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
                name = saved?.note?.ifEmpty { null } ?: unescapeNote(o.text("name")).ifEmpty { "Unnamed device" },
                ip = o.text("ipaddr"), mac = mac, lan = lans.find { inSubnet(o.text("ipaddr"), it.ip, it.mask) },
                leaseLeft = shortLease(o.text("leasetime")), reservation = saved,
            )
        }
        val seen = leased.mapTo(HashSet()) { it.mac }
        val others = reservations.filter { it.mac !in seen }.map { r ->
            Device(r.note.ifEmpty { "Unnamed device" }, r.ip, r.mac, lans.find { it.id == r.lan }, null, r)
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
            unescapeNote(o.text("client_name").ifEmpty { o.text("name") }).ifEmpty { "Peer ${o.text("id")}" },
            o.text("localIp").ifEmpty { o.text("allowed_address") }, o.on("status"),
            shortAgo(o.text("last_handshake")), o.text("rx"), o.text("tx"),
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

    fun lease(value: String) =
        if (value.toIntOrNull()?.let { it in 1..10080 } == true) null else "Enter 1 to 10080 minutes"
}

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

fun normalMac(mac: String) = mac.trim().uppercase().replace(':', '-')

private fun List<Int>.averageInt() = if (isEmpty()) 0 else average().toInt()

/** `18:21:18` becomes `18 h 21 min`. */
fun shortLease(value: String): String? {
    val (h, m) = value.split(":").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 } ?: return value.ifEmpty { null }
    return duration(h * 3600L + m * 60L)
}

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
