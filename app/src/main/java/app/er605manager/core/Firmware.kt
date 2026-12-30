package app.er605manager.core

import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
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

        /** `ER605 v2.30` becomes `er605` and `2.30`. Null for a name that doesn't look like that. */
        private fun hardware(name: String) =
            Regex("""(ER\d+[A-Z0-9-]*)\s+v(\d+(?:\.\d+)*)""", RegexOption.IGNORE_CASE).matchEntire(name.trim())
                ?.let { it.groupValues[1].lowercase() to it.groupValues[2] }

        /** TP-Link's own download page for exactly this hardware version. */
        fun page(hardware: String): String? = hardware(hardware)
            ?.let { (model, version) -> "https://support.omadanetworks.com/en/download/firmware/$model/v$version/" }

        /**
         * The newest firmware a page lists for this hardware version. Titles look like
         * `ER605(UN)_V2.30_2.4.11 Build 20261112`, with spaces and underscores used loosely.
         */
        fun newest(html: String, hardware: String): Firmware? {
            val (model, version) = hardware(hardware) ?: return null
            val title = Regex(
                Regex.escape(model) + """\s*\([A-Z]+\)[\s_]*V""" + Regex.escape(version) + """[\s_]+(\d+\.\d+\.\d+)[\s_]+Build[\s_]+(\d{8})""",
                RegexOption.IGNORE_CASE,
            )
            return title.findAll(html.replace("&nbsp;", " "))
                .map { Firmware(it.groupValues[1], it.groupValues[2].toInt()) }.maxOrNull()
        }

        /** Reads a page from TP-Link's site, with Android's normal certificate checks. */
        suspend fun download(url: String): String = withContext(Dispatchers.IO) {
            val c = URL(url).openConnection() as HttpsURLConnection
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 20_000
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                c.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                c.disconnect()
            }
        }
    }
}
