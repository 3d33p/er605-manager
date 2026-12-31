package app.er605manager.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.log10
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** How an ONT is set up in the app. [same] means it uses the router's password. */
data class OntSetup(val host: String, val same: Boolean)

/** One saved RX value. The ONT counts in tenths of a microwatt. */
data class RxPoint(val time: Long, val raw: Int) {
    val dbm get() = dbm(raw) ?: -40.0
}

enum class Signal(val label: String) { Good("Good"), Weak("Weak"), Low("Too low"), Strong("Too strong"), None("No signal") }

/** The XZ000-G7 is rated to receive down to this, on both EPON and GPON. */
const val RX_LIMIT = -27.0
private const val RX_MARGIN = 2.0

data class OntReading(
    val rxRaw: Int, val tx: Double?, val temperature: Double, val volts: Double, val bias: Double,
    val cpu: Int?, val memory: Int?, val uptime: Long, val type: String, val registered: Boolean, val status: String,
    val model: String, val firmware: String,
) {
    val rx get() = dbm(rxRaw)

    val signal get() = rx.let {
        when {
            it == null -> Signal.None
            it < RX_LIMIT -> Signal.Low
            it < RX_LIMIT + RX_MARGIN -> Signal.Weak
            it > if (type == "EPON") -3.0 else -8.0 -> Signal.Strong
            else -> Signal.Good
        }
    }

    companion object {
        /** Uses the same sums as the ONT's own status page. */
        fun parse(optics: JsonObject, info: JsonObject, memory: JsonObject, cpu: JsonObject): OntReading {
            fun number(key: String) = optics.text(key).toIntOrNull() ?: 0
            val epon = optics.text("ponMode") == "EPON"
            val state = if (epon) optics.text("xponStatus") else optics.text("status")
            val total = memory.text("total").toLongOrNull() ?: 0
            val celsius = number("transceiverTemperature").let { if (it > 32767) it - 65536 else it }
            return OntReading(
                rxRaw = number("RXPower"), tx = dbm(number("TXPower"))?.takeIf { it > -10 }, temperature = (celsius + 100) / 256.0,
                volts = number("supplyVottage") / 1000.0, bias = number("biasCurrent") / 500.0,
                cpu = cpu.text("CPUUsage").toIntOrNull(),
                memory = memory.text("free").toLongOrNull()?.takeIf { total > 0 }?.let { ((total - it) * 100 / total).toInt() },
                uptime = info.text("upTime").toLongOrNull() ?: 0, type = if (epon) "EPON" else optics.text("ponType").ifEmpty { "GPON" },
                registered = state == if (epon) "registered" else "5",
                status = when {
                    epon -> when (state) { "registered" -> "Registered"; "registering" -> "Registering"; else -> "Disconnected" }
                    state == "0" || state.isEmpty() -> "Disconnected"
                    state == "5" -> "Registered (O5)"
                    else -> "Registering (O$state)"
                },
                model = info.text("modelName"), firmware = info.text("softwareVersion"),
            )
        }

        /** Keeps a point when the value changes, and otherwise one an hour. */
        fun remember(history: List<RxPoint>, now: Long, raw: Int): List<RxPoint> {
            val last = history.lastOrNull()
            val gap = if (last == null) Long.MAX_VALUE else now - last.time
            return if (gap in 0 until 600 || gap in 0 until 3600 && last?.raw == raw) history else (history + RxPoint(now, raw)).takeLast(500)
        }
    }
}

/** Null when there's no light worth measuring, where the ONT's page shows dashes. */
fun dbm(raw: Int): Double? = if (raw <= 1) null else 10 * log10(raw / 10_000.0)

sealed class OntException(message: String) : IOException(message) {
    class Unreachable(host: String) : OntException("Can't be reached from here right now, so it's hidden until it can. A firewall rule on the router can block it too.")
    class Unknown : OntException("This address doesn't answer like a TP-Link XZ000-G7, so the password wasn't sent.")
    class Refused : OntException("The ONT refused this password. Set it again in Settings.")
    class Locked : OntException("The ONT has locked sign-in after too many wrong passwords. It opens again after 10 minutes.")
    class InUse : OntException("Someone is signed in to the ONT's web page.")
    class Unexpected(detail: String) : OntException("The ONT sent an answer the app doesn't understand ($detail).")
}

/**
 * Reads a TP-Link XZ000-G7 the way its own status page does. The ONT has no encryption at all, so this
 * uses a bare socket: allowing plain HTTP for the whole app just for this would weaken everything else.
 */
class OntClient(address: String, private val socket: () -> Socket = ::Socket) {
    private val host = address.substringBefore(':')
    private val port = address.substringAfter(':', "80").toInt()
    private val cookies = LinkedHashMap<String, String>()
    private var token = ""

    /** Whether the ONT confirmed that nobody is signed in any more. */
    var signedOut = true
        private set

    fun read(password: String, takeOver: Boolean): OntReading {
        val page = try {
            request("GET", "/")
        } catch (e: OntException) {
            throw e
        } catch (_: IOException) {
            throw OntException.Unreachable(host)
        }
        if (value("modelName", page).isEmpty() || "/cgi/login?UserName=" !in page || value("authTimes", page).isEmpty()) throw OntException.Unknown()
        if (value("forbidFlag", page) == "1") throw OntException.Locked()
        if (!takeOver && busy()) throw OntException.InUse()
        signedOut = false
        request("POST", "/cgi/login?UserName=${if (value("adminType", page) == "admin") "admin" else "user"}&Passwd=${escape(password)}&Action=1&LoginStatus=0")
        val inside = request("GET", "/")
        token = value("token", inside)
        if (token.isEmpty()) {
            signedOut = true
            val failed = (value("authTimes", inside).toIntOrNull() ?: 0) > (value("authTimes", page).toIntOrNull() ?: 0)
            throw if (failed) OntException.Refused() else if (value("forbidFlag", inside) == "1") OntException.Locked() else OntException.Unexpected("sign-in")
        }
        try {
            return OntReading.parse(
                ask("gl", "DEV2_OPTC_GPON_CFG") ?: throw OntException.Unexpected("no optical values"),
                ask("go", "DEV2_DEV_INFO").asObject(), ask("go", "DEV2_MEM_STATUS").asObject(), ask("go", "DEV2_PROC_STATUS").asObject(),
            )
        } finally {
            // The ONT often drops the connection here without a reply, so ask it separately.
            runCatching { post("cgi", "/cgi/logout") }
            signedOut = runCatching { !busy() }.getOrDefault(false)
        }
    }

    private fun busy() = value("isLogined", request("POST", "/cgi/getBusy")) == "1"

    private fun ask(operation: String, oid: String): JsonObject? {
        val answer = runCatching { Json.parseToJsonElement(post(operation, oid)) }.getOrNull() ?: throw OntException.Unexpected(oid)
        val data: JsonElement? = answer.asObject()["data"]
        return data.asObjects().firstOrNull()
    }

    private fun post(operation: String, oid: String) = request("POST", "/cgi?9", buildJsonObject {
        putJsonObject("data") {
            put("stack", "0,0,0,0,0,0")
            put("pstack", "0,0,0,0,0,0")
        }
        put("operation", operation)
        put("oid", oid)
    }.toString() + "\r\n")

    private fun request(method: String, path: String, body: String = ""): String = socket().use { socket ->
        socket.connect(InetSocketAddress(host, port), 5_000)
        socket.soTimeout = 10_000
        val bytes = body.toByteArray()
        val head = buildString {
            append("$method $path HTTP/1.1\r\nHost: $host\r\nReferer: http://$host/\r\nAccept: */*\r\nConnection: close\r\n")
            if (cookies.isNotEmpty()) append("Cookie: ${cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }}\r\n")
            if (token.isNotEmpty()) append("TokenID: $token\r\n")
            if (method == "POST") append("Content-Type: json\r\nContent-Length: ${bytes.size}\r\n")
            append("\r\n")
        }
        socket.getOutputStream().run {
            write(head.toByteArray() + bytes)
            flush()
        }
        val input = BufferedInputStream(socket.getInputStream())
        val status = line(input).split(" ").getOrNull(1) ?: throw IOException("no answer")
        var length: Int? = null
        var chunked = false
        while (true) {
            val header = line(input).ifEmpty { null } ?: break
            val text = header.substringAfter(':').trim()
            when (header.substringBefore(':').lowercase()) {
                "content-length" -> length = text.toIntOrNull()
                "transfer-encoding" -> chunked = text.equals("chunked", true)
                "set-cookie" -> text.substringBefore(';').let { cookies[it.substringBefore('=').trim()] = it.substringAfter('=', "").trim() }
            }
        }
        val out = ByteArrayOutputStream()
        if (chunked) while (true) {
            val size = line(input).substringBefore(';').trim().toIntOrNull(16) ?: 0
            if (size <= 0) break
            copy(input, out, size)
            line(input)
        } else copy(input, out, length ?: MOST)
        if (status != "200") throw OntException.Unexpected("HTTP $status")
        out.toString("UTF-8")
    }

    private fun line(input: InputStream): String {
        val out = StringBuilder()
        while (out.length < 8192) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) out.append(c.toChar())
        }
        return out.toString()
    }

    private fun copy(input: InputStream, out: ByteArrayOutputStream, count: Int) {
        val buffer = ByteArray(8192)
        var left = count
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size))
            if (n < 0) return
            out.write(buffer, 0, n)
            left -= n
            if (out.size() > MOST) throw IOException("too long")
        }
    }

    companion object {
        private const val MOST = 2_000_000

        private fun value(name: String, page: String) =
            Regex("\\b$name\\s*=\\s*[\"']?(\\w[\\w.-]*)").find(page)?.groupValues?.get(1).orEmpty()

        /** The page puts the password in the address as typed, and a browser then escapes only these. */
        fun escape(password: String) = Regex("[^\\x21-\\x7e]|[\"#<>]").replace(password) { m ->
            m.value.toByteArray().joinToString("") { "%%%02X".format(it) }
        }

        /** The password travels unencrypted, so it only ever goes to a private address. */
        fun problem(address: String): String? {
            val port = address.substringAfter(':', "80").toIntOrNull()
            return if (ipNumber(address.substringBefore(':')) == null || port !in 1..65535) "Enter an address like 192.168.10.1"
            else if (!isPrivate(address.substringBefore(':'))) "Must be a private address on your own network" else null
        }
    }
}
