package app.er605manager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.er605manager.core.Site
import app.er605manager.core.asObject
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
        get() = runCatching { Json.parseToJsonElement(prefs.getString("names", null) ?: "{}").asObject() }.getOrNull()
            ?.let { o -> o.keys.associateWith { o.text(it) } }.orEmpty()
        set(value) = prefs.edit { putString("names", JsonObject(value.mapValues { JsonPrimitive(it.value) }).toString()) }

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
