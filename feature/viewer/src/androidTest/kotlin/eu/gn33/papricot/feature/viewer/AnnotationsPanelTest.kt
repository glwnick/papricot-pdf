// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The annotation list (docs/adr/0045-annotation-list.md): every annotation of a document listed by page with its text,
 * type, author and thread, filtered by type and author, a tap going to one and marking it, and the list following edits.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AnnotationsPanelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    /** The annotations document's two pages, the first and the last, with empty pages between. */
    private val document = FakeDocument(
        listOf(FakePage(annotations = AnnotationsDocument.PAGE_ONE)) + List(PAGES - 2) { FakePage() } +
            FakePage(annotations = AnnotationsDocument.PAGE_TWO),
    )

    private val shown get() = (viewModel.state.value as ViewerUiState.Showing).document

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("Opened by request") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("annotations.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun count(id: Int, quantity: Int, vararg args: Any) = context.resources.getQuantityString(id, quantity, *args)

    private fun click(label: String) {
        composeRule.waitUntilExactlyOneExists(hasContentDescription(label) or hasText(label), TIMEOUT_MS)
        composeRule.onNode(hasContentDescription(label) or hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Chooses [label] in a filter's menu, not a row of the list that says the same. */
    private fun choose(label: String) {
        val item = hasText(label) and !hasAnyAncestor(hasTestTag(ANNOTATIONS_TAG))
        composeRule.waitUntilExactlyOneExists(item, TIMEOUT_MS)
        composeRule.onNode(item).performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Taps the row whose title is [title]. */
    private fun tapRow(title: String) {
        list.performScrollToNode(hasText(title))
        composeRule.onNode(inList(title)).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openPanel() {
        click(string(R.string.viewer_more_options))
        click(string(R.string.viewer_annotations))
        awaitText(count(R.plurals.viewer_annotations_count, ROWS, ROWS))
    }

    private fun awaitText(text: String) = composeRule.waitUntilExactlyOneExists(hasText(text), TIMEOUT_MS)

    private val list get() = composeRule.onNodeWithTag(ANNOTATIONS_TAG)

    private fun inList(text: String) = hasText(text) and hasAnyAncestor(hasTestTag(ANNOTATIONS_TAG))

    private fun shownPage() = composeRule.onNodeWithTag(
        DOCUMENT_CANVAS_TAG
    ).fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test
    fun flatteningFromTheMenuAsksFirstThenEmptiesTheListAndUndoBringsItBack() {
        click(string(R.string.viewer_more_options))
        click(string(UiR.string.ui_tools))
        click(string(UiR.string.ui_tool_flatten))
        composeRule.waitUntilExactlyOneExists(hasTestTag(WHOLE_EDIT_DIALOG_TAG), TIMEOUT_MS)
        click(string(R.string.viewer_cancel))
        composeRule.waitUntilDoesNotExist(hasTestTag(WHOLE_EDIT_DIALOG_TAG), TIMEOUT_MS)
        assertThat(shown.changes.editState.canUndo).isFalse()

        click(string(R.string.viewer_more_options))
        click(string(UiR.string.ui_tools))
        click(string(UiR.string.ui_tool_flatten))
        click(string(R.string.viewer_flatten_confirm))
        awaitText(string(R.string.viewer_flattened))
        click(string(R.string.viewer_more_options))
        click(string(R.string.viewer_annotations))
        awaitText(string(R.string.viewer_annotations_none))

        click(string(R.string.viewer_undo))
        awaitText(count(R.plurals.viewer_annotations_count, ROWS, ROWS))
    }

    @Test
    fun everyAnnotationIsListedWithItsTextTypeAuthorAndThread() {
        openPanel()
        val separator = string(R.string.viewer_annotations_separator)
        for (text in listOf("A square", "A note", "Text box")) composeRule.onNode(inList(text)).assertExists()
        composeRule.onNode(inList(listOf(string(R.string.viewer_kind_rectangle), AnnotationsDocument.DANA).joinToString(separator)))
            .assertExists()
        // The note's reply and status are in its row, not rows of their own.
        val note = listOf(
            string(R.string.viewer_kind_note),
            AnnotationsDocument.DANA,
            count(R.plurals.viewer_note_replies, 1, 1),
            string(R.string.viewer_note_state_accepted),
        )
        composeRule.onNode(inList(note.joinToString(separator))).assertExists()
        composeRule.onNode(inList(AnnotationsDocument.REPLY.content.text)).assertDoesNotExist()
        // An annotation without text is named by its type; the last page's square is reached by scrolling.
        list.performScrollToNode(hasText(string(R.string.viewer_kind_rectangle)))
        composeRule.onNode(inList(string(R.string.viewer_kind_rectangle))).assertExists()
    }

    @Test
    fun filtersShowOneTypeAndOneAuthorAndClearTogether() {
        openPanel()
        composeRule.onNodeWithTag(ANNOTATIONS_TYPE_FILTER_TAG).performClick()
        choose(string(R.string.viewer_kind_rectangle))
        awaitText(count(R.plurals.viewer_annotations_shown, ROWS, 2, ROWS))

        composeRule.onNodeWithTag(ANNOTATIONS_AUTHOR_FILTER_TAG).performClick()
        choose(AnnotationsDocument.DANA)
        awaitText(count(R.plurals.viewer_annotations_shown, ROWS, 1, ROWS))
        composeRule.onNode(inList("A square")).assertExists()

        // The last page's rectangle has no author; no highlight is without one.
        composeRule.onNodeWithTag(ANNOTATIONS_AUTHOR_FILTER_TAG).performClick()
        choose(string(R.string.viewer_annotations_no_author))
        awaitText(count(R.plurals.viewer_annotations_shown, ROWS, 1, ROWS))
        composeRule.onNodeWithTag(ANNOTATIONS_TYPE_FILTER_TAG).performClick()
        choose(string(R.string.viewer_kind_highlight))
        awaitText(string(R.string.viewer_annotations_none_match))
        click(string(R.string.viewer_annotations_clear_filters))
        awaitText(count(R.plurals.viewer_annotations_count, ROWS, ROWS))
    }

    @Test
    fun aTapGoesToTheAnnotationAndMarksIt() {
        openPanel()
        tapRow(string(R.string.viewer_kind_rectangle))
        try {
            composeRule.waitUntil(TIMEOUT_MS) { shownPage() == pageOf(PAGES) }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("The document is on ${shownPage()}, not on ${pageOf(PAGES)}", e)
        }
        val marks = composeRule.runOnIdle { shown.contents.annotations.marks.on(PAGES - 1) }
        assertThat(marks.single().areas.single().bounds).isEqualTo(AnnotationsDocument.PAGE_TWO.single().content.bounds)
        // The sheet closed as the reader went.
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATIONS_TAG), TIMEOUT_MS)
    }

    @Test
    fun theListFollowsAnEdit() {
        openPanel()
        runBlocking(Dispatchers.Main) {
            val _ = shown.file.edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationsDocument.SQUARE.id)))
        }
        awaitText(count(R.plurals.viewer_annotations_count, ROWS - 1, ROWS - 1))
        composeRule.onNode(inList("A square")).assertDoesNotExist()
    }

    private companion object {
        const val PAGES = 10

        /** Page one's annotations but the note's reply and status, and the last page's square. */
        const val ROWS = 8
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
