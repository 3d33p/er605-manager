package app.er605manager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The router's address, trusted certificate and sign-in. The password is encrypted with a key held by Android. */
class SavedRouter(context: Context) {
    private val prefs = context.getSharedPreferences("router", Context.MODE_PRIVATE)

    val host get() = prefs.getString("host", null) ?: "192.168.0.1"
    val user get() = prefs.getString("user", null) ?: "admin"
    val pin get() = prefs.getString("pin", null)

    fun password(): String? = runCatching {
        val stored = Base64.decode(prefs.getString("password", null) ?: return null, Base64.NO_WRAP)
        cipher(Cipher.DECRYPT_MODE, stored.copyOf(12)).doFinal(stored.copyOfRange(12, stored.size)).decodeToString()
    }.getOrNull()

    fun save(host: String, user: String, password: String?, pin: String) {
        val encrypted = password?.let {
            val cipher = cipher(Cipher.ENCRYPT_MODE, null)
            Base64.encodeToString(cipher.iv + cipher.doFinal(it.toByteArray()), Base64.NO_WRAP)
        }
        prefs.edit {
            putString("host", host)
            putString("user", user)
            putString("pin", pin)
            if (encrypted != null) putString("password", encrypted) else remove("password")
        }
    }

    fun forgetPassword() = prefs.edit { remove("password") }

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
