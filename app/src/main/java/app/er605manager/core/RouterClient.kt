package app.er605manager.core

import java.io.IOException
import java.math.BigInteger
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

sealed class RouterException(message: String) : IOException(message) {
    class Unreachable(host: String) :
        RouterException("Can't reach $host. Check that you're on your home network or VPN.")
    class SignInRefused : RouterException("Wrong username or password. Too many wrong tries lock the router's sign-in for a while.")
    class Locked : RouterException("The router has locked sign-in after too many failed tries. Wait a while, then try again.")
    class InUse(who: String) : RouterException(
        "Someone is already signed in to the router${if (who.isEmpty()) "" else " from $who"}. Sign out there first, then try again.",
    )
    class SignedOut : RouterException("The router ended this session, usually because someone signed in elsewhere.")
    class UnknownCertificate(val pin: String) : RouterException("This router isn't trusted yet.")
    class Rejected(val code: String) : RouterException(
        when (code) {
            "15101" -> "The router didn't accept those values (code $code)."
            "15105", "15111", "15123" -> "That address or device already has a reservation (code $code)."
            else -> "The router refused the request (code $code)."
        },
    )
    class Unexpected(detail: String) : RouterException("The router sent an answer the app doesn't understand ($detail).")
}

/**
 * Talks to the router the way its own web page does. The sign-in was worked out by
 * https://github.com/Mahocke/omada-gateway-client (MIT).
 *
 * The router signs its own certificate, so instead of asking a certificate authority the app
 * remembers the one it saw first ([pin]) and refuses to talk to anything else.
 */
class RouterClient(private val host: String, private val pin: String?) {
    private val lock = Mutex()
    private var token = ""
    private var cookie: String? = null

    val signedIn get() = token.isNotEmpty()

    private class PinMismatch(val seen: String) : CertificateException("Unknown certificate")

    private val sockets = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                throw CertificateException("Not a server")

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val seen = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                    .joinToString("") { "%02x".format(it) }
                if (seen != pin) throw PinMismatch(seen)
            }

            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }), null)
    }.socketFactory

    suspend fun signIn(user: String, password: String) = locked {
        token = ""
        cookie = null
        val key = send("login", "login", request("get")).result().asObject()
        val parts = (key["password"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it.size >= 2 } ?: throw RouterException.Unexpected("sign-in key")
        // The password is sent together with the router's uptime. A wrong uptime counts as a
        // failed sign-in, so never guess it.
        val uptime = key.text("uptime").ifEmpty {
            post("locale", "lang", "operation=read")["result"].asObject().text("uptime")
        }.ifEmpty { throw RouterException.Unexpected("no uptime") }
        val answer = send("login", "login", request("login", buildJsonObject {
            put("username", user)
            put("password", encrypt("${password}_$uptime", parts[0], parts[1]))
        }))
        when (answer.text("error_code")) {
            "0" -> token = answer["result"].asObject().text("stok")
                .ifEmpty { throw RouterException.Unexpected("no session") }
            "700", "701" -> throw RouterException.SignInRefused()
            "709" -> throw RouterException.Locked()
            // The router allows one sign-in at a time and has no way to take over.
            "710" -> throw RouterException.InUse(
                listOf("others", "result").firstNotNullOfOrNull { answer[it].asObject().text("logined_ip").ifEmpty { null } }.orEmpty(),
            )
            else -> answer.result()
        }
    }

    suspend fun signOut() {
        runCatching { locked { if (signedIn) send("admin/system", "logout", request("set")) } }
        token = ""
    }

    suspend fun read(path: String, form: String): JsonElement? = locked { send(path, form, request("get")).result() }

    /** Reads a page that some firmware versions or models don't have. */
    suspend fun readIfPresent(path: String, form: String): JsonElement? = try {
        read(path, form)
    } catch (_: RouterException.Rejected) {
        null
    } catch (_: RouterException.Unexpected) {
        null
    }

    suspend fun command(path: String, form: String) = locked { send(path, form, request("set")).result() }

    suspend fun add(path: String, form: String, count: Int, new: JsonObject, key: String = "key") =
        locked { send(path, form, addRequest(count, new, key)).result() }

    suspend fun edit(path: String, form: String, old: Entry, new: JsonObject, key: String = "key") =
        locked { send(path, form, editRequest(old, new, key)).result() }

    suspend fun delete(path: String, form: String, entry: Entry, key: String = "key", extra: String? = null) =
        locked { send(path, form, deleteRequest(entry, key, extra)).result() }

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    private fun send(path: String, form: String, body: JsonObject): JsonObject =
        post(path, form, "data=" + URLEncoder.encode(body.toString(), "UTF-8"))

    private fun JsonObject.result(): JsonElement? = when (val code = text("error_code")) {
        "0" -> this["result"]
        "704", "710" -> throw RouterException.SignedOut()
        else -> throw RouterException.Rejected(code.ifEmpty { "none" })
    }

    private fun post(path: String, form: String, body: String): JsonObject {
        val c = URL("https://$host/cgi-bin/luci/;stok=$token/$path?form=$form").openConnection() as HttpsURLConnection
        try {
            c.sslSocketFactory = sockets
            // The pin already proves which router this is; its certificate doesn't name the address.
            c.setHostnameVerifier { _, _ -> true }
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.connectTimeout = 6_000
            c.readTimeout = 20_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            c.setRequestProperty("Referer", "https://$host/webpages/login.html")
            cookie?.let { c.setRequestProperty("Cookie", it) }
            val status: Int
            val text: String
            try {
                c.outputStream.use { it.write(body.toByteArray()) }
                status = c.responseCode
                c.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
                text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            } catch (e: IOException) {
                val unknown = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<PinMismatch>().firstOrNull()
                throw if (unknown != null) RouterException.UnknownCertificate(unknown.seen)
                else RouterException.Unreachable(host)
            }
            val json = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            if (json != null) return json
            if (token.isNotEmpty() && status in listOf(302, 401, 403)) throw RouterException.SignedOut()
            throw RouterException.Unexpected("HTTP $status")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        fun request(method: String, params: JsonObject? = null) = buildJsonObject {
            put("method", method)
            if (params != null) put("params", params)
        }

        // These three match createParamsForGridAdd, Edit and Remove in the router's own page code.
        fun addRequest(count: Int, new: JsonObject, key: String) = request("add", buildJsonObject {
            put("index", count)
            put("old", "add")
            put("new", new)
            put(key, "add")
        })

        fun editRequest(old: Entry, new: JsonObject, key: String) = request("set", buildJsonObject {
            put("index", old.index)
            put("old", old.raw)
            put("new", new)
            put(key, old.keyValue(key))
        })

        fun deleteRequest(entry: Entry, key: String, extra: String?) = request("delete", buildJsonObject {
            put("key", entry.keyValue(key))
            put("index", entry.index.toString())
            if (extra != null) put("extraKey", extra)
        })

        /** Entries without a key get one from their position, as on the router's page. */
        private fun Entry.keyValue(key: String) = raw.text(key).ifEmpty { "key-$index" }

        /** Zero-filled on the right and raised to the public exponent, with no other padding. */
        fun encrypt(text: String, modulus: String, exponent: String): String {
            val n = BigInteger(modulus, 16)
            val width = (n.bitLength() + 7) / 8
            val bytes = text.toByteArray()
            require(bytes.size <= width) { "That password is too long for the router." }
            return BigInteger(1, bytes.copyOf(width)).modPow(BigInteger(exponent, 16), n)
                .toString(16).padStart(width * 2, '0')
        }
    }
}
