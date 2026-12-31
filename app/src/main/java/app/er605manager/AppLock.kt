package app.er605manager

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/** Android's own fingerprint, face or screen lock prompt. The app never sees any of it, only whether it passed. */
object AppLock {
    /** False when the phone has no PIN, pattern or password, which fingerprints and faces need too. */
    fun available(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    fun ask(context: Context, title: String, onPassed: () -> Unit): CancellationSignal {
        val prompt = BiometricPrompt.Builder(context).setTitle(title).setConfirmationRequired(false).apply {
            if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
        }.build()
        return CancellationSignal().also { cancel ->
            prompt.authenticate(cancel, context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onPassed()
            })
        }
    }
}
