// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/**
 * What the viewer does with a form as a whole (docs/adr/0054-reset-flatten-xfa.md): resetting and flattening it from the
 * menu, telling of required fields before a save, and saying what an XFA form is.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class WholeFormTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "whole-form-test"))
    private lateinit var viewModel: ViewerViewModel

    private val shown get() = (viewModel.state.value as ViewerUiState.Showing).document

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
        files.directory.deleteRecursively()
    }

    private fun open(document: FakeDocument = FORM) {
        files.documents[FILE] = byteArrayOf(1)
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("Opened by request") },
            files,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        val request = object : DocumentRequest {
            override val uri = FILE
            override suspend fun open(): DocumentSource = document.asSource("form.pdf")
        }
        composeRule.runOnIdle { viewModel.open(request) }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        // Learned a moment after the document shows: until then it is not known to be saved into its file.
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.writable }
    }

    private fun string(id: Int) = context.getString(id)

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun click(id: Int) {
        val label = hasContentDescription(string(id)) or hasText(string(id))
        composeRule.waitUntilExactlyOneExists(label, TIMEOUT_MS)
        composeRule.onNode(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun chooseInMenu(id: Int) {
        click(R.string.viewer_more_options)
        click(id)
    }

    private fun chooseTool(id: Int) {
        chooseInMenu(UiR.string.ui_tools)
        click(id)
    }

    private fun edit(edit: DocumentEdit) = runBlocking(Dispatchers.Main) {
        val _ = shown.file.edit(edit)
    }

    private fun fillName() = edit(DocumentEdit.FillField(PageIndex(0), FormsDocument.NAME.id, FILLED))

    private fun name(): String? = runBlocking(Dispatchers.Main) {
        shown.contents.fieldList.rows.firstOrNull { it.id == FormsDocument.NAME.id }?.holds
    }

    private fun awaitName(value: String?) {
        composeRule.runOnIdle { shown.contents.fieldList.open() }
        composeRule.waitUntil(TIMEOUT_MS) { name() == value }
    }

    @Test
    fun resettingAsksFirstAndIsTakenBackWithUndo() {
        open()
        fillName()
        chooseTool(UiR.string.ui_tool_reset_form)
        composeRule.waitUntilExactlyOneExists(hasTestTag(WHOLE_EDIT_DIALOG_TAG), TIMEOUT_MS)
        click(R.string.viewer_cancel)
        composeRule.waitUntilDoesNotExist(hasTestTag(WHOLE_EDIT_DIALOG_TAG), TIMEOUT_MS)
        awaitName(FILLED)

        chooseTool(UiR.string.ui_tool_reset_form)
        click(R.string.viewer_reset_form_confirm)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_reset_form_done)), TIMEOUT_MS)
        awaitName("")
        click(R.string.viewer_undo)
        awaitName(FILLED)
    }

    @Test
    fun aFlattenedFormIsNoLongerOfferedToFillInUntilUndo() {
        open()
        fillName()
        chooseTool(UiR.string.ui_tool_flatten_form)
        click(R.string.viewer_flatten_confirm)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_flatten_form_done)), TIMEOUT_MS)
        // The way into the mode stays, as any document can be signed by hand.
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { !shown.hasForm } }

        click(R.string.viewer_undo)
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { shown.hasForm } }
        awaitName(FILLED)
    }

    @Test
    fun aDocumentWithoutAFormOffersNeither() {
        open(FakeDocument(listOf(FakePage())))
        chooseInMenu(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasText(string(UiR.string.ui_tool_flatten)), TIMEOUT_MS)
        assertThat(exists(hasText(string(UiR.string.ui_tool_reset_form)))).isFalse()
        assertThat(exists(hasText(string(UiR.string.ui_tool_flatten_form)))).isFalse()
    }

    @Test
    fun savingWithRequiredFieldsEmptyTellsFirstAndSavesAnyway() {
        open()
        fillName()
        chooseInMenu(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasTestTag(MISSING_FIELDS_DIALOG_TAG), TIMEOUT_MS)
        composeRule.onNode(hasText(context.resources.getQuantityString(R.plurals.viewer_missing_text, 1, 1))).assertExists()
        assertThat(shown.changes.saves).isEqualTo(0)
        click(R.string.viewer_missing_save)
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.saves == 1 }
        composeRule.waitUntilDoesNotExist(hasTestTag(MISSING_FIELDS_DIALOG_TAG), TIMEOUT_MS)

        // Told once: a later save of something else is not held up again.
        edit(DocumentEdit.FlattenAllAnnotations)
        composeRule.runOnIdle { shown.file.save() }
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.saves == 2 }
    }

    @Test
    fun theFieldsStillMissingAreShownInstead() {
        open()
        fillName()
        chooseInMenu(R.string.viewer_save)
        click(R.string.viewer_missing_show)
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_LIST_MISSING_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(FIELD_LIST_MISSING_TAG).assertIsSelected()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_LIST_TAG), TIMEOUT_MS)
        assertThat(shown.changes.saves).isEqualTo(0)
    }

    @Test
    fun aFormWithEveryRequiredFieldFilledInIsSavedAtOnce() {
        open()
        edit(DocumentEdit.FillField(PageIndex(0), FormsDocument.EMAIL.id, "sam@example.org"))
        chooseInMenu(R.string.viewer_save)
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.saves == 1 }
        assertThat(exists(hasTestTag(MISSING_FIELDS_DIALOG_TAG))).isFalse()
    }

    @Test
    fun anXfaFormWithAStandardVersionSaysThatThisOneIsFilledIn() {
        open(FORM.copy(xfa = XfaForm.Static))
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_form_notice_xfa)), TIMEOUT_MS)
        click(R.string.viewer_form_notice_action)
        composeRule.waitUntilExactlyOneExists(hasTestTag(FILL_TOP_BAR_TAG), TIMEOUT_MS)
    }

    @Test
    fun anXfaFormWithNoOtherVersionSaysThatItCannotBeShown() {
        open(FakeDocument(listOf(FakePage()), xfa = XfaForm.Dynamic))
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_form_notice_xfa_only)), TIMEOUT_MS)
        assertThat(exists(hasText(string(R.string.viewer_form_notice_action)))).isFalse()
        chooseInMenu(R.string.viewer_properties_menu)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_properties_form_xfa_only)), TIMEOUT_MS)
    }

    private companion object {
        const val FILE = "content://test/form.pdf"
        const val FILLED = "Sam Cohen"
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024

        /** A form with one required field, which is empty. */
        val FORM = FormColumns.of(listOf(listOf(FormsDocument.NAME, FormsDocument.EMAIL, FormsDocument.AGREE)))
    }
}
