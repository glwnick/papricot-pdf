// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.SavedSignature
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Choosing a signature to place in a document (docs/adr/0058-placing-signatures.md): a saved one, or a new one. */
@RunWith(AndroidJUnit4::class)
class SignatureSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()
    private var withDate by mutableStateOf(false)

    @Test
    fun aSavedSignatureIsChosenAndTheDateSwitchTurns() {
        show(SignaturesUiState.Open(listOf(signature("s", SignatureKind.Signature), signature("i", SignatureKind.Initials)), 0, false))

        composeRule.onNodeWithText(text(R.string.sign_with_date)).assertIsOff().performClick()
        composeRule.onNodeWithText(text(R.string.sign_with_date)).assertIsOn()
        composeRule.onNodeWithContentDescription(text(R.string.sign_kind_initials)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_new_title)).performClick()

        assertThat(calls).containsExactly("choose i", "new").inOrder()
    }

    @Test
    fun withNoneSavedANewOneIsMade() {
        show(SignaturesUiState.Open(emptyList(), 0, false))

        composeRule.onNodeWithText(text(R.string.sign_empty_title)).assertExists()
        composeRule.onNodeWithText(text(R.string.sign_new_title)).performClick()

        assertThat(calls).containsExactly("new")
    }

    @Test
    fun aLockedVaultIsUnlockedOrLeftForANewSignature() {
        show(SignaturesUiState.Locked)

        composeRule.onNodeWithText(text(R.string.sign_unlock)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_new_title)).performClick()

        assertThat(calls).containsExactly("unlock", "new").inOrder()
    }

    private fun show(state: SignaturesUiState) {
        composeRule.setContent {
            PapricotTheme {
                SignatureSheet(
                    state,
                    SignatureDate(withDate) { withDate = it },
                    onChoose = { calls += "choose ${it.id}" },
                    onAdd = { calls += "new" },
                    onUnlock = { calls += "unlock" },
                    onDismiss = { calls += "dismiss" },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(SIGNATURE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun signature(id: String, kind: SignatureKind) =
        SavedSignature(id, kind, 0, checkNotNull(SignaturePictures.of("Ana", Typeface.DEFAULT, 0)))

    private fun text(id: Int) = context.getString(id)

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
