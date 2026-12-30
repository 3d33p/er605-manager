package app.er605manager.core

import java.net.URLDecoder
import java.net.URLEncoder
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
    val cpuHistory: List<Int>, val uptime: Long,
) {
    val online get() = wans.any { it.online }
}

data class About(val model: String, val hardware: String, val firmware: String)

data class Reservation(
    override val raw: JsonObject, override val index: Int,
    val id: String, val mac: String, val ip: String, val note: String, val lan: String, val enabled: Boolean,
) : Entry

data class Device(
    val name: String, val ip: String, val mac: String, val lan: Lan?, val leaseLeft: String?, val reservation: Reservation?,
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
    override val raw: JsonObject, override val index: Int,
    val id: String, val name: String, val address: String, val port: String,
    val enabled: Boolean, val received: String, val sent: String,
) : Entry

data class Peer(
    val name: String, val address: String, val enabled: Boolean,
    val lastSeen: String, val received: String, val sent: String,
)

data class Ddns(
    override val raw: JsonObject, override val index: Int,
    val service: DdnsService, val domain: String, val wan: String, val state: String, val enabled: Boolean,
) : Entry

enum class DdnsService(val path: String, val label: String) {
    TpLink("tpddns", "TP-Link"), NoIp("noipddns", "No-IP"), DynDns("dynddns", "DynDNS"),
    PeanutHull("phddns", "Peanut Hull"), Comexe("cmxddns", "Comexe"), Custom("customddns", "Custom"),
}

object Parse {
    fun home(interfaces: JsonElement?, usage: JsonElement?, time: JsonElement?): Home {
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
        Reservation(o, i, o.text("id"), normalMac(o.text("mac")), o.text("ip"), decode(o.text("note")),
            o.text("interface"), o.on("enable"))
    }

    /** Devices with a current lease, followed by reserved ones that have none. */
    fun devices(leases: JsonElement?, reservations: List<Reservation>, lans: List<Lan>): List<Device> {
        val byMac = reservations.associateBy { it.mac }
        val leased = leases.asObjects().map { o ->
            val mac = normalMac(o.text("macaddr"))
            val saved = byMac[mac]
            Device(
                name = saved?.note?.ifEmpty { null } ?: decode(o.text("name")).ifEmpty { "Unnamed device" },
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
        Forward(o, i, decode(o.text("name")), o.text("external_port"), o.text("internal_port"), o.text("ipaddr"),
            o.text("protocol").uppercase(), o.texts("interface"), o.on("enable"))
    }

    fun tunnels(e: JsonElement?) = e.asObjects().mapIndexed { i, o ->
        Tunnel(o, i, o.text("id"), o.text("name"), o.text("local_ipaddr"), o.text("listen_port"),
            o.on("status"), o.text("rx"), o.text("tx"))
    }

    fun peers(e: JsonElement?) = e.asObjects().map { o ->
        Peer(
            decode(o.text("client_name").ifEmpty { o.text("name") }).ifEmpty { "Peer ${o.text("id")}" },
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

/** Builds the records that get written back. */
object Change {
    fun reservation(old: Reservation?, mac: String, ip: String, note: String, lan: String): JsonObject =
        (old?.raw ?: JsonObject(emptyMap()).with("bind" to "1", "ip_bind" to "on", "dhcp_option_bind" to "off"))
            .with("mac" to normalMac(mac), "ip" to ip, "note" to encode(note), "interface" to lan, "enable" to "on")

    fun dhcp(old: Dhcp, enabled: Boolean, start: String, end: String, lease: String, dns1: String, dns2: String): JsonObject {
        val base = (old.raw - setOf("maxleases")).with(
            "enable" to if (enabled) "on" else "off", "leasetime" to lease,
            "pri_dns" to dns1.ifEmpty { null }, "snd_dns" to dns2.ifEmpty { null },
        )
        val pools = old.raw.objects("ipRangePool")
        if (pools.isEmpty()) return base.with("ipaddr_start" to start, "ipaddr_end" to end)
        val first = pools.first().with("start" to start, "end" to end)
        return JsonObject(base + ("ipRangePool" to JsonArray(listOf(first) + pools.drop(1))))
    }

    fun forward(
        old: Forward?, name: String, external: String, internal: String, ip: String,
        protocol: String, wans: List<String>, enabled: Boolean,
    ): JsonObject {
        val base = (old?.raw ?: JsonObject(emptyMap())).with(
            "name" to name, "external_port" to external, "internal_port" to internal, "ipaddr" to ip,
            "protocol" to protocol, "enable" to if (enabled) "on" else "off",
        )
        return JsonObject(base + ("interface" to JsonArray(wans.map(::JsonPrimitive))))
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

    fun ports(value: String): String? {
        val parts = value.split("-").map { it.trim().toIntOrNull() }
        val ok = parts.size in 1..2 && parts.all { it != null && it in 1..65535 } &&
            (parts.size == 1 || parts[0]!! <= parts[1]!!)
        return if (ok) null else "Enter a port, or a range like 5000-5010"
    }

    /** The external and internal ranges have to be the same length. */
    fun portPair(external: String, internal: String): String? {
        fun size(v: String) = v.split("-").map { it.trim().toInt() }.let { it.last() - it.first() }
        return ports(internal) ?: if (ports(external) == null && size(external) != size(internal))
            "Must cover as many ports as the external side" else null
    }

    fun name(value: String) = when {
        value.isBlank() -> "Enter a name"
        !Regex("[A-Za-z0-9_-]{1,28}").matches(value) -> "Use letters, digits, - and _ only, up to 28"
        else -> null
    }

    fun lease(value: String) =
        if (value.toIntOrNull()?.let { it in 1..2880 } == true) null else "Enter 1 to 2880 minutes"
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

/** Comments come back percent-encoded, such as `Tapo%20C210`. */
fun decode(value: String): String =
    runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

fun encode(value: String): String = URLEncoder.encode(value.trim(), "UTF-8").replace("+", "%20")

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
