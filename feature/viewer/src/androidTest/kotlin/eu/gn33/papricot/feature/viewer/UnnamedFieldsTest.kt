// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.FORM_FIELD_EDITOR_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Filling in a form whose fields have no names: they are fields of their own, not one. */
@RunWith(AndroidJUnit4::class)
class UnnamedFieldsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the test can read their fields. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun theNextFieldOpensWithItsOwnTextWhileTheLastOneIsWritten() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { FormColumns.of(listOf(listOf(FIRST, SECOND))).asSource("unnamed.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        await(hasTestTag(FILL_BUTTON_TAG))
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        await(hasTestTag(FIELDS_BAR_TAG))
        composeRule.onNode(hasContentDescription(context.getString(R.string.viewer_fields_next)) and hasClickAction()).performClick()
        awaitEditing(FIRST)

        val editor = composeRule.onNodeWithTag(FORM_FIELD_EDITOR_TAG)
        editor.performTextReplacement("Ana")
        editor.performImeAction()

        awaitEditing(SECOND)
        assertThat(editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text).isEmpty()
        composeRule.waitUntil(TIMEOUT_MS) { valueOf(FIRST) == "Ana" }
        assertThat(valueOf(SECOND)).isEmpty()
    }

    private fun await(matcher: SemanticsMatcher) =
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitEditing(widget: FormWidget) =
        await(hasTestTag(FORM_FIELD_EDITOR_TAG) and hasContentDescription(widget.label) and isFocused())

    private fun valueOf(widget: FormWidget): String =
        runBlocking { sessions.single().formWidgets(PageIndex(0)) }.single { it.id == widget.id }.value

    private companion object {
        val FIRST: FormWidget = FormsDocument.CITY.copy(id = WidgetId(91), name = "", label = "First", value = "")
        val SECOND: FormWidget = FormsDocument.EMAIL.copy(id = WidgetId(92), name = "", label = "Second", value = "")
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
