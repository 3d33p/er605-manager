package app.er605manager.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A list on one of the router's pages. Each page sends back only the [fields] it knows about,
 * and names entries by [key], or by position when there is none. All of this, including which
 * fields go where, is taken from the page code of ER605 v2 firmware 2.4.5.
 */
enum class Grid(
    val path: String, val form: String, val key: String, fields: String,
    private val keepKeyInOld: Boolean = false, private val extra: String? = null,
) {
    Reservations(
        "admin/dhcps", "reservation", "id",
        "interface mac ip_bind ip dhcp_option_bind option60 option66 option138 option150 option159 option160 " +
            "option176 option242 note enable bind id",
        extra = "interface",
    ),
    Forwards("admin/nat", "vs", "key", "name interface wan_ip external_port internal_port ipaddr protocol enable t_label"),
    Blocked("admin/mac_filter", "black_list", "key", "name mac"),
    Lans(
        "admin/dhcps", "lan", "vlanid",
        "cid default name ipaddr netmask mode isolation vlanid igmp_snooping enable ipRangePool leasetime gateway " +
            "domain pri_dns snd_dns option2 option42 next_server option60 option66 option67 option138 option150 " +
            "option159 option160 option176 option242 option252 old_ipaddr dhcp_mode relay_enable " +
            "relay_server_ipaddr dhcp_opts",
        keepKeyInOld = true,
    ),
    VpnServers(
        "admin/vpn_server", "vpn_server", "key",
        "sid bindif ipsecenc presharekey networktype custom_network local_network authtype ldap_profile dnsStatus " +
            "ms_dns1 ms_dns2 netmode maxsessions remotesubnet name vpn_type status ipPoolType ip_pool start_ip end_ip " +
            "mppeencryption account_pwd full_mode proto cid serverIp serverIp_enable mtu listen_port " +
            "listen_port_wireguard private_key public_key wg_ippool alive_time users new_users choose_device_as " +
            "remote_peer negotiation_strategy ike_version ike_proposal_1 ike_proposal_2 ike_proposal_3 ike_proposal_4 " +
            "exchange_mode connection_type config_mode local_id_type local_id_value remote_id_type remote_id_value " +
            "ikelifetime dpd_interval dpd_enable mode ph2_proposal_1 ph2_proposal_2 ph2_proposal_3 ph2_proposal_4 pfs " +
            "lifetime peers auth_type group user_group spare idle_time vpn_redirect username_lock_enable " +
            "username_error_time username_expire_time ip_lock_enable ip_error_time ip_expire_time",
    ),
    NoIp("admin/noipddns", "noipddns", "key", DDNS),
    DynDns("admin/dynddns", "dynddns", "key", DDNS),
    PeanutHull("admin/phddns", "phddns", "key", "$DDNS userType"),
    Comexe("admin/cmxddns", "cmxddns", "key", DDNS),
    CustomDdns("admin/customddns", "customddns", "key", DDNS),
    Limits(
        "admin/qos", "rule", "key",
        "name if_ping if_pong source_type network ip_group rate_max rate_max_mate mode time comment position enable " +
            "ip_type t_ping_label t_pong_label",
    ),
    Addresses("admin/ipgroup", "ipscope_reservation", "key", "flag name type scope scope_mask comment"),
    Groups("admin/ipgroup", "ipgroup_reservation", "key", "flag name rule_scope comment"),
    Rules(
        "admin/access_ctl", "acl_inner", "key",
        "name policy service iptype zone is_src dst_domain is_dst src dest srcIf destIf ssid_src ssid_dest time user t_label states " +
            "src_country src_country_group dst_country dst_country_group",
    ),
    Backups("admin/balance", "line_backup", "key", "master_iface slave_iface mode timeobj state t_master_label t_slave_label"),
    Restarts(
        "admin/reboot_schedule", "reboot_schedule", "id",
        "id name status next_execute timing_type day_of_month day_of_week hour minute",
    );

    private val fields = fields.split(" ").toSet()

    /** What the page remembers of an entry. */
    private fun known(raw: JsonObject) = JsonObject(raw.filterKeys { it in fields })

    private fun old(entry: Entry) = known(entry.raw).let { if (keepKeyInOld) it else it - setOf(key) }

    private fun keyOf(entry: Entry) = entry.raw.text(key).ifEmpty { "key-${entry.index}" }

    fun add(count: Int, new: JsonObject) = RouterClient.request("add", buildJsonObject {
        put("index", count)
        put("old", "add")
        put("new", new)
        put(key, "add")
    })

    fun edit(entry: Entry, new: JsonObject) = RouterClient.request("set", buildJsonObject {
        put("index", entry.index)
        put("old", old(entry))
        put("new", new)
        put(key, keyOf(entry))
    })

    /** A page's on/off switch sends the remembered entry back with that one field changed. */
    fun switch(entry: Entry, field: String, on: Boolean) =
        edit(entry, old(entry).with(field to if (on) "on" else "off"))

    /** Edits only the named fields and sends the rest of the remembered entry back as it was. */
    fun change(entry: Entry, changes: JsonObject) = edit(entry, JsonObject(old(entry) + changes))

    /** Asks the router to check a new WireGuard device and give it an address, without saving anything. */
    fun tryPeer(server: Entry, peer: JsonObject) = RouterClient.request("add", buildJsonObject {
        put("new", JsonObject(old(server) + mapOf("peers" to peer, "cache" to JsonPrimitive("1"))))
    })

    fun delete(entry: Entry) = RouterClient.request("delete", buildJsonObject {
        put("key", keyOf(entry))
        put("index", entry.index.toString())
        if (extra != null) put("extraKey", entry.raw.text(extra))
    })
}

private const val DDNS = "interface name passwd interval enable connState domain t_label"

/** Builds the values a page's form would send. */
object Change {
    fun reservation(old: Reservation?, mac: String, ip: String, note: String, lan: String): JsonObject {
        val form = setOf(
            "interface", "mac", "ip_bind", "ip", "dhcp_option_bind", "option60", "option66", "option138", "option150",
            "option159", "option160", "option176", "option242", "note", "enable", "bind",
        )
        // "bind" also adds the device to the firewall's IP-MAC list, which a plain reservation doesn't need.
        val base = old?.raw?.let { raw -> JsonObject(raw.filterKeys { it in form }) }
            ?: JsonObject(emptyMap()).with("bind" to "0", "dhcp_option_bind" to "off")
        return base.with(
            "interface" to lan, "mac" to normalMac(mac), "ip_bind" to "on", "ip" to ip,
            "note" to escapeNote(note.trim()), "enable" to "on",
        )
    }

    fun dhcp(old: Dhcp, enabled: Boolean, start: String, end: String, lease: String, dns1: String, dns2: String): JsonObject {
        val form = setOf(
            "default", "name", "ipaddr", "netmask", "mode", "isolation", "vlanid", "igmp_snooping", "enable", "leasetime",
            "gateway", "domain", "pri_dns", "snd_dns", "option2", "option42", "next_server", "option60", "option66",
            "option67", "option138", "option150", "option159", "option160", "option176", "option242", "option252",
            "dhcp_mode", "relay_enable", "relay_server_ipaddr",
        )
        // Form fields are always text, even where the router reported a number.
        val base = JsonObject(old.raw.filterKeys { it in form }.mapValues { (k, v) ->
            if (v is JsonPrimitive) JsonPrimitive(old.raw.text(k)) else v
        })
        val pools = old.raw.objects("ipRangePool")
        val first = (pools.firstOrNull() ?: JsonObject(emptyMap())).with("start" to start, "end" to end)
        return JsonObject(
            base.with(
                "enable" to if (enabled) "on" else "off", "leasetime" to lease, "pri_dns" to dns1, "snd_dns" to dns2,
                // The page sends the ranges as text and the options as a list.
                "ipRangePool" to JsonArray(listOf(first) + pools.drop(1)).toString(),
            ) + ("dhcp_opts" to JsonArray(old.raw.objects("dhcp_opts").map { it - setOf("id") })),
        )
    }

    fun forward(
        name: String, external: String, internal: String, ip: String, protocol: String, wans: List<String>, enabled: Boolean,
    ): JsonObject = JsonObject(
        JsonObject(emptyMap()).with(
            "name" to name, "external_port" to external, "internal_port" to internal, "ipaddr" to ip,
            "protocol" to protocol, "enable" to if (enabled) "on" else "off",
        ) + ("interface" to oneOrMany(wans)),
    )

    /** [target] is a network's name, or the address group made for one device. Speeds are in Kbps. */
    fun limit(
        old: SpeedLimit?, name: String, label: String, network: Boolean, target: String, down: Int, up: Int, shared: Boolean,
    ): JsonObject {
        val form = setOf("name", "if_ping", "if_pong", "source_type", "network", "ip_group", "time", "comment", "position", "enable", "ip_type")
        val base = old?.raw?.let { raw -> JsonObject(raw.filterKeys { it in form }) } ?: JsonObject(emptyMap()).with(
            "if_ping" to "LAN", "if_pong" to "WAN_ALL", "network" to "", "ip_group" to "IPGROUP_ANY", "time" to "Any",
            "position" to "", "enable" to "on", "ip_type" to "src",
        )
        return base.with(
            "name" to name, "comment" to escapeNote(label.take(50)), "source_type" to if (network) "network" else "ip_group",
            (if (network) "network" else "ip_group") to target,
            "rate_max" to up.toString(), "rate_max_mate" to down.toString(), "mode" to if (shared) "share" else "priv",
        )
    }

    fun address(name: String, ip: String) = JsonObject(emptyMap()).with(
        "flag" to "user", "name" to name, "type" to "range", "scope_start" to ip, "scope_end" to ip, "scope" to "$ip-$ip", "comment" to "",
    )

    fun group(name: String, addresses: List<String>, old: AddressGroup? = null) = JsonObject(
        JsonObject(emptyMap()).with("flag" to "user", "name" to name, "comment" to old?.raw?.text("comment").orEmpty()) +
            ("rule_scope" to oneOrMany(addresses)),
    )

    /** A firewall rule. [position] counts from 1, and null leaves it where it is, or last when it's new. */
    fun rule(old: Rule?, name: String, block: Boolean, zone: String, from: Side, to: Side, service: String, position: Int?): JsonObject {
        val states = listOf("new", "established", "related") + if (block) listOf("invalid") else emptyList()
        val sameKind = old != null && old.block == block
        return JsonObject(
            JsonObject(emptyMap()).with(
                "name" to name, "policy" to if (block) "DROP" else "ACCEPT", "service" to service, "iptype" to "ipv4", "zone" to zone,
                "is_src" to from.kind, "src" to if (from.network) "" else from.value, "srcIf" to if (from.network) from.value else "",
                "is_dst" to to.kind, "dest" to if (to.network) "" else to.value, "destIf" to if (to.network) to.value else "",
                "src_country" to "", "src_country_group" to "", "dst_country" to "", "dst_country_group" to "", "dst_domain" to "",
                "time" to (old?.raw?.text("time")?.ifEmpty { null } ?: "Any"), "position" to position?.toString().orEmpty(), "flag" to "1", "user" to "1",
            ) + ("states" to if (sameKind) oneOrMany(old!!.raw.list("states")) else oneOrMany(states)),
        )
    }

    fun balance(on: Boolean, steady: Boolean, shares: List<Share>, weights: List<String>): JsonObject {
        val base = JsonObject(emptyMap()).with("global_state" to if (on) "on" else "off", "special_state" to if (steady) "on" else "off")
        // The page leaves the shares out when it turns balancing off.
        if (!on) return base
        return JsonObject(base + ("weights" to JsonArray(shares.mapIndexed { i, s -> s.raw.with("weight" to weights[i]) })))
    }

    fun backup(old: Backup?, primary: List<String>, backup: String, anyDown: Boolean) = JsonObject(
        JsonObject(emptyMap()).with(
            "state" to if (old?.enabled != false) "on" else "off", "slave_iface" to backup,
            "mode" to if (anyDown) "fault_one" else "fault_all", "timeobj" to "Any",
        ) + ("master_iface" to oneOrMany(primary)),
    )

    fun upnp(on: Boolean, networks: List<String>, wans: List<String>) = JsonObject(
        mapOf("server_iface" to oneOrMany(networks), "external_iface" to oneOrMany(wans), "state" to JsonPrimitive(if (on) "on" else "off")),
    )

    fun restart(old: Restart?, name: String, every: Every, day: Int, hour: Int, minute: Int) = JsonObject(emptyMap()).with(
        "name" to name, "status" to if (old?.enabled != false) "on" else "off", "timing_type" to every.code,
        "day_of_month" to if (every == Every.Month) day.toString() else "",
        "day_of_week" to if (every == Every.Week) day.toString() else "",
        "hour" to hour.toString(), "minute" to minute.toString(),
    )
}

/** The router's filter only takes names made of letters, digits and _, and each one just once. */
fun blockName(device: String, taken: Collection<String>): String {
    val base = device.replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_').take(40).ifEmpty { "Device" }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
}

/** How the app's name for a device is written on the router: letters, digits, - and _ only. */
fun routerNote(name: String): String {
    if (name.isBlank()) return ""
    return name.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(50).ifEmpty { "Device" }
}

/** Comments use JavaScript's old `escape()` format, such as `Tapo%20C210` or `%u20B9`. */
fun escapeNote(text: String): String = buildString {
    for (c in text) when {
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "@*_+-./" -> append(c)
        c.code < 256 -> append("%%%02X".format(c.code))
        else -> append("%%u%04X".format(c.code))
    }
}

fun unescapeNote(text: String): String =
    Regex("%u([0-9A-Fa-f]{4})|%([0-9A-Fa-f]{2})").replace(text) { m ->
        (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt(16).toChar().toString()
    }
