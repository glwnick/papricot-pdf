// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Notes on the pages, their threads, and the note tool of annotate mode (docs/adr/0043-notes.md). */
@RunWith(AndroidJUnit4::class)
class NoteTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the tests can read their annotations. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private var annotating by mutableStateOf(Annotating(author = AUTHOR))
    private val hands = Hands(composeRule)

    private val noteOnPage = hasContentDescription(string(R.string.viewer_note_by, AnnotationsDocument.DANA), substring = true)

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        // The annotations of annotations.pdf, without its signature field, which would ask before the first edit.
        val document = FakeDocument(listOf(FakePage(annotations = AnnotationsDocument.PAGE_ONE), FakePage()))
        composeRule.runOnIdle { viewModel.open { document.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    annotating = annotating,
                    onAnnotatingChange = { change -> annotating = change(annotating) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
    }

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aNoteOnThePageIsNamedForTalkBackAndOpensItsThread() {
        composeRule.waitUntilExactlyOneExists(noteOnPage, TIMEOUT_MS)
        val described = composeRule.onNode(noteOnPage).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertThat(described).isEqualTo("Note by Dana Levi. A note. 1 reply. Accepted")
        openNote()
        for (shown in listOf(AnnotationsDocument.DANA, "A note", "Answer: כן", string(R.string.viewer_note_state_by, "Accepted", "Sam"))) {
            composeRule.onNodeWithText(shown).performScrollTo().assertExists()
        }
        // The hidden status is no reply.
        composeRule.onNodeWithText(pluralOf(1)).performScrollTo().assertExists()
    }

    @Test
    fun aReplyIsWrittenUnderTheReadersNameInTheNotesLook() {
        openNote()
        composeRule.onNodeWithText(string(R.string.viewer_note_reply_action)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(NOTE_FIELD_TAG).performTextInput(REPLY)
        composeRule.onNodeWithText(string(R.string.viewer_note_reply_send)).performClick()

        val reply = awaitAnnotation { it.content.text == REPLY }.content
        assertThat(reply.kind).isEqualTo(AnnotationKind.Text)
        assertThat(reply.inReplyTo).isEqualTo(AnnotationsDocument.NOTE.id)
        assertThat(reply.author).isEqualTo(AUTHOR)
        assertThat(reply.bounds).isEqualTo(AnnotationsDocument.NOTE.content.bounds)
        assertThat(reply.icon).isEqualTo(NoteIcon.Comment)
        assertThat(reply.state).isNull()
        // The open thread shows it as soon as it is written.
        composeRule.waitUntilExactlyOneExists(hasText(REPLY), TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(hasText(pluralOf(2)), TIMEOUT_MS)
    }

    @Test
    fun aStatusIsAHiddenReplyThatTheThreadShows() {
        openNote()
        composeRule.onNodeWithText(string(R.string.viewer_note_status)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_note_state_completed)), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_note_state_completed)).performClick()

        val status = awaitAnnotation { it.content.state == NoteState.Completed }.content
        assertThat(status.inReplyTo).isEqualTo(AnnotationsDocument.NOTE.id)
        assertThat(status.text).isEqualTo(string(R.string.viewer_note_state_set_by, "Completed", AUTHOR))
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_note_state_by, "Completed", AUTHOR)), TIMEOUT_MS)
        // Still one reply: a status is none.
        composeRule.onNodeWithText(pluralOf(1)).performScrollTo().assertExists()
    }

    @Test
    fun deletingANoteDeletesItsThreadAndUndoBringsItBack() {
        openNote()
        composeRule.onAllNodesWithContentDescription(string(R.string.viewer_note_more))[0].performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_note_delete)), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_note_delete)).performClick()

        composeRule.waitUntilDoesNotExist(hasTestTag(NOTE_SHEET_TAG), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { annotations().none { it.content.kind == AnnotationKind.Text } }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_note_deleted)), TIMEOUT_MS)
        composeRule.waitUntilDoesNotExist(noteOnPage, TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_undo)).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotations().count { it.content.kind == AnnotationKind.Text } == THREAD_SIZE }
        composeRule.waitUntilExactlyOneExists(noteOnPage, TIMEOUT_MS)
    }

    @Test
    fun theNoteToolAddsANoteWhereTappedOnceItHasText() {
        startNoteTool()
        val page = pageBounds()
        val tap = Offset(page.left + page.width * 0.25f, page.top + page.height * 0.4f)
        hands.new().tap(FINGER, tap)
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        // Nothing is added before the note has text.
        val add = composeRule.onNodeWithText(string(R.string.viewer_note_add))
        add.assertIsNotEnabled()
        composeRule.onNodeWithTag(NOTE_FIELD_TAG).performTextInput(NEW_NOTE)
        add.performClick()

        val note = awaitAnnotation { it.content.text == NEW_NOTE }.content
        val shipped = AnnotatingTool.Note.shipped
        assertThat(note.kind).isEqualTo(AnnotationKind.Text)
        assertThat(note.inReplyTo).isNull()
        assertThat(note.author).isEqualTo(AUTHOR)
        assertThat(note.icon).isEqualTo(shipped.icon)
        assertThat(note.color).isEqualTo(shipped.color)
        val scale = page.width / A4_WIDTH
        val middle = page.topLeft + Offset(note.bounds.left + note.bounds.right, note.bounds.top + note.bounds.bottom) * (scale / 2)
        assertThat((middle - tap).getDistance()).isLessThan(scale)
        assertThat(note.bounds.right - note.bounds.left).isEqualTo(NOTE_SIZE)
    }

    @Test
    fun aNoteWrittenWithoutTextIsNone() {
        startNoteTool()
        val page = pageBounds()
        hands.new().tap(FINGER, Offset(page.left + page.width * 0.25f, page.top + page.height * 0.4f))
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_cancel)).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        assertThat(annotations().count { it.content.kind == AnnotationKind.Text }).isEqualTo(THREAD_SIZE)
    }

    @Test
    fun withTheNoteToolATapOnANoteOpensIt() {
        startNoteTool()
        composeRule.waitUntilExactlyOneExists(noteOnPage, TIMEOUT_MS)
        val note = composeRule.onNode(noteOnPage).fetchSemanticsNode().boundsInRoot
        hands.new().tap(FINGER, note.center)
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(NOTE_FIELD_TAG).assertDoesNotExist()
    }

    @Test
    fun withThePenATapOnANoteOpensItAndADragFromItDraws() {
        startTool(R.string.viewer_tool_pen)
        composeRule.waitUntilExactlyOneExists(noteOnPage, TIMEOUT_MS)
        val note = composeRule.onNode(noteOnPage).fetchSemanticsNode().boundsInRoot
        val inks = annotations().count { it.content.kind == AnnotationKind.Ink }
        hands.new().tap(FINGER, note.center)
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_SHEET_TAG), TIMEOUT_MS)
        assertThat(annotations().count { it.content.kind == AnnotationKind.Ink }).isEqualTo(inks)
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(NOTE_SHEET_TAG), TIMEOUT_MS)

        val hand = hands.new()
        hand.down(FINGER, note.center)
        hand.drag(FINGER, note.center, note.center + Offset(note.width * 3, note.height * 3))
        hand.up(FINGER)
        composeRule.waitUntil(TIMEOUT_MS) { annotations().count { it.content.kind == AnnotationKind.Ink } == inks + 1 }
        composeRule.onNodeWithTag(NOTE_SHEET_TAG).assertDoesNotExist()
    }

    private fun openNote() {
        composeRule.waitUntilExactlyOneExists(noteOnPage, TIMEOUT_MS)
        composeRule.onNode(noteOnPage).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun startNoteTool() {
        startTool(R.string.viewer_tool_note)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_note_hint)), TIMEOUT_MS)
    }

    private fun startTool(label: Int) {
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        // On a narrow phone the tools scroll to it.
        composeRule.onNodeWithContentDescription(string(label)).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun pageBounds(): Rect =
        composeRule.onNodeWithContentDescription(string(R.string.viewer_page_of, 1, PAGES)).fetchSemanticsNode().boundsInRoot

    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotation(matches: (Annotation) -> Boolean): Annotation {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().any(matches) }
        return annotations().single(matches)
    }

    private fun pluralOf(count: Int) = context.resources.getQuantityString(R.plurals.viewer_note_replies, count, count)

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "notes.pdf"
        const val AUTHOR = "Ana"
        const val REPLY = "Agreed, with one change"
        const val NEW_NOTE = "Look at this again"
        const val PAGES = 2
        const val A4_WIDTH = 595f
        const val NOTE_SIZE = 16f

        /** The note, its reply and its status. */
        const val THREAD_SIZE = 3
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
