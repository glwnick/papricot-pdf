// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptButtons
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.FORM_FIELD_EDITOR_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/** What the scripts of a form ask and say while it is filled in (docs/adr/0053-form-scripts.md). */
@RunWith(AndroidJUnit4::class)
class FormScriptDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()
    private val restoration = StateRestorationTester(composeRule)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private val editor get() = composeRule.onNodeWithTag(FORM_FIELD_EDITOR_TAG)

    @Before
    fun open() {
        composeRule.enableAccessibilityChecks()
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle {
            viewModel.open {
                FormColumns.of(
                    listOf(listOf(FormsDocument.AMOUNT, FormsDocument.EMAIL), FormsDocument.PAGE_TWO),
                    0
                ).asSource("forms.pdf")
            }
        }
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, 2)), TIMEOUT_MS)
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aValueTheFormDoesNotTakeCanBeWrittenOn() {
        fake.formScripts = { edit, _ -> ScriptOutcome(refused = (edit as? DocumentEdit.FillField)?.value == "many") }
        fill(FormsDocument.AMOUNT, "many")
        awaitDialog()
        text(R.string.viewer_script_refused_number).assertIsDisplayed()
        // Said still once the screen is made again.
        restoration.emulateSavedInstanceStateRestore()
        awaitDialog()
        text(R.string.viewer_script_edit).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) && editorText() == "many" }
        editor.performTextReplacement("12")
        closeField()
        awaitValue(FormsDocument.AMOUNT, "12")
        assertThat(exists(DIALOG)).isFalse()
    }

    @Test
    fun aValueTheFormDoesNotTakeCanBeDiscarded() {
        fake.formScripts = { _, _ -> ScriptOutcome(listOf(ScriptMessage("Must be at most 5")), refused = true) }
        fill(FormsDocument.EMAIL, "9")
        awaitDialog()
        // In the form's words, said to be its own.
        text(R.string.viewer_script_refused_said).assertIsDisplayed()
        composeRule.onNodeWithText("Must be at most 5").assertIsDisplayed()
        text(R.string.viewer_script_discard).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(DIALOG) }
        assertThat(valueOf(FormsDocument.EMAIL)).isEmpty()
        assertThat(exists(hasTestTag(FORM_FIELD_EDITOR_TAG))).isFalse()
    }

    @Test
    fun aQuestionShowsItsButtonsAndItsAnswerDecides() {
        val question = ScriptMessage("Replace it?", ScriptButtons.YesNoCancel)
        fake.formScripts = { _, answers ->
            if (answers.isEmpty()) ScriptOutcome(question = question) else ScriptOutcome(refused = answers.single() != ScriptButton.Yes)
        }
        fill(FormsDocument.EMAIL, "a@b.c")
        awaitDialog()
        text(R.string.viewer_script_question).assertIsDisplayed()
        composeRule.onNodeWithText("Replace it?").assertIsDisplayed()
        for (button in listOf(R.string.viewer_script_cancel, R.string.viewer_script_no)) text(button).assertIsDisplayed()
        assertThat(valueOf(FormsDocument.EMAIL)).isEmpty()
        text(R.string.viewer_script_yes).performClick()
        awaitValue(FormsDocument.EMAIL, "a@b.c")
        assertThat(exists(DIALOG)).isFalse()
    }

    @Test
    fun aLongMessageScrollsAndIsSaidToBeTheDocuments() {
        val long = List(150) { "line $it" }.joinToString("\n")
        fake.formScripts = { _, _ -> ScriptOutcome(listOf(ScriptMessage(long), ScriptMessage("The end")), stopped = true) }
        fill(FormsDocument.EMAIL, "a@b.c")
        awaitDialog()
        text(R.string.viewer_script_message).assertIsDisplayed()
        composeRule.onNodeWithText("The end").performScrollTo().assertIsDisplayed()
        text(UiR.string.ui_ok).assertIsDisplayed().performClick()
        // Then that the form's scripts no longer run.
        composeRule.waitUntil(TIMEOUT_MS) { exists(hasText(string(R.string.viewer_script_stopped_title))) }
        text(UiR.string.ui_ok).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(DIALOG) }
        awaitValue(FormsDocument.EMAIL, "a@b.c")
    }

    private fun fill(widget: FormWidget, value: String) {
        composeRule.waitUntil(TIMEOUT_MS) { exists(hasTestTag(formFieldTag(widget.id))) }
        composeRule.onNodeWithTag(formFieldTag(widget.id)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FORM_FIELD_EDITOR_TAG), TIMEOUT_MS)
        editor.performTextReplacement(value)
        closeField()
    }

    private fun closeField() {
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) }
    }

    private fun editorText(): String? = editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun awaitDialog() = composeRule.waitUntil(TIMEOUT_MS) { exists(DIALOG) }

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun valueOf(widget: FormWidget): String =
        runBlocking { sessions.single().formWidgets(PageIndex(0)) }.single { it.id == widget.id }.value

    private fun awaitValue(widget: FormWidget, value: String) = composeRule.waitUntil(TIMEOUT_MS) { valueOf(widget) == value }

    private fun string(id: Int) = context.getString(id)

    private fun text(id: Int) = composeRule.onNodeWithText(string(id))

    private companion object {
        val DIALOG = hasTestTag(SCRIPT_DIALOG_TAG)
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
