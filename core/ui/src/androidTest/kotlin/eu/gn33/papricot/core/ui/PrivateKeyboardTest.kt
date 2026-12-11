// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [PrivateKeyboard] asks the keyboard not to learn (docs/adr/0031-privacy-controls.md): what a focused text field tells
 * the keyboard about itself carries `IME_FLAG_NO_PERSONALIZED_LEARNING` inside it, also in a dialog, and not while it is not private.
 */
@RunWith(AndroidJUnit4::class)
class PrivateKeyboardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var view: View

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun aFieldInsideAsksTheKeyboardNotToLearn() {
        composeRule.setContent { PrivateKeyboard { Field() } }

        assertThat(learns()).isFalse()
    }

    @Test
    fun aFieldInsideADialogAsksTooForTheDialogHasItsOwnWindow() {
        composeRule.setContent { PrivateKeyboard { Dialog(onDismissRequest = {}) { Field() } } }

        assertThat(learns()).isFalse()
    }

    @Test
    fun aFieldWhileNotPrivateLetsTheKeyboardLearn() {
        composeRule.setContent { PrivateKeyboard(private = false) { Field() } }

        assertThat(learns()).isTrue()
    }

    @Composable
    private fun Field() {
        view = LocalView.current
        // As tall as a real field, so it is a target a finger can tap.
        BasicTextField(rememberTextFieldState(), Modifier.heightIn(min = 48.dp).testTag(FIELD))
    }

    /** Focuses the field, and says whether what it tells the keyboard lets it learn. */
    private fun learns(): Boolean {
        composeRule.onNodeWithTag(FIELD).performClick()
        var options = 0
        composeRule.waitUntil(TIMEOUT_MS) {
            val info = EditorInfo()
            var connected = false
            composeRule.runOnUiThread { connected = view.onCreateInputConnection(info) != null }
            options = info.imeOptions
            connected
        }
        return options and EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
    }

    private companion object {
        const val FIELD = "field"
        const val TIMEOUT_MS = 5_000L
    }
}
