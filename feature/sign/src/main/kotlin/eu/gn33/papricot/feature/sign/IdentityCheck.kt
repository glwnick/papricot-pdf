// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Asks the user to confirm it is them with Android's own screen: a fingerprint, their face, or the screen lock. */
internal interface IdentityCheck {
    /** Whether the device has a screen lock, without which there is nothing to ask. */
    val isPossible: Boolean

    /** Asks under [title]; [onResult] is told whether it was them. */
    fun ask(title: String, onResult: (Boolean) -> Unit)
}

/**
 * Android's [IdentityCheck]. From Android 11 on it is the biometric prompt with the screen lock as the other way; before,
 * the screen lock's own confirmation, as the prompt there cannot offer the screen lock and unlock the vault's key.
 */
@Composable
internal fun rememberIdentityCheck(): IdentityCheck {
    val context = LocalContext.current
    val answers = remember { Answers() }
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        answers.give(result.resultCode == Activity.RESULT_OK)
    }
    DisposableEffect(answers) { onDispose { answers.cancel.cancel() } }
    return remember(context, confirm) {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        object : IdentityCheck {
            override val isPossible: Boolean get() = keyguard.isDeviceSecure

            override fun ask(title: String, onResult: (Boolean) -> Unit) {
                answers.waiting = onResult
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    prompt(context, title, answers)
                } else {
                    @Suppress("DEPRECATION")
                    val intent = keyguard.createConfirmDeviceCredentialIntent(title, null)
                    if (intent == null) answers.give(false) else confirm.launch(intent)
                }
            }
        }
    }
}

/** Who waits for the answer, which comes at most once. */
private class Answers {
    var waiting: ((Boolean) -> Unit)? = null
    var cancel = CancellationSignal()

    fun give(confirmed: Boolean) {
        waiting.also { waiting = null }?.invoke(confirmed)
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
private fun prompt(context: Context, title: String, answers: Answers) {
    answers.cancel.cancel()
    answers.cancel = CancellationSignal()
    BiometricPrompt.Builder(context)
        .setTitle(title)
        .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
        .build()
        .authenticate(
            answers.cancel,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answers.give(true)

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = answers.give(false)
            },
        )
}
