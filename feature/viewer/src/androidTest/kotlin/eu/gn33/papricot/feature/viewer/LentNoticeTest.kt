// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The notice that another app only lent the file (docs/adr/0063-lent-documents.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LentNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notice = context.getString(R.string.viewer_lent)
    private var document = SmokeDocument.fake
    private val viewModel = ViewerViewModel(
        FakeDocumentEngine(),
        DocumentSources { document.asSource("lent.pdf") },
        ReadOnlyFiles,
        LentHistory,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES),
    )
    private var screenShown by mutableStateOf(true)

    @After
    fun close() = composeRule.runOnIdle { viewModel.closeDocument() }

    @Test
    fun aLentFileSaysSoUntilDismissedAndNotAgainWhenTheScreenIsRecreated() {
        open()
        composeRule.waitUntilExactlyOneExists(hasText(notice), TIMEOUT_MS)
        composeRule.onNodeWithText(context.getString(R.string.viewer_lent_action)).assertExists()

        composeRule.onNode(hasClickAction() and hasContentDescription("Dismiss", substring = true)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(notice), TIMEOUT_MS)

        screenShown = false
        composeRule.waitForIdle()
        screenShown = true
        awaitPageOne()
        composeRule.onNodeWithText(notice).assertDoesNotExist()
    }

    @Test
    fun itGoesWhenTheReaderStartsSearching() {
        open()
        composeRule.waitUntilExactlyOneExists(hasText(notice), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_search)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(notice), TIMEOUT_MS)
    }

    @Test
    fun whatThereIsToSayAboutTheDocumentItselfComesFirst() {
        document = SmokeDocument.fakeDamaged
        open()
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_repaired)), TIMEOUT_MS)
        composeRule.onNodeWithText(notice).assertDoesNotExist()
        composeRule.onNode(hasClickAction() and hasContentDescription("Dismiss", substring = true)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(notice), TIMEOUT_MS)
    }

    private fun open() {
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                if (screenShown) {
                    ViewerScreen(state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                }
            }
        }
        composeRule.runOnIdle { viewModel.show(Uri.parse("content://eu.gn33.papricot.test/lent")) }
        awaitPageOne()
    }

    private fun awaitPageOne() = composeRule.waitUntilExactlyOneExists(
        hasContentDescription(context.getString(R.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)),
        TIMEOUT_MS,
    )

    /** Keeps every document on its list, and access to none. */
    private object LentHistory : DocumentHistory by DocumentHistory.None {
        override suspend fun record(uri: String, displayName: String): Boolean = true

        override suspend fun isLent(uri: String): Boolean = true
    }

    private companion object {
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 5_000L
    }
}
