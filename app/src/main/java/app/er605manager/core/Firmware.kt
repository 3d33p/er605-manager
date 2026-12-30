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
    /** TP-Link's own download page for exactly this hardware version. Each country's site can offer different versions. */
    fun page(site: Site) = "https://support.omadanetworks.com/${site.path}/download/firmware/${model.lowercase()}/v$version/"

    companion object {
        fun of(name: String): Hardware? =
            Regex("""(ER\d+[A-Z0-9-]*)\s+v(\d+(?:\.\d+)*)""", RegexOption.IGNORE_CASE).matchEntire(name.trim())
                ?.let { Hardware(it.groupValues[1].uppercase(), it.groupValues[2]) }
    }
}

enum class Site(val path: String, val label: String) {
    Worldwide("en", "Worldwide"), India("in", "India");

    companion object {
        /** [country] is a two-letter code from the phone, such as `in`. */
        fun of(country: String) = if (country.equals("in", ignoreCase = true)) India else Worldwide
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
     * Takes the firmware out of TP-Link's zip and makes sure it's the one that was asked for. The contents are
     * encrypted, so only the router can read which hardware they support. What can be checked is the name
     * TP-Link gave the file, and the header around it, which has fixed markers and records the file's size.
     */
    fun unpack(zip: ByteArray, release: Release, hardware: Hardware): ByteArray {
        var firmware: ByteArray? = null
        var name = ""
        try {
            ZipInputStream(zip.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    // Reading to the end also checks the file against the checksum in the zip.
                    if (entry.isDirectory || !entry.name.endsWith(".bin", ignoreCase = true)) continue
                    if (firmware != null) throw FirmwareProblem("The download has more than one firmware file, so the app can't tell which is right.")
                    firmware = input.readBytes()
                    name = entry.name.substringAfterLast('/')
                }
            }
        } catch (e: FirmwareProblem) {
            throw e
        } catch (_: Exception) {
            throw FirmwareProblem("The download is damaged. Try again.")
        }
        val file = firmware ?: throw FirmwareProblem("The download has no firmware file in it.")
        if (!isNamed(name, release, hardware)) throw FirmwareProblem(
            "The file inside the download is called $name. That doesn't match ${hardware.model} v${hardware.version} and " +
                "firmware ${release.firmware.version}, so the app won't install it.",
        )
        if (file.size !in MIN_SIZE..MAX_SIZE || !hasHeader(file)) throw FirmwareProblem(
            "The file doesn't look like complete TP-Link firmware, so the app won't install it.",
        )
        return file
    }

    /** Such as `ER605_un_2.4.10_20260916-rel63334_common_v2_up_2026-09-16_10.41.13.bin`, where `v2` is the hardware family. */
    private fun isNamed(name: String, release: Release, hardware: Hardware) = release.region.isNotEmpty() && Regex(
        Regex.escape(hardware.model) + "_" + release.region + "_" + Regex.escape(release.firmware.version) + "_" + release.firmware.build +
            """-rel\d+_common_v""" + Regex.escape(hardware.version.substringBefore('.')) + """_up_[0-9_.-]+\.bin""",
        RegexOption.IGNORE_CASE,
    ).matches(name)

    private fun hasHeader(file: ByteArray): Boolean {
        val header = java.nio.ByteBuffer.wrap(file)
        return header.getInt(0) == 0xA5A5A5A5.toInt() && header.getInt(0x14) == 0x5A5A5A5A && header.getInt(0x24) == file.size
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
