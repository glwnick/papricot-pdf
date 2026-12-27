// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.Tool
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
 * The tools for an open document (docs/adr/0073-tools-and-document-details.md): which are offered, starting with the one the
 * document was picked for, and changing what the document says of itself.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DocumentToolsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "document-tools-test"))
    private lateinit var viewModel: ViewerViewModel

    private val restoration = StateRestorationTester(composeRule)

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

    private fun open(document: FakeDocument = DOCUMENT, tool: Tool? = null) {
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
            override suspend fun open(): DocumentSource = document.asSource("report.pdf")
        }
        composeRule.runOnIdle { viewModel.open(request) }
        // The screen's own, which Android keeps as it does what the screen saves.
        val kept = SavedStateHandle()
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                    startWith = remember { StartingTool(tool, kept) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.writable }
    }

    private fun string(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun click(id: Int) {
        val label = hasContentDescription(string(id)) or hasText(string(id))
        composeRule.waitUntilExactlyOneExists(label, TIMEOUT_MS)
        composeRule.onNode(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openTools() {
        click(R.string.viewer_more_options)
        click(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
    }

    private fun assertOffered(vararg tools: Tool) {
        openTools()
        for (tool in Tool.entries) {
            val row = composeRule.onNode(hasText(string(tool.title)) and hasClickAction())
            if (tool in tools) row.assertExists(tool.name) else row.assertDoesNotExist()
        }
    }

    private fun field(label: Int) = composeRule.onNode(hasSetTextAction() and hasText(string(label)))

    private fun awaitDetails() = composeRule.waitUntilExactlyOneExists(hasTestTag(DETAILS_TITLE_TAG) and isEnabled(), TIMEOUT_MS)

    private fun details() = runBlocking(Dispatchers.Main) { shown.contents.readDetails() }

    @Test
    fun onlyWhatTheDocumentCanTakeIsOffered() {
        open()
        assertOffered(
            Tool.Organize,
            Tool.Split,
            Tool.SaveAsPictures,
            Tool.Compress,
            Tool.Protect,
            Tool.Redact,
            Tool.HiddenData,
            Tool.Details,
            Tool.FlattenAnnotations,
        )
    }

    @Test
    fun aSinglePageIsNotSplitAndAFormHasItsOwnTools() {
        open(FormColumns.of(listOf(listOf(FormsDocument.NAME, FormsDocument.AGREE))))
        assertOffered(
            Tool.Organize,
            Tool.SaveAsPictures,
            Tool.Compress,
            Tool.Protect,
            Tool.Redact,
            Tool.HiddenData,
            Tool.Details,
            Tool.FlattenAnnotations,
            Tool.FlattenForm,
            Tool.ResetForm,
        )
    }

    @Test
    fun detailsAreChangedAsOneStepAndShownInTheProperties() {
        open()
        openTools()
        click(Tool.Details.title)
        awaitDetails()
        composeRule.onNodeWithTag(DETAILS_TITLE_TAG).assert(hasText(TITLE))
        composeRule.onNodeWithTag(DETAILS_TITLE_TAG).performTextReplacement(NEW_TITLE)
        field(R.string.viewer_properties_author).performTextReplacement("")
        field(R.string.viewer_properties_keywords).performScrollTo().performTextReplacement("one, two")
        // What was typed stays when the screen turns, though the details are not read again.
        restoration.emulateSavedInstanceStateRestore()
        awaitDetails()
        composeRule.onNodeWithTag(DETAILS_TITLE_TAG).assert(hasText(NEW_TITLE))
        click(R.string.viewer_details_change)

        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_details_changed)), TIMEOUT_MS)
        val changed = DocumentMetadata(title = NEW_TITLE, subject = SUBJECT, keywords = "one, two")
        assertThat(details()).isEqualTo(changed)
        click(R.string.viewer_undo)
        composeRule.waitUntil(TIMEOUT_MS) { details() == DOCUMENT.metadata }

        runBlocking(Dispatchers.Main) { val _ = shown.file.redo() }
        click(R.string.viewer_more_options)
        click(R.string.viewer_properties_menu)
        composeRule.waitUntilExactlyOneExists(hasText(NEW_TITLE), TIMEOUT_MS)
        composeRule.onNode(hasText(AUTHOR)).assertDoesNotExist()
        // The way to change them is beside them.
        click(Tool.Details.title)
        awaitDetails()
    }

    @Test
    fun aTextLongerThanADocumentTakesIsCut() {
        open()
        openTools()
        click(Tool.Details.title)
        awaitDetails()
        composeRule.onNodeWithTag(DETAILS_TITLE_TAG).performTextReplacement("x".repeat(LONG))
        click(R.string.viewer_details_change)
        composeRule.waitUntil(TIMEOUT_MS) { details().title == "x".repeat(DocumentMetadata.MAX_TEXT) }
    }

    @Test
    fun changingNothingIsNoStep() {
        open()
        openTools()
        click(Tool.Details.title)
        awaitDetails()
        click(R.string.viewer_details_change)
        composeRule.waitUntilDoesNotExist(hasTestTag(DETAILS_TITLE_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        assertThat(shown.changes.editState.canUndo).isFalse()
    }

    @Test
    fun theToolTheDocumentWasPickedForStartsOnce() {
        open(tool = Tool.Split)
        composeRule.waitUntilExactlyOneExists(hasTestTag(SPLIT_CONFIRM_TAG), TIMEOUT_MS)
        click(R.string.viewer_cancel)
        composeRule.waitUntilDoesNotExist(hasTestTag(SPLIT_CONFIRM_TAG), TIMEOUT_MS)
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertDoesNotExist()
    }

    @Test
    fun aToolTheDocumentCannotTakeIsToldSo() {
        open(DOCUMENT.copy(pages = listOf(FakePage())), tool = Tool.Split)
        val told = string(R.string.viewer_tool_not_offered, string(Tool.Split.title))
        composeRule.waitUntilExactlyOneExists(hasText(told), TIMEOUT_MS)
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertDoesNotExist()
    }

    private companion object {
        const val FILE = "content://files/report.pdf"
        const val TITLE = "A report"
        const val AUTHOR = "Sam Rivera"
        const val SUBJECT = "Figures"

        /** Right to left, with a letter outside Unicode's first plane. */
        const val NEW_TITLE = "דוח שנתי 📚"
        const val LONG = 150_000
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64_000_000L
        val DOCUMENT = FakeDocument(
            List(3) { FakePage() },
            metadata = DocumentMetadata(title = TITLE, author = AUTHOR, subject = SUBJECT),
        )
    }
}
