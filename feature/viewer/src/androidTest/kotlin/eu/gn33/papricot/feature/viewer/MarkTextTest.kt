// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import eu.gn33.papricot.core.model.Rect as PageRect

/**
 * Marking text (docs/adr/0039-text-markup.md): from the menu of selected text, and with annotate mode's text tool, as
 * markup annotations over the characters, in the direction they are read, in the style the settings give.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MarkTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the tests can read their annotations. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private lateinit var document: FakeDocument
    private var annotating by mutableStateOf(Annotating(author = AUTHOR))

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    private fun open(opened: FakeDocument = DOCUMENT) {
        document = opened
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { opened.asSource("words.pdf") } }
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
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageOf(0)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    private fun string(id: Int) = context.getString(id)

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page + 1, document.pages.size)

    /** The place of the letter at [index] of the line at [line] of page 1, on the canvas. */
    private fun place(index: Float, line: Int): Offset {
        val node = composeRule.onNodeWithContentDescription(pageOf(0)).fetchSemanticsNode()
        val shown = Rect(node.positionInRoot, node.size.toSize())
        val scale = shown.width / FakePage.A4.width
        val canvas = canvas.fetchSemanticsNode().positionInRoot
        return shown.topLeft - canvas + Offset((LEFT + index * LETTER) * scale, (TOP + line * LEADING + HEIGHT / 2) * scale)
    }

    private fun longPress(index: Float, line: Int) {
        val place = place(index, line)
        canvas.performTouchInput { longClick(place, LONG_PRESS_MS) }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_selection_start)), TIMEOUT_MS)
    }

    /** In the menu, a window of Android's own. Compose, which shows it, goes on only while it is the one that waits. */
    private fun menuItem(text: String): UiObject2 {
        composeRule.waitUntil("\"$text\" in the menu", TIMEOUT_MS) { device.hasObject(By.text(text)) }
        // A touch while the menu still appears goes to the page behind it.
        device.waitForIdle()
        return device.findObject(By.text(text))
    }

    /** Opens the menu's overflow, where what does not fit goes, unless [text] is in sight. */
    private fun inOverflow(text: String): UiObject2 {
        menuItem(string(android.R.string.copy))
        // Android's own button, not the viewer's menu, which is "More options" too.
        if (!device.hasObject(By.text(text))) device.findObject(By.res("android", "overflow")).click()
        return menuItem(text)
    }

    private fun annotations(): List<Annotation> =
        runBlocking { document.pages.indices.flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil("$count annotations", TIMEOUT_MS) { annotations().size == count }
        return annotations()
    }

    /** That [quad] is the area of the letters [first] until [end] of the line at [line], read in [direction]. */
    private fun assertCovers(quad: Quad, first: Int, end: Int, line: Int = 0, rightToLeft: Boolean = false) {
        val top = TOP + line * LEADING
        val area = Quad.of(PageRect(LEFT + first * LETTER, top, LEFT + end * LETTER, top + HEIGHT))
        val expected = if (rightToLeft) area.reversed() else area
        for ((corner, wanted) in listOf(
            quad.upperLeft to expected.upperLeft,
            quad.upperRight to expected.upperRight,
            quad.lowerLeft to expected.lowerLeft,
            quad.lowerRight to expected.lowerRight
        )) {
            assertThat(abs(corner.x - wanted.x) + abs(corner.y - wanted.y)).isLessThan(POINT_TOLERANCE)
        }
    }

    @Test
    fun aSelectedWordIsHighlightedFromItsMenuAndTheSelectionGoes() {
        open()
        longPress(8f, line = 0)
        menuItem(string(R.string.viewer_mark_highlight)).click()
        val marked = awaitAnnotations(1).single()
        assertThat(runBlocking { sessions.single().annotations(PageIndex(0)) }).containsExactly(marked)
        val content = marked.content
        assertThat(content.kind).isEqualTo(AnnotationKind.Highlight)
        assertCovers(content.quads.single(), first = 6, end = 12)
        val shipped = AnnotatingTool.TextHighlight.shipped
        assertThat(content.color).isEqualTo(shipped.color)
        assertThat(content.opacity).isEqualTo(shipped.opacity)
        assertThat(content.author).isEqualTo(AUTHOR)
        composeRule.waitUntilDoesNotExist(hasContentDescription(string(R.string.viewer_selection_start)), TIMEOUT_MS)
    }

    @Test
    fun eachMarkIsInTheMenuInItsOwnStyle() {
        annotating = annotating.copy(styles = mapOf(AnnotatingTool.StrikeOut to AnnotatingTool.StrikeOut.shipped.copy(color = 0x7B1FA2)))
        open()
        val marks = listOf(
            R.string.viewer_mark_underline to AnnotationKind.Underline,
            R.string.viewer_mark_strikeout to AnnotationKind.StrikeOut,
            R.string.viewer_mark_squiggly to AnnotationKind.Squiggly,
        )
        for ((index, mark) in marks.withIndex()) {
            val (label, kind) = mark
            longPress(8f, line = index)
            inOverflow(string(label)).click()
            val made = awaitAnnotations(index + 1).last().content
            assertThat(made.kind).isEqualTo(kind)
            val word = LINES[index].split(' ')[1]
            val first = LINES[index].indexOf(word)
            assertCovers(made.quads.single(), first, first + word.length, line = index)
            composeRule.waitUntilDoesNotExist(hasContentDescription(string(R.string.viewer_selection_start)), TIMEOUT_MS)
        }
        assertThat(annotations()[1].content.color).isEqualTo(0x7B1FA2)
        assertThat(annotations()[2].content.color).isEqualTo(AnnotatingTool.Squiggly.shipped.color)
    }

    @Test
    fun textFromRightToLeftIsMarkedFromTheRight() {
        val line = FakeTextRun("שלום עולם", PageRect(LEFT, TOP, LEFT + 9 * LETTER, TOP + HEIGHT), rightToLeft = true)
        open(FakeDocument(listOf(FakePage(text = listOf(line)))))
        // The second word, on the left.
        longPress(2f, line = 0)
        inOverflow(string(R.string.viewer_mark_underline)).click()
        val quad = awaitAnnotations(1).single().content.quads.single()
        assertCovers(quad, first = 0, end = 4, rightToLeft = true)
    }

    @Test
    fun aSelectionOverTooManyPagesIsNotMarked() {
        open(FakeDocument(List(TextMarker.MAX_MARKED_PAGES + 1) { DOCUMENT.pages.first() }))
        longPress(8f, line = 0)
        menuItem(string(android.R.string.selectAll)).click()
        composeRule.waitUntil("the menu again", TIMEOUT_MS) {
            device.hasObject(By.text(string(android.R.string.copy))) && !device.hasObject(By.text(string(android.R.string.selectAll)))
        }
        assertThat(device.hasObject(By.text(string(R.string.viewer_mark_highlight)))).isFalse()
    }

    @Test
    fun theTextToolMarksTheTextAFingerMovesOverInTheChosenMark() {
        open()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_annotate)).performClick()
        val tool = composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_text))
        tool.performScrollTo().performClick()
        tool.assertIsSelected()

        // From "second" on the first line to the middle of "fifth" on the next.
        markWithAFinger(from = place(6.2f, line = 0), to = place(10.8f, line = 1))
        val highlight = awaitAnnotations(1).single().content
        assertThat(highlight.kind).isEqualTo(AnnotationKind.Highlight)
        assertThat(highlight.quads).hasSize(2)
        assertCovers(highlight.quads[0], first = 6, end = LINES[0].length, line = 0)
        assertCovers(highlight.quads[1], first = 0, end = 11, line = 1)
        assertThat(highlight.author).isEqualTo(AUTHOR)

        // Its style sheet chooses the mark, which the settings keep.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_mark)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_mark_squiggly)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { annotating.textMark == AnnotatingTool.Squiggly }
        composeRule.onNodeWithText(string(R.string.viewer_style_width)).assertDoesNotExist()
        device.pressBack()
        composeRule.waitUntilDoesNotExist(hasContentDescription(string(R.string.viewer_mark_squiggly)), TIMEOUT_MS)

        // Backwards, from the end of "eighth" to the start of "seventh".
        markWithAFinger(from = place(14f, line = 2), to = place(0f, line = 2))
        val squiggly = awaitAnnotations(2).last().content
        assertThat(squiggly.kind).isEqualTo(AnnotationKind.Squiggly)
        assertCovers(squiggly.quads.single(), first = 0, end = LINES[2].length, line = 2)
    }

    @Test
    fun aTapWithTheTextToolMarksNothing() {
        open()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_annotate)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_text)).performScrollTo().performClick()
        val place = place(8f, line = 0)
        canvas.performTouchInput {
            down(place)
            up()
        }
        composeRule.waitForIdle()
        assertThat(annotations()).isEmpty()
    }

    private fun markWithAFinger(from: Offset, to: Offset) {
        canvas.performTouchInput {
            down(from)
            repeat(STEPS) { moveTo(from + (to - from) * ((it + 1f) / STEPS)) }
            up()
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val AUTHOR = "Alex"
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val LONG_PRESS_MS = 800L
        const val STEPS = 10
        const val POINT_TOLERANCE = 0.05f

        /** In points: the letters of the pages' text are as wide as each other. */
        const val LEFT = 80f
        const val TOP = 100f
        const val LETTER = 20f
        const val HEIGHT = 24f
        const val LEADING = 30f

        val LINES = listOf("first second third", "fourth fifth sixth", "seventh eighth")
        val DOCUMENT = FakeDocument(
            List(3) {
                FakePage(
                    text = LINES.mapIndexed { index, line ->
                        val top = TOP + index * LEADING
                        FakeTextRun(line, PageRect(LEFT, top, LEFT + line.length * LETTER, top + HEIGHT))
                    },
                )
            },
        )
    }
}
