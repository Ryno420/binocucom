package com.parzival.binocucom.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Remembers whether the app lock is on (default on). Not secret. */
class LockPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(prefs.getBoolean(KEY_LOCK, true))
    val lockEnabled: StateFlow<Boolean> = state.asStateFlow()

    fun setLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOCK, enabled).apply()
        state.value = enabled
    }

    private companion object {
        const val KEY_LOCK = "app_lock_enabled"
    }
}

/**
 * When the app should ask for the fingerprint / screen lock again. Pure logic so it can be tested.
 * A short grace period keeps trips to the QR scanner, file picker or install prompt from re-locking.
 */
object AppLockPolicy {
    const val GRACE_MILLIS = 60_000L

    /**
     * @param backgroundedAt elapsed-realtime when the app last left the screen, or null if it never did
     *   since the last unlock.
     */
    fun shouldLock(enabled: Boolean, everUnlocked: Boolean, backgroundedAt: Long?, now: Long): Boolean {
        if (!enabled) return false
        if (!everUnlocked) return true
        if (backgroundedAt == null) return false
        return now - backgroundedAt >= GRACE_MILLIS
    }
}

/** Fingerprint / face, with the phone's PIN, pattern or password as the fallback. */
object DeviceAuth {
    /** False when the phone has no screen lock at all, so there is nothing to check against. */
    fun isAvailable(context: Context): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
        return keyguard.isDeviceSecure
    }

    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        if (!isAvailable(activity)) {
            onFailure("Set a screen lock (PIN, pattern or fingerprint) on this phone first.")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // Android 8-10 isn't one of the target phones; keep those builds usable rather than locked out.
            onSuccess()
            return
        }
        // Never crash the app over the prompt: a failure leaves the lock screen up with the reason.
        try {
            showPrompt(activity, title, subtitle, onSuccess, onFailure)
        } catch (e: RuntimeException) {
            onFailure("Couldn't show the unlock prompt: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun showPrompt(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailure(errString?.toString() ?: "Couldn't unlock.")
                }
                // onAuthenticationFailed (one bad finger) keeps the prompt open; nothing to do.
            },
        )
    }
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Process-wide lock bookkeeping, so rotating the phone doesn't re-lock the app. */
class LockSession {
    var everUnlocked = false
    var backgroundedAt: Long? = null
}
