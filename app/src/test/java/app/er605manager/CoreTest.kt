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
