package coneckin.id.biz.id

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

object AppLock {
    /** True jika HP punya PIN, pola, password, atau sidik jari. */
    fun isDeviceSecure(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return km.isDeviceSecure
    }

    @Suppress("DEPRECATION")
    fun authenticate(
        context: Context,
        title: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        val builder = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle("Gunakan sidik jari, PIN, atau pola layar kunci")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else {
            builder.setDeviceCredentialAllowed(true)
        }

        try {
            builder.build().authenticate(
                CancellationSignal(),
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult?
                    ) {
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        onFailure("Verifikasi dibatalkan atau gagal.")
                    }
                }
            )
        } catch (e: Exception) {
            onFailure("Verifikasi perangkat tidak tersedia saat ini.")
        }
    }
}