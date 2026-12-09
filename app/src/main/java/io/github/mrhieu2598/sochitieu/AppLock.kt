package io.github.mrhieu2598.sochitieu

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Fingerprint / face / screen-lock PIN gate in front of the app. */
object AppLock {
    const val AUTH = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    private const val PREFS = "settings"

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("lock", false)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("lock", on).apply()
    }

    /** "Work session": lock again after 5 minutes without touching the app. On by default. */
    fun session(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("session", true)

    fun setSession(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("session", on).apply()
    }

    const val SESSION_MS = 5 * 60_000L

    fun available(ctx: Context): Boolean =
        BiometricManager.from(ctx).canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS

    fun prompt(act: FragmentActivity, title: String, onResult: (Boolean) -> Unit) {
        val cb = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Dùng vân tay, khuôn mặt hoặc mã khoá màn hình")
            .setAllowedAuthenticators(AUTH)
            .build()
        BiometricPrompt(act, ContextCompat.getMainExecutor(act), cb).authenticate(info)
    }
}
