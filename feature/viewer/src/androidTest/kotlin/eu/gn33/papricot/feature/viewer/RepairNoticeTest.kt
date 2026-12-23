// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The notice that a file was damaged and had to be repaired to open it. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RepairNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notice = context.getString(R.string.viewer_repaired)
    private val viewModel = ViewerViewModel(
        FakeDocumentEngine(),
        DocumentSources { error("URIs are not used here") },
        ReadOnlyFiles,
        DocumentHistory.None,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES),
    )
    private var screenShown by mutableStateOf(true)

    @After
    fun close() = composeRule.runOnIdle { viewModel.closeDocument() }

    @Test
    fun aRepairedFileSaysSoOnceItShowsUntilDismissed() {
        open(SmokeDocument.fakeDamaged)
        composeRule.waitUntilExactlyOneExists(hasText(notice), TIMEOUT_MS)
        composeRule.onNodeWithText(notice).assertIsDisplayed()

        // The notice's own button is the only thing to press besides the viewer's controls.
        composeRule.onNode(hasClickAction() and hasContentDescription("Dismiss", substring = true)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(notice), TIMEOUT_MS)

        // A screen recreated after that, for example by turning the phone, does not say it again.
        screenShown = false
        composeRule.waitForIdle()
        screenShown = true
        awaitPageOne()
        composeRule.onNodeWithText(notice).assertDoesNotExist()
    }

    @Test
    fun anIntactFileSaysNothing() {
        open(SmokeDocument.fake)
        composeRule.onNodeWithText(notice).assertDoesNotExist()
    }

    private fun open(document: FakeDocument) {
        composeRule.runOnIdle { viewModel.open { document.asSource("report.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                if (screenShown) {
                    ViewerScreen(state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                }
            }
        }
        awaitPageOne()
    }

    private fun awaitPageOne() = composeRule.waitUntilExactlyOneExists(
        hasContentDescription(context.getString(R.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)),
        TIMEOUT_MS,
    )

    private companion object {
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 5_000L
    }
}
