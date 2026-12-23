// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Annotations already on a page selected, moved, resized, restyled, rewritten and deleted with the select tool, and ink
 * erased whole or in part (docs/adr/0044-selecting-and-erasing.md), each change one step that one undo takes back.
 */
@RunWith(AndroidJUnit4::class)
class SelectAndEraseTest {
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

    private val pageOne get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES))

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
        composeRule.runOnIdle { viewModel.open { AnnotationsDocument.fake.asSource(NAME) } }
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
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aTapSelectsWhatIsDrawnThereAndATapOnEmptyPaperSelectsNothing() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(SQUARE_MIDDLE)
        awaitMenu()
        tapOn(EMPTY_PAPER)
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
    }

    @Test
    fun draggingTheSelectionMovesItAndOneUndoPutsItBack() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(SQUARE_MIDDLE)
        awaitMenu()
        val page = pageBounds()
        hands.new().stroke(FINGER, screenOf(page, SQUARE_MIDDLE), screenOf(page, Point(SQUARE_MIDDLE.x, SQUARE_MIDDLE.y + DISTANCE)))

        val square = AnnotationsDocument.SQUARE.content.bounds
        awaitBounds(SQUARE, square.left, square.top + DISTANCE, square.right, square.bottom + DISTANCE)
        undo()
        awaitBounds(SQUARE, square.left, square.top, square.right, square.bottom)
    }

    @Test
    fun draggingACornerResizesTheSelection() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(SQUARE_MIDDLE)
        awaitMenu()
        val square = AnnotationsDocument.SQUARE.content.bounds
        // Just outside the corner: inside a box this small, a pointer moves it.
        val corner = Point(square.right + HANDLE_OFFSET, square.bottom + HANDLE_OFFSET)
        val page = pageBounds()
        hands.new().stroke(FINGER, screenOf(page, corner), screenOf(page, Point(corner.x + DISTANCE / 2, corner.y + DISTANCE / 2)))

        awaitBounds(SQUARE, square.left, square.top, square.right + DISTANCE / 2, square.bottom + DISTANCE / 2)
        assertThat(annotation(SQUARE)?.content?.borderWidth).isEqualTo(AnnotationsDocument.SQUARE.content.borderWidth)
    }

    @Test
    fun aLassoSelectsSeveralThatAreDeletedAsOneStep() {
        chooseTool(R.string.viewer_tool_select)
        val page = pageBounds()
        val corners = listOf(Point(60f, 120f), Point(440f, 120f), Point(440f, 470f), Point(60f, 470f), Point(60f, 130f))
        hands.new().run {
            down(FINGER, screenOf(page, corners.first()))
            for ((from, to) in corners.zipWithNext()) drag(FINGER, screenOf(page, from), screenOf(page, to))
            up(FINGER)
        }
        awaitMenu()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_delete)).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotation(SQUARE) == null && annotation(INK) == null }
        assertThat(annotation(TEXT_BOX)).isNotNull()
        undo()
        composeRule.waitUntil(TIMEOUT_MS) { annotation(SQUARE) != null && annotation(INK) != null }
    }

    @Test
    fun flatteningTheSelectionLeavesItDrawnButNoAnnotationAsOneStep() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(SQUARE_MIDDLE)
        awaitMenu()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_flatten)).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotation(SQUARE) == null }
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
        assertThat(annotation(INK)).isNotNull()
        // Drawn into the page, it is no longer there to select.
        tapOn(SQUARE_MIDDLE)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ANNOTATION_MENU_TAG).assertDoesNotExist()
        undo()
        composeRule.waitUntil(TIMEOUT_MS) { annotation(SQUARE) != null }
    }

    @Test
    fun theDeleteKeyDeletesTheSelection() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(SQUARE_MIDDLE)
        awaitMenu()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_FORWARD_DEL)

        composeRule.waitUntil(TIMEOUT_MS) { annotation(SQUARE) == null }
    }

    @Test
    fun aColorFromTheMenuRecolorsTheSelectionAndOneUndoTakesItBack() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(INK_MIDDLE)
        awaitMenu()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_style)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(SELECTION_STYLE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_color_red)).performScrollTo().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK)?.content?.color == RED }
        assertThat(annotation(INK)?.content?.ink).isEqualTo(AnnotationsDocument.INK.content.ink)
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(SELECTION_STYLE_SHEET_TAG), TIMEOUT_MS)
        undo()
        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK)?.content?.color == AnnotationsDocument.INK.content.color }
    }

    @Test
    fun aTextBoxsTextIsWrittenAgainFromTheMenu() {
        chooseTool(R.string.viewer_tool_select)
        tapOn(TEXT_BOX_MIDDLE)
        awaitMenu()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_edit_text)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(NOTE_FIELD_TAG).performTextReplacement(NEW_TEXT)
        composeRule.onNodeWithText(string(R.string.viewer_note_save)).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotation(TEXT_BOX)?.content?.text == NEW_TEXT }
    }

    @Test
    fun theEraserTakesAWholeStrokeItTouches() {
        chooseTool(R.string.viewer_tool_eraser)
        val page = pageBounds()
        hands.new().stroke(FINGER, screenOf(page, Point(290f, 400f)), screenOf(page, Point(410f, 400f)))

        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK) == null }
        assertThat(annotation(SQUARE)).isNotNull()
        undo()
        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK) != null }
    }

    @Test
    fun theEraserSetToTakeOnlyWhereItTouchesSplitsAStroke() {
        chooseTool(R.string.viewer_tool_eraser)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_eraser)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_eraser_partly)).performScrollTo().performClick()
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
        assertThat(annotating.erasePartly).isTrue()

        // Down through the stroke's peak, at (350, 352).
        val page = pageBounds()
        hands.new().stroke(FINGER, screenOf(page, Point(350f, 330f)), screenOf(page, Point(350f, 380f)))

        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK)?.content?.ink?.size == 2 }
        undo()
        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK)?.content?.ink == AnnotationsDocument.INK.content.ink }
    }

    @Test
    fun aStylussOtherEndErasesWhateverTheTool() {
        chooseTool(R.string.viewer_tool_pen)
        val page = pageBounds()
        hands.new().stroke(ERASER, screenOf(page, Point(290f, 400f)), screenOf(page, Point(410f, 400f)))

        composeRule.waitUntil(TIMEOUT_MS) { annotation(INK) == null }
        // It drew nothing.
        assertThat(annotations().map { it.id }).doesNotContain(INK)
        assertThat(annotations()).hasSize(AnnotationsDocument.PAGE_ONE.size - 1)
    }

    private fun chooseTool(label: Int) {
        composeRule.onNodeWithContentDescription(string(label)).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun tapOn(point: Point) {
        hands.new().tap(FINGER, screenOf(pageBounds(), point))
    }

    private fun awaitMenu() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
    }

    private fun undo() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_undo)).performClick()
    }

    private fun awaitBounds(id: AnnotationId, left: Float, top: Float, right: Float, bottom: Float) {
        composeRule.waitUntil(TIMEOUT_MS) {
            val bounds = annotation(id)?.content?.bounds ?: return@waitUntil false
            listOf(bounds.left - left, bounds.top - top, bounds.right - right, bounds.bottom - bottom).all { abs(it) < TOLERANCE }
        }
        assertWithMessage("bounds of $id").that(annotation(id)).isNotNull()
    }

    /** [point] of page one on screen, in the root's coordinates. */
    private fun screenOf(page: Rect, point: Point): Offset {
        val scale = page.width / A4_WIDTH
        return Offset(page.left + point.x * scale, page.top + point.y * scale)
    }

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    private fun annotations(): List<Annotation> = runBlocking { sessions.single().annotations(PageIndex(0)) }

    private fun annotation(id: AnnotationId): Annotation? = annotations().firstOrNull { it.id == id }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "annotations.pdf"
        const val AUTHOR = "Ana"
        const val PAGES = 2
        const val A4_WIDTH = 595f
        const val RED = 0xD32F2F
        const val NEW_TEXT = "Written again"

        /** How far, in points, a test drags. */
        const val DISTANCE = 100f

        /** How far outside a corner a test takes hold of its handle, in points. */
        const val HANDLE_OFFSET = 6f

        /** How near, in points, a box must come to where it was dragged: a pixel or two on screen. */
        const val TOLERANCE = 2.5f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        val SQUARE = AnnotationsDocument.SQUARE.id
        val INK = AnnotationsDocument.INK.id
        val TEXT_BOX = AnnotationsDocument.TEXT_BOX.id

        /** The middle of the square, which is filled. */
        val SQUARE_MIDDLE = Point(175f, 192f)

        /** On the ink's first line. */
        val INK_MIDDLE = Point(330f, 392f)
        val TEXT_BOX_MIDDLE = Point(200f, 522f)
        val EMPTY_PAPER = Point(500f, 300f)
    }
}
