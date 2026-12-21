package com.aegis.bastion.security

import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Fingerprint / face / screen-lock confirmation before risky actions (reboot,
 * drain, cancel, console, job submit, FreeIPA changes). A phone without any
 * screen lock cannot confirm anything, so the action goes ahead.
 */
object Unlock {

    private val authenticators: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        else BIOMETRIC_WEAK

    fun confirm(activity: FragmentActivity, reason: String, onOk: () -> Unit) {
        if (BiometricManager.from(activity).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            onOk()
            return
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Confirm: $reason")
            .setSubtitle("AEGIS - Beowulf Bastion")
            .setAllowedAuthenticators(authenticators)
            .apply { if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) setNegativeButtonText("Cancel") }
            .build()
        prompt.authenticate(info)
    }
}

/** `unlock("Reboot node01") { ... }` from any composable inside MainActivity. */
@Composable
fun rememberUnlock(): (String, () -> Unit) -> Unit {
    val context = LocalContext.current
    val activity = remember(context) {
        // Compose can hand out a ContextWrapper; walk down to the activity.
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? FragmentActivity }
    }
    return remember(activity) {
        { reason: String, action: () -> Unit ->
            // Only reachable outside MainActivity (previews); there is no prompt to show.
            if (activity == null) action() else Unlock.confirm(activity, reason, action)
        }
    }
}
