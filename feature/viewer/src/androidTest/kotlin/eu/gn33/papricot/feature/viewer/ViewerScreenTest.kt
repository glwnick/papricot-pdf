// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.ViewerUiState.Failed.Reason
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/** The screens around the document: password prompt and errors. The canvas has its own test. */
@RunWith(AndroidJUnit4::class)
class ViewerScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val submitted = mutableListOf<String>()
    private var opens = 0
    private var retries = 0

    private fun show(state: ViewerUiState) = composeRule.setContent {
        PapricotTheme {
            ViewerScreen(
                state = state,
                onOpenClick = { opens++ },
                onPasswordSubmit = { submitted += it },
                onPasswordCancel = {},
                onRetry = { retries++ },
            )
        }
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun passwordCanBeSubmittedOnlyOnceTyped() {
        show(ViewerUiState.NeedsPassword("secret.pdf"))
        val open = composeRule.onNodeWithText(text(UiR.string.ui_password_open))
        open.assertIsNotEnabled()

        composeRule.onNode(hasSetTextAction()).performTextInput("hunter2")
        open.assertIsEnabled().performClick()
        assertThat(submitted).containsExactly("hunter2")
        // The field is marked as a password, so it is drawn masked and accessibility services do not read it out.
        composeRule.onNode(hasSetTextAction()).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    }

    @Test
    fun wrongPasswordIsExplainedAndCheckingDisablesTheButtons() {
        show(ViewerUiState.NeedsPassword("secret.pdf", attempt = 1, checking = true))
        composeRule.onNodeWithText(text(UiR.string.ui_password_wrong)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_cancel)).assertIsNotEnabled()
        composeRule.onNodeWithText(text(UiR.string.ui_password_open)).assertIsNotEnabled()
    }

    /** As in landscape with the keyboard open and large text. */
    @Test
    fun whereThePromptOrAnErrorDoesNotFitItsButtonsScrollIntoView() {
        var state: ViewerUiState by mutableStateOf(ViewerUiState.NeedsPassword("secret.pdf"))
        composeRule.setContent {
            PapricotTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    // This is what the keyboard leaves, so one that is on screen takes nothing more from it.
                    Box(Modifier.size(320.dp, 200.dp).consumeWindowInsets(WindowInsets.ime)) {
                        ViewerScreen(state, onOpenClick = { opens++ }, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                    }
                }
            }
        }
        composeRule.onNodeWithText(text(UiR.string.ui_password_open)).performScrollTo().assertIsDisplayed()

        state = ViewerUiState.Failed(Reason.Unreadable)
        composeRule.onNodeWithText(text(R.string.viewer_open_another)).performScrollTo().assertIsDisplayed().performClick()
        assertThat(opens).isEqualTo(1)
    }

    @Test
    fun unreadableFileOffersOnlyOpeningAnother() {
        show(ViewerUiState.Failed(Reason.Unreadable))
        composeRule.onNodeWithText(text(R.string.viewer_error_unreadable)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_try_again)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.viewer_open_another)).performClick()
        assertThat(opens).isEqualTo(1)
    }

    @Test
    fun engineFailureOffersTryAgain() {
        show(ViewerUiState.Failed(Reason.EngineStopped))
        composeRule.onNodeWithText(text(R.string.viewer_error_engine)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_try_again)).performClick()
        assertThat(retries).isEqualTo(1)
    }
}
