package app.er605manager.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Adds devices to the router's WireGuard server and writes the settings a device needs. */
object WireGuard {
    fun server(e: JsonElement?, sid: String) =
        e.asObjects().mapIndexed { i, o -> VpnServer(o, i) }.singleOrNull { it.raw.text("sid") == sid && it.raw.text("vpn_type") == "wireguard" }

    fun ids(server: VpnServer?) = server?.raw?.objects("peers").orEmpty().map { it.text("sid") }.toSet()

    /** What the web page sends for a device set to "auto", where the router picks the address. */
    fun draft(server: VpnServer, name: String, keys: JsonObject): JsonObject = JsonObject(
        JsonObject(emptyMap()).with(
            "sid" to generateSequence { (1..999_999_999).random().toString() }.first { it !in ids(server) },
            "client_name" to name, "type" to "auto", "public_key" to keys.text("public_key"),
            "private_key" to keys.text("private_key"), "status" to "on",
        ) + ("index" to JsonPrimitive(server.raw.objects("peers").size)),
    )

    /** The router's answer has the final values. The address is worked out here only if it's missing. */
    fun complete(server: VpnServer, draft: JsonObject, answer: JsonElement?): JsonObject {
        val sent = answer.asObject().objects("peers").firstOrNull() ?: JsonObject(emptyMap())
        val peer = JsonObject(draft + sent + ("sid" to draft.getValue("sid")))
        return if (ipNumber(peer.text("localIp")) != null) peer else peer.with("localIp" to freeAddress(server))
    }

    /** The whole list goes back each time, numbered from 0 and without the router's own ids. */
    fun peers(list: List<JsonObject>) = JsonObject(mapOf(
        "peers" to JsonArray(list.mapIndexed { i, p -> JsonObject((p - setOf("id")) + ("index" to JsonPrimitive(i))) }),
    ))

    fun freeAddress(server: VpnServer): String? {
        val pool = server.raw.text("ip_pool")
        val start = ipNumber(pool.substringBefore('/')) ?: return null
        val size = 1L shl (32 - (pool.substringAfter('/', "").toIntOrNull()?.takeIf { it in 8..30 } ?: return null))
        val taken = server.raw.objects("peers").map { it.text("localIp") } + server.raw.text("local_ipaddr")
        return (start + 1 until start + size - 1).asSequence().map(::ipText).firstOrNull { it !in taken }
    }

    /** The networks behind the router that this server lets devices reach. */
    fun networks(server: VpnServer, lans: List<Lan>): List<String> {
        val raw = server.raw
        val custom = raw.text("custom_network").split(Regex("[\\s,;]+")).filter { it.contains('/') }
        val names = raw.list("local_network")
        val local = if (raw.text("networktype") == "custom_network") custom
        else lans.filter { it.label in names }.ifEmpty { lans }.mapNotNull { cidr(it.ip, it.mask) }
        return (listOf(raw.text("ip_pool")).filter { it.contains('/') } + local).distinct()
    }

    /** The router's public name on the connection this server uses, or that connection's address. */
    fun address(server: VpnServer, ddns: List<Ddns>, wans: List<Wan>): String {
        val line = server.raw.text("bindif")
        return ddns.firstOrNull { it.enabled && line in it.raw.list("interface") }?.domain ?: wans.find { it.id == line }?.ip.orEmpty()
    }

    /** Null if the router doesn't hold this device's private key, as when the device made its own. */
    fun config(server: VpnServer, sid: String, host: String, everything: Boolean, networks: List<String>, dns: String): String? {
        val peer = server.raw.objects("peers").find { it.text("sid") == sid } ?: return null
        val key = peer.text("private_key")
        val address = peer.text("localIp")
        if (key.length != 44 || ipNumber(address) == null) return null
        return buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = $key")
            appendLine("Address = $address/32")
            if (everything) appendLine("DNS = $dns")
            server.raw.text("mtu").toIntOrNull()?.let { appendLine("MTU = $it") }
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${server.raw.text("public_key")}")
            peer.text("preshared_key").takeIf { it.length == 44 }?.let { appendLine("PresharedKey = $it") }
            appendLine("AllowedIPs = " + if (everything) "0.0.0.0/0, ::/0" else networks.joinToString())
            appendLine("Endpoint = $host:${server.raw.text("listen_port_wireguard").ifEmpty { "51820" }}")
            appendLine("PersistentKeepalive = 25")
        }
    }

    /** WireGuard apps take the file's name as the tunnel's, with at most 15 characters. */
    fun fileName(name: String) = name.replace(Regex("[^A-Za-z0-9_]+"), "_").take(15).ifEmpty { "ER605" } + ".conf"
}

fun ipText(number: Long) = listOf(24, 16, 8, 0).joinToString(".") { (number shr it and 255).toString() }

/** `192.168.0.1` with mask `255.255.255.0` becomes `192.168.0.0/24`. */
fun cidr(ip: String, mask: String): String? {
    val m = ipNumber(mask) ?: return null
    return "${ipText((ipNumber(ip) ?: return null) and m)}/${m.countOneBits()}"
}

/** Addresses that can't be reached from the internet, including those a provider shares between customers. */
fun isPrivate(ip: String) = listOf(
    "10.0.0.0" to "255.0.0.0", "172.16.0.0" to "255.240.0.0", "192.168.0.0" to "255.255.0.0", "100.64.0.0" to "255.192.0.0",
).any { (net, mask) -> inSubnet(ip, net, mask) }
