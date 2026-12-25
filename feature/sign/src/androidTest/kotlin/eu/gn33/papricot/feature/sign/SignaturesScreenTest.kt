// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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

/** The saved signatures: empty, locked, listed, no longer readable, and deleting them. */
@RunWith(AndroidJUnit4::class)
class SignaturesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()
    private val actions = SignaturesActions(
        unlock = { calls += "unlock" },
        add = { calls += "add" },
        remove = { calls += "remove ${it.id}" },
        deleteAll = { calls += "delete all" },
        setLocked = { calls += "lock $it" },
    )
    private var state: SignaturesUiState by mutableStateOf(SignaturesUiState.Loading)

    private fun show(shown: SignaturesUiState, lockPossible: Boolean = true) {
        state = shown
        composeRule.setContent { PapricotTheme { SignaturesScreen(state, actions, lockPossible, onBack = {}) } }
    }

    private fun text(id: Int) = context.getString(id)

    private fun signature(id: String, kind: SignatureKind) =
        SavedSignature(id, kind, 0, checkNotNull(SignaturePictures.of("Ana", android.graphics.Typeface.DEFAULT, 0)))

    @Test
    fun anEmptyVaultSaysWhatItIsForAndOffersToAdd() {
        show(SignaturesUiState.Open(emptyList(), unreadable = 0, locked = false))

        composeRule.onNodeWithText(text(R.string.sign_empty_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_add)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_lock)).assertIsOff().performClick()

        assertThat(calls).containsExactly("add", "lock true").inOrder()
    }

    @Test
    fun aLockedVaultShowsNothingButTheWayToUnlockIt() {
        show(SignaturesUiState.Locked)

        composeRule.onNodeWithText(text(R.string.sign_locked_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_delete_all)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.sign_unlock)).performClick()

        assertThat(calls).containsExactly("unlock")
    }

    @Test
    fun signaturesAreListedAndDeleted() {
        show(SignaturesUiState.Open(listOf(signature("a", SignatureKind.Signature)), unreadable = 0, locked = false))

        composeRule.onNodeWithContentDescription(text(R.string.sign_kind_signature)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(text(R.string.sign_delete)).performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.sign_delete_all)))
        composeRule.onNodeWithText(text(R.string.sign_delete_all)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_delete_all_message)).assertIsDisplayed()
        composeRule.onNode(hasText(text(R.string.sign_delete)) and hasAnyAncestor(isDialog())).performClick()

        assertThat(calls).containsExactly("remove a", "delete all").inOrder()
    }

    @Test
    fun signaturesThatCannotBeReadAreSaid() {
        show(SignaturesUiState.Open(emptyList(), unreadable = 2, locked = false), lockPossible = false)

        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.sign_unreadable, 2, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_delete_all)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_lock)).assertDoesNotExist()
    }
}
