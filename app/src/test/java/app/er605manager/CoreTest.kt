package app.er605manager

import app.er605manager.core.*
import java.math.BigInteger
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test fun passwordIsZeroFilledOnTheRight() {
        val p = BigInteger.probablePrime(512, java.util.Random(1))
        val q = BigInteger.probablePrime(512, java.util.Random(2))
        val n = p * q
        val d = BigInteger("65537").modInverse((p - BigInteger.ONE) * (q - BigInteger.ONE))
        val sent = RouterClient.encrypt("pa\$s wörd_123", n.toString(16), "10001")
        val width = (n.bitLength() + 7) / 8
        assertEquals(width * 2, sent.length)
        val plain = BigInteger(sent, 16).modPow(d, n).toString(16).padStart(width * 2, '0')
        val expected = "pa\$s wörd_123".toByteArray().joinToString("") { "%02x".format(it) }
        assertEquals(expected.padEnd(width * 2, '0'), plain)
    }

    @Test fun emptyListsArriveAsObjects() {
        assertTrue(Parse.forwards(json("{}")).isEmpty())
        assertTrue(Parse.ddns(DdnsService.Custom, null).isEmpty())
    }

    @Test fun devicesMergeLeasesAndReservations() {
        val saved = Parse.reservations(json("""[{"id":"4","mac":"02-00-00-00-00-01","ip":"192.168.1.9","note":"Tapo%20C210","interface":"LAN2","enable":"on"},
            {"id":"5","mac":"02-00-00-00-00-02","ip":"192.168.1.8","note":"Plug","interface":"LAN2","enable":"on"}]"""))
        val lans = listOf(Lan("LAN1", "LAN", "192.168.0.1", "255.255.255.0"), Lan("LAN2", "IoT", "192.168.1.1", "255.255.255.0"))
        val list = Parse.devices(json("""[{"macaddr":"02:00:00:00:00:01","name":"cam","ipaddr":"192.168.1.9","leasetime":"1:21:35"},
            {"macaddr":"02-00-00-00-00-03","name":"","ipaddr":"192.168.0.7","leasetime":"0:3:11"}]"""), saved, lans)
        assertEquals(listOf("Unnamed device", "Tapo C210", "Plug"), list.map { it.name })
        assertEquals(listOf("LAN", "IoT", "IoT"), list.map { it.lan?.label })
        assertEquals("1 h 21 min", list[1].leaseLeft)
        assertNull(list[2].leaseLeft)
    }

    @Test fun dhcpIsSentAsTheRouterPageDoes() {
        val old = Parse.dhcp(json("""[{"name":"A"},{"cid":2,"default":0,"name":"IoT","vlanid":"2","enable":"on","leasetime":"120","maxleases":1024,
            "allowInternetAccess":"on","isolation":"on","pri_dns":"1.1.1.1","snd_dns":"1.0.0.1","dhcp_opts":{},
            "ipRangePool":[{"start":"192.168.1.50","end":"192.168.1.99"},{"start":"192.168.1.150","end":"192.168.1.199"}]}]"""))[1]
        val new = Change.dhcp(old, true, "192.168.1.60", "192.168.1.90", "240", "9.9.9.9", "")
        assertEquals(json("""{"default":"0","name":"IoT","vlanid":"2","enable":"on","leasetime":"240","isolation":"on","pri_dns":"9.9.9.9","snd_dns":"",
            "ipRangePool":"[{\"start\":\"192.168.1.60\",\"end\":\"192.168.1.90\"},{\"start\":\"192.168.1.150\",\"end\":\"192.168.1.199\"}]","dhcp_opts":[]}"""), new)
        val sent = Grid.Lans.edit(old, new)
        val params = sent["params"].asObject()
        assertEquals("set", sent.text("method"))
        assertEquals(1, params["index"]!!.jsonPrimitive.int)
        assertEquals("2", params.text("vlanid"))
        // The page remembers neither of these two, but does keep the key.
        assertEquals(old.raw - setOf("maxleases", "allowInternetAccess"), params["old"])
    }

    @Test fun reservationRequestsMatchTheRouterPage() {
        val new = Change.reservation(null, "aa:bb:cc:11:22:33", "192.168.0.32", " desk phone ", "LAN1")
        assertEquals(json("""{"method":"add","params":{"index":3,"old":"add","id":"add","new":{"bind":"0","ip_bind":"on","dhcp_option_bind":"off",
            "mac":"AA-BB-CC-11-22-33","ip":"192.168.0.32","note":"desk%20phone","interface":"LAN1","enable":"on"}}}"""),
            Grid.Reservations.add(3, new))
        val entry = Parse.reservations(json("""[{"id":"7","mac":"AA-BB-CC-11-22-33","interface":"LAN2","bind":"1","x":"y"}]"""))[0]
        assertEquals(json("""{"method":"delete","params":{"key":"7","index":"0","extraKey":"LAN2"}}"""), Grid.Reservations.delete(entry))
        val edit = Grid.Reservations.edit(entry, Change.reservation(entry, entry.mac, "192.168.1.3", "", "LAN2"))["params"].asObject()
        assertEquals(json("""{"mac":"AA-BB-CC-11-22-33","interface":"LAN2","bind":"1"}"""), edit["old"])
        assertEquals("7", edit.text("id"))
        assertEquals("1", edit["new"].asObject().text("bind"))
        assertFalse("id" in edit["new"].asObject())
    }

    @Test fun switchesSendTheWholeEntryBack() {
        val rule = Parse.forwards(json("""[{},{"name":"Web","interface":["WAN1"],"t_label":["WAN1"],"enable":"on",".anonymous":true}]"""))[1]
        assertEquals(json("""{"method":"set","params":{"index":1,"key":"key-1",
            "old":{"name":"Web","interface":["WAN1"],"t_label":["WAN1"],"enable":"on"},
            "new":{"name":"Web","interface":["WAN1"],"t_label":["WAN1"],"enable":"off"}}}"""), Grid.Forwards.switch(rule, "enable", false))
    }

    @Test fun oneWanIsTextAndSeveralAreAList() {
        fun wans(vararg w: String) = Change.forward("a", "1", "1", "192.168.0.2", "ALL", w.toList(), true)["interface"]
        assertEquals(JsonPrimitive("WAN1"), wans("WAN1"))
        assertEquals(json("""["WAN1","WAN2"]"""), wans("WAN1", "WAN2"))
    }

    @Test fun tunnelsFindTheirServerById() {
        val servers = json("""[{"sid":"5","vpn_type":"l2tp"},{"sid":"6","vpn_type":"wireguard"}]""")
        assertEquals(1, Parse.tunnels(json("""[{"sid":"6","name":"Home"}]"""), servers)[0].server?.index)
        assertNull(Parse.tunnels(json("""[{"sid":"5"}]"""), servers)[0].server)
        assertNull(Parse.tunnels(json("""[{"sid":"6"}]"""), null)[0].server)
    }

    private val vpn = """[{"sid":"6","vpn_type":"wireguard","name":"Home","bindif":"WAN2","mtu":"1420","ip_pool":"10.1.0.0/24",
        "local_ipaddr":"10.1.0.1","networktype":"local_network","local_network":"LAN","listen_port_wireguard":"51820",
        "public_key":"${"S".repeat(44)}",".type":"server","peers":[
        {"id":"2","sid":"7","client_name":"A","localIp":"10.1.0.2","index":"1","private_key":"${"P".repeat(44)}","preshared_key":""},
        {"id":"3","sid":"8","client_name":"B","localIp":"10.1.0.4","index":"2"}]}]"""

    @Test fun addingADeviceKeepsTheOthers() {
        val server = WireGuard.server(json(vpn), "6")!!
        val draft = WireGuard.draft(server, "C", json("""{"public_key":"x","private_key":"y"}""") as JsonObject)
        assertEquals(setOf("sid", "client_name", "type", "public_key", "private_key", "status", "index"), draft.keys)
        val trial = Grid.VpnServers.tryPeer(server, draft)["params"].asObject()
        assertEquals(setOf("new"), trial.keys)
        assertEquals("1", trial["new"].asObject().text("cache"))
        val made = WireGuard.complete(server, draft, json("""{"peers":{"id":"9","localIp":"10.1.0.9"}}"""))
        assertEquals("10.1.0.9", made.text("localIp"))
        assertEquals("10.1.0.3", WireGuard.complete(server, draft, null).text("localIp"))
        val sent = Grid.VpnServers.change(server, WireGuard.peers(server.raw.objects("peers") + made))["params"].asObject()
        val new = sent["new"].asObject()
        assertEquals(listOf("A", "B", "C"), new.objects("peers").map { it.text("client_name") })
        assertEquals(listOf("0", "1", "2"), new.objects("peers").map { it.text("index") })
        assertTrue(new.objects("peers").none { "id" in it })
        assertEquals(sent["old"].asObject() - setOf("peers"), new - setOf("peers"))
        assertFalse(".type" in new)
    }

    @Test fun deviceSettingsMatchTheServer() {
        val server = WireGuard.server(json(vpn), "6")!!
        val lans = listOf(Lan("LAN1", "LAN", "192.168.0.1", "255.255.255.0"), Lan("LAN2", "IoT", "192.168.1.1", "255.255.255.0"))
        val networks = WireGuard.networks(server, lans)
        assertEquals(listOf("10.1.0.0/24", "192.168.0.0/24"), networks)
        assertEquals("""
            [Interface]
            PrivateKey = ${"P".repeat(44)}
            Address = 10.1.0.2/32
            MTU = 1420

            [Peer]
            PublicKey = ${"S".repeat(44)}
            AllowedIPs = 10.1.0.0/24, 192.168.0.0/24
            Endpoint = home.example.com:51820
            PersistentKeepalive = 25
        """.trimIndent() + "\n", WireGuard.config(server, "7", "home.example.com", false, networks, "1.1.1.1"))
        assertTrue("DNS = 1.1.1.1" in WireGuard.config(server, "7", "h", true, networks, "1.1.1.1")!!)
        assertNull(WireGuard.config(server, "8", "h", false, networks, ""))
        assertTrue(isPrivate("100.70.1.1"))
        assertFalse(isPrivate("203.0.113.5"))
        assertFalse(isPrivate("home.example.com"))
    }

    @Test fun newFormsMatchTheRouterPages() {
        assertEquals(json("""{"flag":"user","name":"n","type":"range","scope_start":"192.168.0.9","scope_end":"192.168.0.9",
            "scope":"192.168.0.9-192.168.0.9","comment":""}"""), Change.address("n", "192.168.0.9"))
        val limit = Change.limit(null, "n", "My TV", false, "g", 2500, NO_LIMIT, true)
        assertEquals("2500 1000000 g ip_group My%20TV WAN_ALL", listOf("rate_max_mate", "rate_max", "ip_group", "source_type", "comment", "if_pong").joinToString(" ") { limit.text(it) })
        val shares = listOf(Share(json("""{"wan_id":"1","name":"WAN1","weight":"1"}""") as JsonObject, "WAN1", "1"))
        assertEquals(json("""{"global_state":"on","special_state":"off","weights":[{"wan_id":"1","name":"WAN1","weight":"3"}]}"""), Change.balance(true, false, shares, listOf("3")))
        assertEquals(json("""{"global_state":"off","special_state":"on"}"""), Change.balance(false, true, shares, listOf("3")))
        assertEquals(json("""{"server_iface":"LAN1","external_iface":["WAN1","WAN2"],"state":"on"}"""), Change.upnp(true, listOf("LAN1"), listOf("WAN1", "WAN2")))
        assertEquals(json("""{"name":"r","status":"on","timing_type":"3","day_of_month":"14","day_of_week":"","hour":"4","minute":"0"}"""), Change.restart(null, "r", Every.Month, 14, 4, 0))
    }

    @Test fun namesAndLeasesForTheRouter() {
        assertEquals(listOf("Front_door", "Pi-NAS", "TV_2_nd", "Device", ""), listOf("Front door ₹", "Pi-NAS", " TV (2)nd ", "टीवी", " ").map(::routerNote))
        val old = Parse.reservations(json("""[{"id":"7","mac":"02-00-00-00-00-01","ip":"192.168.0.9","note":"Plug","enable":"off","bind":"1"}]"""))[0]
        val sent = Grid.Reservations.change(old, json("""{"note":"Lamp"}""") as JsonObject)["params"].asObject()["new"].asObject()
        assertEquals("Lamp off 1 192.168.0.9", listOf("note", "enable", "bind", "ip").joinToString(" ") { sent.text(it) })

        val lan = Lan("LAN1", "LAN", "192.168.0.1", "255.255.255.0")
        val devices = Parse.devices(json("""[{"macaddr":"02-00-00-00-00-01","ipaddr":"192.168.0.9","leasetime":"15:0:35"},
            {"macaddr":"02-00-00-00-00-02","ipaddr":"192.168.0.8","leasetime":"25:0:0"},{"macaddr":"02-00-00-00-00-03","ipaddr":"192.168.0.7","leasetime":"Permanent"}]"""), emptyList(), listOf(lan))
        val state = UiState(devicesAt = 100_000_000, dhcp = Parse.dhcp(json("""[{"name":"LAN","ipaddr":"192.168.0.1","leasetime":"1440"}]""")))
        assertEquals(mapOf("9" to 100_000_000L - (9 * 3600 - 35) * 1000L, "8" to null, "7" to null), devices.associate { it.ip.last().toString() to state.leaseBegan(it) })
        assertEquals("15 h", devices.first { it.ip.endsWith("9") }.leaseLeft)
        assertEquals(1440L, state.leaseMinutes(devices[0]))
    }

    @Test fun savesTheRouterNameWhenItDiffers() {
        fun device(shown: String, note: String, inApp: Boolean = true) = Device(
            shown, "192.168.1.36", "02-00-00-00-00-01", null, "1 h",
            Parse.reservations(json("""[{"id":"7","mac":"02-00-00-00-00-01","ip":"192.168.1.36","note":"$note"}]"""))[0], routerName = note.takeIf { inApp },
        )
        assertEquals("Front_4_Switch", device("Front 4 Switch", "Front%204%20Switch").noteFor("Front 4 Switch"))
        assertEquals("Front_4_Switch", device("Front 4 Switch", "wlan0").noteFor("Front 4 Switch"))
        assertEquals("Front_4_Switch", device("Front 4 Switch", "").noteFor("Front 4 Switch"))
        assertNull(device("Front 4 Switch", "Front_4_Switch").noteFor("Front 4 Switch"))
        assertNull(device("Front 4 Switch", "wlan0").noteFor(""))
        assertNull(device("Tapo C210", "Tapo%20C210", inApp = false).noteFor("Tapo C210"))
        assertEquals("Gate", device("Tapo C210", "Tapo%20C210", inApp = false).noteFor("Gate"))
        assertNull(device("Gate", "Tapo%20C210").noteFor("Tapo C210"))
        assertNull(device("Gate", "wlan0").copy(reservation = null).noteFor("Gate 2"))
    }

    @Test fun speedsConvertBothWays() {
        assertEquals(2500, kbps("2.5"))
        assertEquals("2.5", mbps(2500))
        assertEquals("100", mbps(100_000))
        assertEquals("1000", mbps(NO_LIMIT))
        assertEquals(NO_LIMIT, kbps("1000"))
        assertEquals(NO_LIMIT, kbps(""))
        assertNull(Check.speed("50"))
        for (bad in listOf("0", "-1", "0.01", "2000", "x")) assertNotNull(bad, Check.speed(bad))
    }

    @Test fun notesSurviveTheRoundTrip() {
        assertEquals("Tapo%20C210", escapeNote("Tapo C210"))
        assertEquals("%u20B9%E9a+b", escapeNote("₹éa+b"))
        for (text in listOf("Tapo C210", "₹é 100% +/@", "")) assertEquals(text, unescapeNote(escapeNote(text)))
    }

    private val mine = Hardware("ER605", "2.30")
    private val files = "https://static.tp-link.com/upload/firmware/2026/202612/20261214/"

    @Test fun hardwareNamesAreExact() {
        assertEquals(mine, Hardware.of("ER605 v2.30"))
        assertEquals("https://support.omadanetworks.com/en/download/firmware/er605/v2.30/", mine.page(Site.of("us")))
        assertEquals("https://support.omadanetworks.com/in/download/firmware/er605/v2.30/", mine.page(Site.of("IN")))
        for (bad in listOf("ER605 v2.30/../../x", "../x", "", "ER605")) assertNull(bad, Hardware.of(bad))
    }

    @Test fun newestFirmwareIsForThisHardwareOnly() {
        val page = """<h3>ER605(UN)_V2.30_2.4.5 Build 20260721</h3> <a>ER605(UN) _V2.30_2.4.4 Build 20260630</a>
            <p>ER605(UN)_V2.30_2.4.11&nbsp;Build 20261112</p> <p>ER605(UN)_V2.30_2.4.3_Build 20260512</p>
            <p>ER605(UN)_V2.36_2.9.0 Build 20270101</p> <p>ER706W(UN)_V2.30_9.0.0 Build 20270101</p>
            <a href="${files}ER605(UN)_V2_2.4.11 Build 20261112.zip">x</a><a href="${files}ER605(UN)_V2_2.4.11 Build 20261112.zip">y</a>
            <a href="${files}ER605(UN)  _v2.0_2.4.5 Build 20260721.zip">z</a>"""
        val newest = FirmwareSource.newest(page, mine)!!
        assertEquals(Firmware("2.4.11", 20261112), newest.firmware)
        assertEquals("UN", newest.region)
        assertEquals("${files}ER605(UN)_V2_2.4.11%20Build%2020261112.zip", newest.url)
        val installed = Firmware.installed("2.4.5 Build 20260721 Rel.81048")!!
        assertTrue(newest.firmware > installed)
        assertTrue(Firmware("2.4.5", 20260722) > installed)
        assertNull(FirmwareSource.newest(page, Hardware("ER605", "2.3")))
        assertNull(FirmwareSource.newest("<html></html>", mine))
    }

    @Test fun releaseNotesAreReadFromThePage() {
        val page = """<script>var a = "Release Note";</script><h2>Latest Version</h2><h3>ER605(UN)_V2.30_2.4.11 Build 20261112</h3>
            <p><b>Minimum FW Version for Update:</b> 2.1.2</p><a href="x">Download</a><h2>Release Note</h2>
            <div><p>Version Info</p><p>1. Something</p><p>a) ER605 V2.30</p><p><strong>New Features:</strong></p><p>1. Finds&nbsp;odd events</p>
            <p>Bug Fixed</p><p>1. A &amp; B<br/>2. It&#39;s <b>stable</b></p></div><a>Read More</a>
            <h2>Historical Versions</h2><h3>ER605(UN)_V2.30_2.4.10 Build 20260916</h3><a>Release Note</a>"""
        val release = FirmwareSource.newest(page, mine)!!
        assertEquals(listOf("New Features" to listOf("Finds odd events"), "Bug Fixed" to listOf("A & B", "It's stable")), release.notes)
        assertEquals("Minimum FW Version for Update: 2.1.2", release.minimum)
        // Notes for another version, or a page laid out differently, must not be shown as this one's.
        val other = page.replaceFirst("2.4.11 Build 20261112", "2.4.9 Build 20260101")
        assertEquals("2.4.10", FirmwareSource.newest(other, mine)!!.firmware.version)
        assertTrue(FirmwareSource.newest(other, mine)!!.notes.isEmpty())
        assertTrue(FirmwareSource.newest("ER605(UN)_V2.30_2.4.11 Build 20261112", mine)!!.notes.isEmpty())
    }

    @Test fun onlyAnExactDownloadIsOffered() {
        fun url(vararg links: String, title: String = "ER605(UN)_V2.30_2.4.11 Build 20261112") =
            FirmwareSource.newest(title + links.joinToString("") { "<a href=\"$it\">" }, mine)!!.url
        val right = "ER605(UN)_V2_2.4.11%20Build%2020261112.zip"
        assertEquals(files + right, url(files + right))
        assertEquals(files + right.replace("V2_", "V2.30_"), url(files + right.replace("V2_", "V2.30_")))
        for (wrong in listOf(
            "ER605(IN)_V2_2.4.11%20Build%2020261112.zip", "ER605(UN)_V1_2.4.11%20Build%2020261112.zip",
            "ER605(UN)_V2.36_2.4.11%20Build%2020261112.zip", "ER605(UN)_V2_2.4.10%20Build%2020261112.zip",
            "ER605(UN)_V2_2.4.11%20Build%2020261111.zip", "ER605W(UN)_V2_2.4.11%20Build%2020261112.zip",
            "ER605(UN)_V20_2.4.11%20Build%2020261112.zip",
        )) assertNull(wrong, url(files + wrong))
        assertNull(url("https://static.tp-link.com.example.com/$right"))
        assertNull(url("http://static.tp-link.com/$right"))
        // Two different files, or two regions, leave it unclear which is right.
        assertNull(url(files + right, "https://static.tp-link.com/other/$right"))
        assertNull(url(files + right, title = "ER605(UN)_V2.30_2.4.11 Build 20261112 ER605(IN)_V2.30_2.4.11 Build 20261112"))
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        java.util.zip.ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(java.util.zip.ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
    }.toByteArray()

    private val wanted = Release(Firmware("2.4.10", 20260916), "UN", null)
    private val realName = "ER605_un_2.4.10_20260916-rel63334_common_v2_up_2026-09-16_10.41.13.bin"

    /** Laid out like the real 2.4.10 file: markers, and the size at 0x24. */
    private fun firmware(size: Int = FirmwareSource.MIN_SIZE + 13, recorded: Int = size): ByteArray =
        java.nio.ByteBuffer.allocate(size).putInt(0, 0xA5A5A5A5.toInt()).putInt(0x14, 0x5A5A5A5A).putInt(0x24, recorded).array()

    private fun refused(zip: ByteArray): String {
        try {
            FirmwareSource.unpack(zip, wanted, mine)
        } catch (e: FirmwareProblem) {
            return e.message!!
        }
        throw AssertionError("The file was accepted")
    }

    @Test fun onlyTheRightFirmwareFileIsAccepted() {
        val good = firmware()
        assertArrayEquals(good, FirmwareSource.unpack(zip(realName to good, "GPL License Terms.pdf" to ByteArray(9)), wanted, mine))
        for (wrong in listOf(
            realName.replace("ER605", "ER7206"), realName.replace("ER605", "ER605W"), realName.replace("_un_", "_in_"),
            realName.replace("2.4.10_", "2.4.11_"), realName.replace("20260916-", "20260917-"),
            realName.replace("_v2_", "_v1_"), realName.replace("_v2_", "_v20_"), "firmware.bin",
        )) assertTrue(wrong, refused(zip(wrong to good)).contains("doesn't match"))
        val v1 = Hardware("ER605", "1.20")
        assertThrows(FirmwareProblem::class.java) { FirmwareSource.unpack(zip(realName to good), wanted, v1) }

        assertTrue(refused(zip(realName to good, "y.bin" to good)).contains("more than one"))
        assertTrue(refused(zip(realName to firmware(recorded = 123))).contains("complete"))
        assertTrue(refused(zip(realName to ByteArray(good.size))).contains("complete"))
        assertTrue(refused(zip(realName to firmware(size = 1000))).contains("complete"))
        assertTrue(refused(zip("readme.txt" to ByteArray(100))).contains("no firmware"))
        assertTrue(refused(ByteArray(5000)).contains("no firmware"))
    }

    @Test fun damagedDownloadsAreRefused() {
        val good = firmware()
        for (i in 0x1000 until 3_000_000) good[i] = (i * 31 + i / 7).toByte()
        val whole = zip(realName to good)
        assertTrue(refused(whole.copyOf(whole.size / 2)).contains("damaged"))
        val flipped = whole.clone().also { it[whole.size / 3] = (it[whole.size / 3] + 1).toByte() }
        assertTrue(refused(flipped).contains("damaged"))
    }

    private fun optics(rx: Int, more: String = "") = json("""{"ponType":"GPON","status":"0","transceiverTemperature":"8707","supplyVottage":"3228",
        "biasCurrent":"6222","TXPower":"17654","RXPower":"$rx","ponMode":"EPON","xponStatus":"registered"$more}""") as JsonObject

    @Test fun ontValuesMatchItsOwnPage() {
        val r = OntReading.parse(
            optics(11), json("""{"upTime":"744140","modelName":"XZ000-G7"}""") as JsonObject,
            json("""{"total":"24360","free":"13620"}""") as JsonObject, json("""{"CPUUsage":"76"}""") as JsonObject,
        )
        assertEquals(listOf("-29.59", "2.47", "34.40", "3.228", "12.44"), listOf("%.2f".format(r.rx), "%.2f".format(r.tx), "%.2f".format(r.temperature), "%.3f".format(r.volts), "%.2f".format(r.bias)))
        assertEquals(listOf("EPON", "Registered", 44, 76), listOf(r.type, r.status, r.memory, r.cpu))
        val none = JsonObject(emptyMap())
        fun signal(rx: Int) = OntReading.parse(optics(rx), none, none, none).signal
        assertEquals(listOf(Signal.None, Signal.Low, Signal.Weak, Signal.Good, Signal.Strong), listOf(0, 11, 21, 50, 9000).map(::signal))
    }

    @Test fun firewallRulesMatchTheRouterPage() {
        val f = Parse.firewall(json("""[{"iptype":"ipv4","zone":["LAN"],"flag":"1","policy":"DROP","src":"IPGROUP_ADMIN_REV","time":"Any","dest":"IPGROUP_ONT",
            "v6flag":"0","is_dst":"ipgroup","user":"1","is_src":"ipgroup","dst_domain":{},"service":"ALL","name":"ONT","srcIf":"","destIf":"","t_label":["LAN"],
            "states":["new","established","invalid","related"]},{"name":"Six","iptype":"ipv6","zone":["VNET"],"policy":"ACCEPT","user":"1"}]"""),
            json("""[{"flag":"system","name":"IPGROUP_ANY","rule_scope":["IP_ANY"]},{"flag":"user","name":"IPGROUP_ADMIN","rule_scope":["PC"],"comment":"x"}]"""),
            json("""[{"name":"PC","type":"range","scope":"192.168.0.6-192.168.0.6"},{"name":"Net","type":"mask","scope_mask":"192.168.0.0/24"}]"""), null)
        assertEquals(listOf(true, false), f.rules.map { it.editable })
        assertEquals(listOf("192.168.0.6", null), f.addresses.map { it.ip })
        assertEquals(listOf(true, false), f.groups.map { it.system })
        val r = f.rules[0]
        assertEquals("Everyone except IPGROUP_ADMIN", UiState().sideName(r.from))
        assertEquals("Everyone except the router", UiState().sideName(Side("ipgroup", "Me_REV")))
        val new = Change.rule(r, "ONT", true, "LAN", r.from, r.to, "ALL", null)
        assertEquals(json("""["new","established","invalid","related"]"""), new["states"])
        assertEquals("LAN|IPGROUP_ADMIN_REV|IPGROUP_ONT||1", listOf("zone", "src", "dest", "position", "flag").joinToString("|") { new.text(it) })
        assertFalse("flag" in Grid.Rules.edit(r, new)["params"].asObject()["old"].asObject())
        val network = Change.rule(null, "n", false, "VNET", Side("network", "IoT"), Side("ipgroup", "Me"), "ALL", 1)
        assertEquals("|IoT|Me||1", listOf("src", "srcIf", "dest", "destIf", "position").joinToString("|") { network.text(it) })
        assertEquals(json("""["new","established","related"]"""), network["states"])
        assertEquals(json("""{"flag":"user","name":"IPGROUP_ADMIN","comment":"x","rule_scope":["PC","ip_1"]}"""), Change.group("IPGROUP_ADMIN", listOf("PC", "ip_1"), f.groups[1]))
        fun risky(zone: String, to: String, block: Boolean = true) = Rule.risky(block, listOf(zone), Side("ipgroup", to))
        assertEquals(listOf(true, true, true, false, false, false, false), listOf(risky("VNET", "Me"), risky("ALL", "Any"), risky("VNET", "X_REV"),
            risky("LAN", "Any"), risky("VNET", "X"), risky("VNET", "Me", false), risky("VNET", "Me_REV")))
    }

    @Test fun wholeNetworkGroupsAreReadOnly() {
        val none = JsonObject(emptyMap())
        val scopes = mapOf("Mask" to "192.168.1.0/24", "Long" to "192.168.1.0/255.255.255.0", "Most" to "192.168.1.2-192.168.1.254", "Few" to "192.168.1.10-192.168.1.20",
            "One" to "192.168.1.9-192.168.1.9", "Onts" to "192.168.10.1-192.168.11.1", "Odd" to "")
        val lans = listOf(Lan("LAN1", "LAN", "192.168.0.1", "255.255.255.0"), Lan("LAN2", "IoT", "192.168.1.1", "255.255.255.0"))
        val state = UiState(
            home = Home(emptyList(), lans, 0, 0, emptyList(), 0, emptyList()),
            firewall = Firewall(emptyList(), emptyList(), scopes.entries.mapIndexed { i, (name, scope) -> Address(none, i, name, scope) }, emptyList()),
        )
        fun locked(name: String, vararg members: String, system: Boolean = false) = state.readOnly(AddressGroup(none, 0, name, members.toList(), system))
        for (whole in listOf("Mask", "Long", "Most")) assertTrue(whole, locked("G", whole))
        for (part in listOf("Few", "One", "Onts", "Odd")) assertFalse(part, locked("G", part))
        assertTrue(locked("IPGROUP_IOT", "Odd"))
        assertFalse(locked("IPGROUP_IOT", "One"))
        assertFalse(locked("IPGROUP_ADMIN", "One", "Mask"))
        assertTrue(locked("G", "One", system = true))
        assertFalse(locked("G"))
    }

    @Test fun wanNamesShowEverywhere() {
        val wans = listOf("WAN1" to "WAN1", "WAN2" to "WAN/LAN2", "WAN3" to "WAN/LAN3")
            .map { (id, label) -> Wan(id, label, true, true, "", "", "", "", emptyList(), "") }
        val home = Home(wans, emptyList(), 0, 0, emptyList(), 0, emptyList()).named(mapOf("WAN2" to "BSNL", "WAN3" to "Backup line"))
        assertEquals(listOf("WAN1", "BSNL", "Backup line"), home.wans.map { it.label })
        assertEquals(listOf("WAN1", "WAN/LAN2", "WAN/LAN3"), home.named(emptyMap()).wans.map { it.label })
        val none = JsonObject(emptyMap())
        val state = UiState(home = home, balance = Balance(
            true, true, listOf(Share(none, "WAN1", "1"), Share(none, "WAN/LAN3", "1")),
            listOf(Backup(none, 0, listOf("WAN2", "WAN3"), "WAN/LAN2 and WAN/LAN3", "WAN1", "WAN1", "fault_all", true)), listOf("WAN2" to "WAN/LAN2"),
        ))
        val b = state.namedBalance!!
        assertEquals(listOf("WAN1", "Backup line"), b.shares.map { it.name })
        assertEquals("BSNL and Backup line", b.backups[0].primaryLabel)
        assertEquals(listOf("WAN2" to "BSNL"), b.lines)
    }

    @Test fun farAwayOntsStayHidden() {
        val ont = OntState(OntSetup("192.168.10.1", false), problem = "x")
        assertNotNull(UiState(ontOn = true, onts = mapOf("WAN1" to ont)).ontOf("WAN1"))
        assertNull(UiState(ontOn = true, onts = mapOf("WAN1" to ont.copy(away = true))).ontOf("WAN1"))
        assertNull(UiState(ontOn = false, onts = mapOf("WAN1" to ont)).ontOf("WAN1"))
        assertNull(UiState(ontOn = true, onts = mapOf("WAN1" to ont.copy(problem = null))).ontOf("WAN1"))
    }

    @Test fun ontHistoryKeepsChanges() {
        var h = OntReading.remember(emptyList(), 1000, 50)
        h = OntReading.remember(h, 1300, 11)
        assertEquals(listOf(50), h.map { it.raw })
        h = OntReading.remember(h, 1700, 11)
        h = OntReading.remember(h, 2400, 11)
        assertEquals(listOf(50, 11), h.map { it.raw })
        assertEquals(3, OntReading.remember(h, 6000, 11).size)
        assertEquals(500, OntReading.remember(List(500) { RxPoint(it * 5000L, 11) }, 9_000_000, 12).size)
    }

    @Test fun ontPasswordsGoOnlyToPrivateAddresses() {
        assertNull(OntClient.problem("192.168.10.1"))
        for (bad in listOf("", "8.8.8.8", "example.com", "192.168.10", "192.168.10.1:0", "192.168.10.1:x")) assertNotNull(bad, OntClient.problem(bad))
        assertEquals("a%20b!@&%22%23%E2%82%B9%0D%0A", OntClient.escape("a b!@&\"#₹\r\n"))
    }

    @Test fun signingOutKeepsTheAppsOwnSettings() {
        val before = UiState(names = mapOf("a" to "b"), icons = mapOf("a" to "Phone"), lockOn = true, locked = true, ontOn = true, reservations = listOf(Reservation(JsonObject(emptyMap()), 0, "1", "a", "1.1.1.1", "", "", true)))
        val after = before.signedOut("x")
        assertEquals(listOf(before.names, before.icons, true, true, true, "x"), listOf(after.names, after.icons, after.lockOn, after.locked, after.ontOn, after.error))
        assertTrue(after.reservations.isEmpty())
    }

    @Test fun usageIsReadAndCovered() {
        fun lan(label: String, ip: String) = Lan(label, label, ip, "255.255.255.0")
        val lans = listOf(lan("LAN", "192.168.0.1"), lan("IoT", "192.168.1.1"))
        assertEquals("192.168.0.0" to "255.255.254.0", rangeOf(lans))
        assertEquals("192.168.0.0" to "255.255.255.0", rangeOf(lans.take(1)))
        assertEquals("192.168.0.0" to "255.255.0.0", rangeOf(lans + lan("Guest", "192.168.200.1")))
        assertEquals("192.168.0.0" to "255.255.255.0", rangeOf(lans + lan("Lab", "10.0.0.1")))
        val rows = json("""[{"addr":"192.168.0.6","rx_bps":"9216","tx_bps":210,"rx_bytes":"3000000000","tx_bytes":"1000"},
            {"addr":"192.168.0.6","rx_bps":"9216","tx_bps":210,"rx_bytes":"3000000000","tx_bytes":"1000"},
            {"addr":"192.168.1.55","rx_bps":"---","tx_bps":"---","rx_bytes":"2502"},{"addr":"192.168.0.1"},{"addr":"8.8.8.8"}]""")
        assertEquals(listOf(Usage("192.168.0.6", 9216, 210, 3000001000), Usage("192.168.1.55", 0, 0, 2502)), Parse.usage(rows, lans))
        assertEquals(emptyList<Usage>(), Parse.usage(json("{}"), lans))
        assertEquals(listOf("6 KB/s", "9.0 MB/s"), listOf(rate(6), rate(9216)))
        assertEquals(listOf("2 KB", "455 MB", "2.50 GB"), listOf(dataSize(2502), dataSize(477_000_000), dataSize(2_684_354_560)))
        val limits = Parse.limits(json("""{"qos_enable":"on"}"""), json("""[{"name":"mine","source_type":"network","network":["LAN"],"enable":"off"},
            {"name":"usage_IoT","source_type":"network","network":"IoT","enable":"on"}]"""))
        assertEquals(listOf("LAN"), limits.uncovered(lans).map { it.label })
        assertEquals(listOf("mine"), limits.own.map { it.name })
        val state = UiState(home = Home(emptyList(), lans, 0, 0, emptyList(), 0, emptyList()), limits = limits, counting = Counting(true, "", ""))
        assertFalse(state.usageOn)
        assertTrue(state.usagePartly)
        assertTrue(state.copy(home = state.home!!.copy(lans = lans.drop(1))).usageOn)
    }

    @Test fun appNamesFollowTheDevice() {
        val reserved = Parse.reservations(json("""[{"mac":"02-00-00-00-00-01","ip":"192.168.0.9","note":"Plug"},{"mac":"02-00-00-00-00-02","ip":"192.168.0.8","note":""}]"""))
        val state = UiState(
            devices = listOf(Device("Pixel", "192.168.0.5", "02-00-00-00-00-03", null, "1 h", null), Device(UNNAMED, "192.168.0.6", "02-00-00-00-00-04", null, "1 h", null)),
            reservations = reserved, names = mapOf("02-00-00-00-00-01" to "Lamp", "02-00-00-00-00-03" to "My phone"),
        )
        assertEquals(listOf("My phone" to "Pixel", UNNAMED to null), state.named!!.map { it.name to it.routerName })
        assertEquals(listOf("Lamp", null, "My phone", null, null), listOf("9", "8", "5", "6", "7").map { state.nameAt("192.168.0.$it") })
        fun limit(target: String, network: Boolean = false) = SpeedLimit(JsonObject(emptyMap()), 0, "n", "Old name", network, target, 1, 1, true, true)
        assertEquals("Lamp", state.nameOf(limit("limit_192_168_0_9")))
        assertEquals("Old name", state.nameOf(limit("limit_192_168_0_7")))
        assertEquals("Old name", state.nameOf(limit("my_group")))
        assertEquals("Old name", state.nameOf(limit("LAN", true)))
        assertTrue(isPrivateMac("DA-00-00-00-00-01"))
        assertFalse(isPrivateMac("AC-00-00-00-00-01"))
    }

    @Test fun blockedDevicesAreMarkedAndNamed() {
        val blocking = Parse.blocking(json("""{"enable":"on","filter_mode":"black","interfaces":["ALL"],"host_mac":"aa-bb-cc-00-00-09"}"""),
            json("""[{"name":"TV","mac":"02-00-00-00-00-01"},{"name":"Old","mac":"02-00-00-00-00-02"}]"""))!!
        assertTrue(blocking.on && !blocking.allowList)
        assertEquals("AA-BB-CC-00-00-09", blocking.self)
        val list = Parse.withBlocks(listOf(Device("Living TV", "192.168.0.4", "02-00-00-00-00-01", null, "1 h", null)), blocking)
        assertEquals(listOf("Living TV", "Old"), list.map { it.name })
        assertEquals(listOf(0, 1), list.map { it.listed?.index })
        assertEquals("Living_TV", blockName("Living TV!", emptyList()))
        assertEquals("TV_3", blockName("TV", listOf("TV", "TV_2")))
        assertEquals("Device", blockName("₹₹", emptyList()))
    }

    @Test fun backupPasswordsFollowTheRouter() {
        for (ok in listOf("", "long-enough1", "with space!!")) assertNull(ok, Check.backupPassword(ok))
        for (bad in listOf("short-1", "nosymbols123", "back`tick-123", "x-".repeat(33))) assertNotNull(bad, Check.backupPassword(bad))
    }

    @Test fun checksCatchBadInput() {
        assertNull(Check.ipIn("192.168.1.9", "192.168.1.1", "255.255.255.0"))
        for (bad in listOf("192.168.0.9", "192.168.1.1", "192.168.1.0", "192.168.1.255", "192.168.1", "1.2.3.400", ""))
            assertNotNull(bad, Check.ipIn(bad, "192.168.1.1", "255.255.255.0"))
        assertNull(Check.ports("5000-5010"))
        assertNull(Check.ports("80,443,5000-5010"))
        for (bad in listOf("0", "65536", "10-5", "a", "", "1-2-3", "1,2,3,4", "80,")) assertNotNull(bad, Check.ports(bad))
        assertNull(Check.portPair("80", "8080"))
        assertNotNull(Check.portPair("80-90", "8080"))
        assertNotNull(Check.portPair("80", ""))
        assertNotNull(Check.name("my-rule"))
    }

    @Test fun timesReadNaturally() {
        assertEquals("8 d 7 h", duration(718212))
        assertEquals("3 days ago", shortAgo(" 3 days, 18 hours, 56 minutes, 23 seconds ago"))
        assertEquals("40 seconds ago", shortAgo("40 seconds ago"))
        assertEquals("Never connected", shortAgo(""))
    }
}
