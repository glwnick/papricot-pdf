// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.core.view.inputmethod.EditorInfoCompat

/**
 * Asks the keyboard not to learn from what is typed in the text fields of [content] while [private] is true
 * (`IME_FLAG_NO_PERSONALIZED_LEARNING`, PLAN.md section 4.1, docs/adr/0031-privacy-controls.md): passwords always, and
 * every field while the app is incognito. Compose's text fields have no option for it, so the request they make of the
 * keyboard is changed on its way. A change of [private] applies from the next time a field takes the keyboard; the
 * fields themselves are untouched, so they keep their text.
 */
@Composable
fun PrivateKeyboard(private: Boolean = true, content: @Composable () -> Unit) {
    val current by rememberUpdatedState(private)
    val interceptor = remember {
        object : PlatformTextInputInterceptor {
            override suspend fun interceptStartInputMethod(
                request: PlatformTextInputMethodRequest,
                nextHandler: PlatformTextInputSession,
            ): Nothing = nextHandler.startInputMethod(if (current) NoLearning(request) else request)
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

/** [request] with the keyboard told not to learn from it. */
private class NoLearning(private val request: PlatformTextInputMethodRequest) : PlatformTextInputMethodRequest {
    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
        val connection = request.createInputConnection(outAttributes)
        outAttributes.imeOptions = outAttributes.imeOptions or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
        return connection
    }
}
