package app.er605manager.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A router firmware version, such as `2.4.5 Build 20260721 Rel.81048`. */
data class Firmware(val version: String, val build: Int) : Comparable<Firmware> {
    private val parts get() = version.split(".").map { it.toInt() }

    override fun compareTo(other: Firmware): Int {
        val a = parts
        val b = other.parts
        for (i in 0 until maxOf(a.size, b.size)) {
            val order = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        return build.compareTo(other.build)
    }

    companion object {
        fun installed(text: String): Firmware? =
            Regex("""(\d+(?:\.\d+)+)\s+Build\s+(\d{8})""").find(text)?.let { Firmware(it.groupValues[1], it.groupValues[2].toInt()) }
    }
}

/** A router model and hardware version, such as `ER605 v2.30`. Firmware for any other version can brick it. */
data class Hardware(val model: String, val version: String) {
    /** TP-Link's own download page for exactly this hardware version. */
    val page get() = "https://support.omadanetworks.com/en/download/firmware/${model.lowercase()}/v$version/"

    companion object {
        fun of(name: String): Hardware? =
            Regex("""(ER\d+[A-Z0-9-]*)\s+v(\d+(?:\.\d+)*)""", RegexOption.IGNORE_CASE).matchEntire(name.trim())
                ?.let { Hardware(it.groupValues[1].uppercase(), it.groupValues[2]) }
    }
}

/** The newest firmware TP-Link lists. [url] is null when no download link matches it exactly. */
data class Release(val firmware: Firmware, val region: String, val url: String?)

class FirmwareProblem(message: String) : IOException(message)

object FirmwareSource {
    /**
     * Titles look like `ER605(UN)_V2.30_2.4.11 Build 20261112`, with spaces and underscores used loosely.
     * The file for that title is named after the hardware family: `ER605(UN)_V2_2.4.11 Build 20261112.zip`.
     */
    fun newest(html: String, hardware: Hardware): Release? {
        val text = html.replace("&nbsp;", " ").replace("&amp;", "&").replace("\\/", "/")
        val model = Regex.escape(hardware.model)
        val titles = Regex(
            model + """\s*\(([A-Z]+)\)[\s_]*V""" + Regex.escape(hardware.version) + """[\s_]+(\d+\.\d+\.\d+)[\s_]+Build[\s_]+(\d{8})""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).map { it.groupValues[1].uppercase() to Firmware(it.groupValues[2], it.groupValues[3].toInt()) }.toSet()
        val firmware = titles.maxOfOrNull { it.second } ?: return null
        val region = titles.filter { it.second == firmware }.map { it.first }.singleOrNull()
            ?: return Release(firmware, "", null)
        val family = Regex.escape(hardware.version.substringBefore('.'))
        val name = Regex(
            model + """\s*\(""" + region + """\)[\s_]*V(?:""" + family + """(?:\.0)?|""" + Regex.escape(hardware.version) + """)[\s_]+""" +
                Regex.escape(firmware.version) + """[\s_]+Build[\s_]+""" + firmware.build + """\.zip""",
            RegexOption.IGNORE_CASE,
        )
        val links = Regex("""https://static\.tp-link\.com/[^"'<>\\]+?\.zip""").findAll(text).map { it.value }.toSet()
            .filter { name.matches(decode(it.substringAfterLast('/'))) }
        return Release(firmware, region, links.singleOrNull()?.replace(" ", "%20"))
    }

    private fun decode(name: String) =
        runCatching { URLDecoder.decode(name.replace("+", "%2B"), "UTF-8") }.getOrDefault(name)

    /**
     * Takes the firmware out of TP-Link's zip and makes sure it's for this router. A firmware file carries a
     * list of the products it supports. Unless that list names this exact hardware, the file isn't used.
     */
    fun unpack(zip: ByteArray, hardware: Hardware): ByteArray {
        var firmware: ByteArray? = null
        try {
            ZipInputStream(zip.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    // Reading to the end also checks the file against the checksum in the zip.
                    if (entry.isDirectory || !entry.name.endsWith(".bin", ignoreCase = true)) continue
                    if (firmware != null) throw FirmwareProblem("The download has more than one firmware file, so the app can't tell which is right.")
                    firmware = input.readBytes()
                }
            }
        } catch (e: FirmwareProblem) {
            throw e
        } catch (_: Exception) {
            throw FirmwareProblem("The download is damaged. Try again.")
        }
        val file = firmware ?: throw FirmwareProblem("The download has no firmware file in it.")
        if (file.size !in MIN_SIZE..MAX_SIZE) throw FirmwareProblem("The firmware file has an unexpected size.")
        val products = products(file)
        if (products.isEmpty()) throw FirmwareProblem(
            "The file came from TP-Link, but the app couldn't confirm that it's for ${hardware.model} v${hardware.version}, so it won't install it.",
        )
        if (products.none { it.matches(hardware) }) throw FirmwareProblem(
            "This file is for different hardware (${products.take(3).joinToString()}), so the app won't install it.",
        )
        return file
    }

    data class Product(val name: String, val version: String) {
        fun matches(hardware: Hardware) = name.equals(hardware.model, ignoreCase = true) &&
            (version == hardware.version || version == hardware.version + ".0")

        override fun toString() = "$name v$version"
    }

    /** Entries such as `{product_name:ER605,product_ver:2.30.0,special_id:55530000}`, with or without quotes. */
    fun products(file: ByteArray): List<Product> {
        val text = String(file, Charsets.ISO_8859_1)
        val value = """["\s]*[:=]["\s]*([A-Za-z0-9.()_-]+)"""
        val found = LinkedHashSet<Product>()
        var at = text.indexOf("product_name")
        while (at >= 0) {
            val next = text.indexOf("product_name", at + 12)
            val end = minOf(at + 300, text.length, if (next < 0) text.length else next)
            val entry = text.substring(at, end).substringBefore('}')
            val name = Regex("product_name$value").find(entry)?.groupValues?.get(1)
            val version = Regex("product_ver(?:sion)?$value").find(entry)?.groupValues?.get(1)
            if (name != null && version != null) found += Product(name, version)
            at = next
        }
        return found.toList()
    }

    const val MIN_SIZE = 5_000_000
    const val MAX_SIZE = 100_000_000

    /** Downloads from TP-Link only, with Android's normal certificate checks. */
    suspend fun download(url: String, onProgress: (Float) -> Unit = {}): ByteArray = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpsURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.setRequestProperty("Accept-Encoding", "identity")
            if (c.responseCode != 200) throw FirmwareProblem("TP-Link's site answered with an error (${c.responseCode}).")
            val host = c.url.host
            if (listOf("tp-link.com", "omadanetworks.com").none { host == it || host.endsWith(".$it") }) {
                throw FirmwareProblem("The download was sent on to another site ($host), so the app stopped it.")
            }
            val total = c.contentLengthLong
            if (total > MAX_SIZE) throw FirmwareProblem("The download is larger than expected.")
            val out = ByteArrayOutputStream(if (total > 0) total.toInt() else 1 shl 16)
            c.inputStream.use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_SIZE) throw FirmwareProblem("The download is larger than expected.")
                    if (total > 0) onProgress(out.size().toFloat() / total)
                }
            }
            if (total > 0 && out.size().toLong() != total) throw FirmwareProblem("The download stopped early. Try again.")
            out.toByteArray()
        } finally {
            c.disconnect()
        }
    }
}
