package app.er605manager.core

import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.URL
import java.net.URLConnection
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
            "1014" -> "The router doesn't know this request, so nothing was changed (code $code)."
            "15101" -> "The router didn't accept those values (code $code)."
            "53101" -> "The router refused this firmware file and kept its current firmware (code $code)."
            "15105", "15111", "15123" -> "That address or device already has a reservation (code $code)."
            else -> "The router refused the request (code $code)."
        },
    )
    /** The router said yes, but reading the page back shows something else. */
    class NotKept(message: String) : RouterException(message)
    class Unexpected(detail: String) : RouterException("The router sent an answer the app doesn't understand ($detail).")
}

/**
 * Talks to the router the way its own web page does. The sign-in was worked out by
 * https://github.com/Mahocke/omada-gateway-client (MIT).
 *
 * The router signs its own certificate, so instead of asking a certificate authority the app
 * remembers the one it saw first ([pin]) and refuses to talk to anything else.
 */
class RouterClient(
    private val host: String, private val pin: String?, private val open: (URL) -> URLConnection = URL::openConnection,
) {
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

    /** False when the router couldn't be told, so the session may still be open. */
    suspend fun signOut(): Boolean {
        val done = !signedIn || try {
            locked { send("admin/system", "logout", request("set")) }
            true
        } catch (_: RouterException.Unreachable) {
            false
        } catch (_: RouterException) {
            true
        }
        if (done) token = ""
        return done
    }

    suspend fun read(path: String, form: String, params: JsonObject? = null): JsonElement? =
        locked { send(path, form, request("get", params)).result() }

    /** Reads a page that some firmware versions or models don't have. */
    suspend fun readIfPresent(path: String, form: String): JsonElement? = try {
        read(path, form)
    } catch (_: RouterException.Rejected) {
        null
    } catch (_: RouterException.Unexpected) {
        null
    }

    /** Sends a request built by [Grid]. */
    suspend fun send(grid: Grid, body: JsonObject) = locked { send(grid.path, grid.form, body).result() }

    /** Saves a page's settings form. */
    suspend fun saveForm(path: String, form: String, values: JsonObject) = locked { send(path, form, request("set", values)).result() }

    suspend fun reboot() = locked { send("admin/firmware", "config", request("reboot")).result() }

    /** The open session, to pick up again if Android closes the app before it can sign out. */
    val session get() = "$token|${cookie.orEmpty()}"

    fun resume(session: String) {
        token = session.substringBefore('|')
        cookie = session.substringAfter('|').ifEmpty { null }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    private fun send(path: String, form: String, body: JsonObject): JsonObject =
        post(path, form, "data=" + URLEncoder.encode(body.toString(), "UTF-8"))

    private fun JsonObject.result(): JsonElement? = when (val code = text("error_code")) {
        "0" -> this["result"]
        "704", "710" -> throw RouterException.SignedOut()
        else -> throw RouterException.Rejected(code.ifEmpty { "none" })
    }

    private class Answer(val status: Int, val body: ByteArray) {
        val json get() = runCatching { Json.parseToJsonElement(body.decodeToString()) as? JsonObject }.getOrNull()
    }

    private fun post(path: String, form: String, body: String): JsonObject {
        val bytes = body.toByteArray()
        return exchange(path, form, "application/x-www-form-urlencoded; charset=UTF-8", bytes.size, 20_000) { it.write(bytes) }.toJson()
    }

    private fun Answer.toJson(): JsonObject = json ?: throw when {
        token.isNotEmpty() && status in listOf(302, 401, 403) -> RouterException.SignedOut()
        else -> RouterException.Unexpected("HTTP $status")
    }

    private fun exchange(
        path: String, form: String, type: String, length: Int, readTimeout: Int, write: (OutputStream) -> Unit,
    ): Answer {
        val c = open(URL("https://$host/cgi-bin/luci/;stok=$token/$path?form=$form")) as HttpsURLConnection
        try {
            c.sslSocketFactory = sockets
            // The pin already proves which router this is; its certificate doesn't name the address.
            c.setHostnameVerifier { _, _ -> true }
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.connectTimeout = 6_000
            c.readTimeout = readTimeout
            c.doOutput = true
            c.setFixedLengthStreamingMode(length)
            c.setRequestProperty("Content-Type", type)
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            c.setRequestProperty("Referer", "https://$host/webpages/login.html")
            cookie?.let { c.setRequestProperty("Cookie", it) }
            try {
                c.outputStream.use(write)
                val status = c.responseCode
                c.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
                return Answer(status, (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0))
            } catch (e: IOException) {
                val unknown = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<PinMismatch>().firstOrNull()
                throw if (unknown != null) RouterException.UnknownCertificate(unknown.seen)
                else RouterException.Unreachable(host)
            }
        } finally {
            c.disconnect()
        }
    }

    /** Posts a form with fields in the same order as the router's page, optionally with one file among them. */
    private fun submit(
        path: String, form: String, readTimeout: Int, fields: List<Pair<String, String>>,
        file: ByteArray? = null, fileField: String = "", fileAfter: Int = 0, onProgress: (Float) -> Unit = {},
    ): Answer {
        val line = "----er605manager" + java.util.UUID.randomUUID().toString().replace("-", "")
        fun text(some: List<Pair<String, String>>) = some.joinToString("") { (k, v) ->
            "--$line\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n"
        }
        val start = (text(fields.take(fileAfter)) + if (file == null) "" else
            "--$line\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"firmware.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        val end = ((if (file == null) "" else "\r\n") + text(fields.drop(fileAfter)) + "--$line--\r\n").toByteArray()
        val length = start.size + (file?.size ?: 0) + end.size
        return exchange(path, form, "multipart/form-data; boundary=$line", length, readTimeout) { out ->
            out.write(start)
            if (file != null) {
                var at = 0
                while (at < file.size) {
                    val n = minOf(1 shl 15, file.size - at)
                    out.write(file, at, n)
                    at += n
                    onProgress(at.toFloat() / file.size)
                }
            }
            out.write(end)
        }
    }

    /** The router's settings as a file. With a [password], the router encrypts it. */
    suspend fun backup(password: String): ByteArray = locked {
        val secret = if (password.isEmpty()) "0" else {
            val key = send("login", "login", request("get")).result().asObject().texts("password")
            if (key.size < 2) throw RouterException.Unexpected("backup key")
            encrypt(password, key[0], key[1])
        }
        val answer = submit("admin/firmware", "config", 60_000, listOf("operation" to "backup", "pwd" to secret))
        answer.json?.let {
            it.result()
            throw RouterException.Unexpected("no backup file")
        }
        // An error page instead of a file must never pass for a backup.
        if (answer.status != 200 || answer.body.size < 256 || answer.body[0] == '<'.code.toByte()) answer.toJson()
        answer.body
    }

    /**
     * Uploads firmware the way the router's Firmware Upgrade page does, keeping all settings.
     * Returns once the router has accepted the file and started installing it.
     */
    suspend fun install(firmware: ByteArray, about: About, onProgress: (Float) -> Unit) = locked {
        var sent = false
        try {
            submit(
                // Not "config" like backup and restart: the upload page has its own address.
                "admin/firmware", "upgrade", 240_000,
                listOf("firmware_version" to about.firmware, "hardware_version" to about.hardware, "keep" to "on", "operation" to "firmware"),
                firmware, "image", fileAfter = 3,
            ) {
                sent = it >= 1f
                onProgress(it)
            }.toJson().result()
        } catch (e: RouterException.Unreachable) {
            // With the whole file sent, a dropped connection can mean that the router is already installing.
            if (!sent) throw e
        }
        Unit
    }

    companion object {
        fun request(method: String, params: JsonObject? = null) = buildJsonObject {
            put("method", method)
            if (params != null) put("params", params)
        }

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
