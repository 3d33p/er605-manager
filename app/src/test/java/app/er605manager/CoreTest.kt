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

    @Test fun editsKeepUnknownFieldsAndSendTheOldRecord() {
        val old = Parse.dhcp(json("""[{"name":"A"},{"cid":2,"name":"IoT","enable":"on","leasetime":"120","maxleases":1024,"isolation":"on",
            "pri_dns":"1.1.1.1","snd_dns":"1.0.0.1","ipRangePool":[{"start":"192.168.1.50","end":"192.168.1.99"},{"start":"192.168.1.150","end":"192.168.1.199"}]}]"""))[1]
        val new = Change.dhcp(old, true, "192.168.1.60", "192.168.1.90", "240", "9.9.9.9", "")
        assertEquals("on", new.text("isolation"))
        assertFalse("maxleases" in new)
        assertFalse("snd_dns" in new)
        assertEquals("240", new.text("leasetime"))
        assertEquals(listOf("192.168.1.60", "192.168.1.150"), new.objects("ipRangePool").map { it.text("start") })
        val sent = RouterClient.editRequest(old, new, "key")
        assertEquals("set", sent.text("method"))
        assertEquals(old.raw, sent["params"].asObject()["old"])
        assertEquals("key-1", sent["params"].asObject().text("key"))
        assertEquals(1, sent["params"].asObject()["index"]!!.jsonPrimitive.int)
    }

    @Test fun reservationRequestsMatchTheRouterPage() {
        val new = Change.reservation(null, "aa:bb:cc:11:22:33", "192.168.0.32", "desk phone", "LAN1")
        assertEquals(json("""{"method":"add","params":{"index":3,"old":"add","id":"add","new":{"bind":"1","ip_bind":"on","dhcp_option_bind":"off",
            "mac":"AA-BB-CC-11-22-33","ip":"192.168.0.32","note":"desk%20phone","interface":"LAN1","enable":"on"}}}"""),
            RouterClient.addRequest(3, new, "id"))
        val entry = Parse.reservations(json("""[{"id":"7"}]"""))[0]
        assertEquals(json("""{"method":"delete","params":{"key":"7","index":"0","extraKey":"LAN1"}}"""),
            RouterClient.deleteRequest(entry, "id", "LAN1"))
    }

    @Test fun checksCatchBadInput() {
        assertNull(Check.ipIn("192.168.1.9", "192.168.1.1", "255.255.255.0"))
        for (bad in listOf("192.168.0.9", "192.168.1.1", "192.168.1.0", "192.168.1.255", "192.168.1", "1.2.3.400", ""))
            assertNotNull(bad, Check.ipIn(bad, "192.168.1.1", "255.255.255.0"))
        assertNull(Check.ports("5000-5010"))
        for (bad in listOf("0", "65536", "10-5", "a", "", "1-2-3")) assertNotNull(bad, Check.ports(bad))
        assertNull(Check.portPair("80", "8080"))
        assertNotNull(Check.portPair("80-90", "8080"))
        assertNotNull(Check.portPair("80", ""))
    }

    @Test fun timesReadNaturally() {
        assertEquals("8 d 7 h", duration(718212))
        assertEquals("3 days ago", shortAgo(" 3 days, 18 hours, 56 minutes, 23 seconds ago"))
        assertEquals("40 seconds ago", shortAgo("40 seconds ago"))
        assertEquals("Never connected", shortAgo(""))
    }
}
