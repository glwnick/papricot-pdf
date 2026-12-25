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
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** Asks the user to confirm it is them with Android's own screen: a fingerprint, their face, or the screen lock. */
internal interface IdentityCheck {
    /** Whether the device has a screen lock, without which there is nothing to ask. */
    val isPossible: Boolean

    /** Asks under [title]. */
    fun ask(title: String)
}

/**
 * Android's [IdentityCheck], which tells [onAnswer] whether it was them. From Android 11 on it is the biometric prompt with the
 * screen lock as the other way; before, the screen lock's own confirmation, as the prompt there cannot offer the screen lock
 * and unlock the vault's key. That is a screen of its own, below which this one may be made anew before the answer comes.
 */
@Composable
internal fun rememberIdentityCheck(onAnswer: (Boolean) -> Unit): IdentityCheck {
    val context = LocalContext.current
    val answer by rememberUpdatedState(onAnswer)
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        answer(result.resultCode == Activity.RESULT_OK)
    }
    val prompt = remember(context) { Prompt(context) { answer(it) } }
    DisposableEffect(prompt) { onDispose { prompt.cancel() } }
    return remember(prompt, confirm) {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        object : IdentityCheck {
            override val isPossible: Boolean get() = keyguard.isDeviceSecure

            override fun ask(title: String) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    prompt.ask(title)
                } else {
                    @Suppress("DEPRECATION")
                    val intent = keyguard.createConfirmDeviceCredentialIntent(title, null)
                    if (intent == null) answer(false) else confirm.launch(intent)
                }
            }
        }
    }
}

/** Android's biometric prompt over the screen of [context]; only the last one asked answers. */
private class Prompt(private val context: Context, private val onAnswer: (Boolean) -> Unit) {
    private var asked = CancellationSignal()

    fun cancel() = asked.cancel()

    @RequiresApi(Build.VERSION_CODES.R)
    fun ask(title: String) {
        cancel()
        val signal = CancellationSignal()
        asked = signal
        BiometricPrompt.Builder(context)
            .setTitle(title)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            .build()
            .authenticate(
                signal,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(true)

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = answer(false)

                    private fun answer(confirmed: Boolean) {
                        if (signal === asked) onAnswer(confirmed)
                    }
                },
            )
    }
}
