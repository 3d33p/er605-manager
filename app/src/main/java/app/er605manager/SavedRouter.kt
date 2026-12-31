package app.er605manager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.er605manager.core.Site
import app.er605manager.core.OntSetup
import app.er605manager.core.RxPoint
import app.er605manager.core.asObject
import app.er605manager.core.on
import app.er605manager.core.text
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class Theme { System, Light, Dark }

/** The router's address, trusted certificate and sign-in. The password is encrypted with a key held by Android. */
class SavedRouter(context: Context) {
    private val prefs = context.getSharedPreferences("router", Context.MODE_PRIVATE)

    val host get() = prefs.getString("host", null) ?: "192.168.0.1"
    val user get() = prefs.getString("user", null) ?: "admin"
    val pin get() = prefs.getString("pin", null)

    var theme: Theme
        get() = Theme.entries.find { it.name == prefs.getString("theme", null) } ?: Theme.System
        set(value) = prefs.edit { putString("theme", value.name) }

    /** The TP-Link site to look for firmware on. Null until chosen. */
    var site: Site?
        get() = Site.entries.find { it.name == prefs.getString("site", null) }
        set(value) = prefs.edit { putString("site", value?.name) }

    /** The names given to devices in the app, by MAC address. The router never sees this list. */
    var names: Map<String, String>
        get() = texts("names")
        set(value) = saveTexts("names", value)

    /** Icons chosen for devices, by MAC address. */
    var icons: Map<String, String>
        get() = texts("icons")
        set(value) = saveTexts("icons", value)

    /** Whether backups use the router's own password. */
    var backupSame: Boolean
        get() = prefs.getBoolean("backup_same", false)
        set(value) = prefs.edit { putBoolean("backup_same", value) }

    /** The firmware build whose notice was put away. */
    var skipped: Int
        get() = prefs.getInt("skipped_build", 0)
        set(value) = prefs.edit { putInt("skipped_build", value) }

    var lock: Boolean
        get() = prefs.getBoolean("lock", false)
        set(value) = prefs.edit { putBoolean("lock", value) }

    /** The same for internet connections, by the router's id, such as WAN1. */
    var wanNames: Map<String, String>
        get() = texts("wan_names")
        set(value) = saveTexts("wan_names", value)

    private fun texts(key: String) = runCatching { Json.parseToJsonElement(prefs.getString(key, null) ?: "{}").asObject() }.getOrNull()
        ?.let { o -> o.keys.associateWith { o.text(it) } }.orEmpty()

    private fun saveTexts(key: String, value: Map<String, String>) =
        prefs.edit { putString(key, JsonObject(value.mapValues { JsonPrimitive(it.value) }).toString()) }

    var ontOn: Boolean
        get() = prefs.getBoolean("ont_on", false)
        set(value) = prefs.edit { putBoolean("ont_on", value) }

    /** The ONTs being monitored, by the connection they're on. */
    var onts: Map<String, OntSetup>
        get() = runCatching { Json.parseToJsonElement(prefs.getString("onts", null) ?: "{}").asObject() }.getOrNull()
            ?.mapValues { (_, o) -> OntSetup(o.asObject().text("host"), o.asObject().on("same")) }.orEmpty()
        set(value) = prefs.edit {
            putString("onts", JsonObject(value.mapValues { (_, o) ->
                JsonObject(mapOf("host" to JsonPrimitive(o.host), "same" to JsonPrimitive(if (o.same) "on" else "off")))
            }).toString())
        }

    fun ontPassword(wan: String) = secret("ont_password_$wan")

    fun saveOntPassword(wan: String, password: String?) = prefs.edit {
        if (password == null) remove("ont_password_$wan") else putString("ont_password_$wan", encrypt(password))
    }

    /** Set once an ONT refuses its password, so the app doesn't try again and lock it. */
    fun ontRefused(wan: String) = prefs.getBoolean("ont_refused_$wan", false)
    fun setOntRefused(wan: String, refused: Boolean) = prefs.edit { putBoolean("ont_refused_$wan", refused) }

    /** Whether the last sign-in to an ONT was the app's own and may still be open. */
    fun ontOpen(wan: String) = prefs.getBoolean("ont_open_$wan", false)
    fun setOntOpen(wan: String, open: Boolean) = prefs.edit { putBoolean("ont_open_$wan", open) }

    fun ontHistory(wan: String): List<RxPoint> = prefs.getString("ont_history_$wan", null).orEmpty().split(',').mapNotNull { p ->
        val time = p.substringBefore(':').toLongOrNull()
        val raw = p.substringAfter(':', "").toIntOrNull()
        if (time == null || raw == null) null else RxPoint(time, raw)
    }

    fun saveOntHistory(wan: String, points: List<RxPoint>) =
        prefs.edit { putString("ont_history_$wan", points.joinToString(",") { "${it.time}:${it.raw}" }) }

    fun forgetOnt(wan: String) = prefs.edit { listOf("password", "refused", "open", "history").forEach { remove("ont_${it}_$wan") } }

    fun password() = secret("password")

    /** A session that hasn't been signed out yet. */
    var session: String?
        get() = secret("session")
        set(value) = prefs.edit { putString("session", value?.let(::encrypt)) }

    private fun secret(name: String): String? = runCatching {
        val stored = Base64.decode(prefs.getString(name, null) ?: return null, Base64.NO_WRAP)
        cipher(Cipher.DECRYPT_MODE, stored.copyOf(12)).doFinal(stored.copyOfRange(12, stored.size)).decodeToString()
    }.getOrNull()

    fun save(host: String, user: String, password: String?, pin: String) {
        val encrypted = password?.let(::encrypt)
        prefs.edit {
            putString("host", host)
            putString("user", user)
            putString("pin", pin)
            if (encrypted != null) putString("password", encrypted) else remove("password")
        }
    }

    fun forgetPassword() = prefs.edit { remove("password") }

    private fun encrypt(text: String): String {
        val cipher = cipher(Cipher.ENCRYPT_MODE, null)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun cipher(mode: Int, iv: ByteArray?): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        if (iv == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(128, iv))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("router", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("router", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }
}
