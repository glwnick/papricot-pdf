// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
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
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.TEXT_BOX_FIELD_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Text boxes and callouts written with the text box tool of annotate mode (docs/adr/0042-text-boxes.md). */
@RunWith(AndroidJUnit4::class)
class TextBoxTest {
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
    private val field get() = composeRule.onNodeWithTag(TEXT_BOX_FIELD_TAG)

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
        composeRule.runOnIdle { viewModel.open { FakeDocument(List(PAGES) { FakePage() }).asSource(NAME) } }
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
        // On a narrow phone the tools scroll to it.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_text_box)).performScrollTo().performClick()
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
    fun aTapOpensABoxThereAndATapElsewhereWritesWhatWasTypedInTheShippedStyle() {
        assertHint(R.string.viewer_text_box_hint_box)
        val page = pageBounds()
        val tap = at(page, 0.3f, 0.3f)
        hands.new().tap(FINGER, tap)
        awaitField().performTextInput(NOTE)
        assertThat(annotations()).isEmpty()
        hands.new().tap(FINGER, at(page, 0.5f, 0.8f))

        val written = awaitAnnotations(1).single().content
        assertThat(written.kind).isEqualTo(AnnotationKind.FreeText)
        assertThat(written.text).isEqualTo(NOTE)
        assertThat(written.author).isEqualTo(AUTHOR)
        val shipped = AnnotatingTool.TextBox.shipped
        assertThat(written.color).isEqualTo(shipped.color)
        assertThat(written.fontSize).isEqualTo(shipped.fontSize)
        assertThat(written.interiorColor).isNull()
        assertThat(written.borderWidth).isEqualTo(0f)
        assertThat(written.callout).isNull()
        // Its first line is around where the tap was, its text from there on.
        val tapped = pointsOf(page, tap)
        assertNear(written.bounds.left, tapped.x)
        assertThat(written.bounds.top).isLessThan(tapped.y)
        assertThat(written.bounds.top).isGreaterThan(tapped.y - shipped.fontSize)
        // The tap that finished it opened no other box.
        composeRule.waitForIdle()
        assertThat(fieldIsOpen()).isFalse()
    }

    @Test
    fun enterOpensABoxInTheMiddleOfTheScreenAndTheCanvasFinishesIt() {
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
        canvas.requestFocus()
        canvas.performKeyInput { pressKey(Key.Enter) }
        awaitField().performTextInput(NOTE)
        // As TalkBack and Switch Access do.
        canvas.assert(hasClickLabel(string(R.string.viewer_text_box_finish))).performSemanticsAction(SemanticsActions.OnClick)
        val written = awaitAnnotations(1).single().content
        assertThat(written.text).isEqualTo(NOTE)
        assertNear(written.bounds.left, A4_WIDTH / 2)
    }

    @Test
    fun aCalloutCanBeAddedWithoutDraggingToo() {
        openStyleSheet()
        choose(string(R.string.viewer_text_box_callout))
        closeStyleSheet()
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
        canvas.assert(hasClickLabel(string(R.string.viewer_place_in_middle))).performSemanticsAction(SemanticsActions.OnClick)
        awaitField().performTextInput(NOTE)
        canvas.performSemanticsAction(SemanticsActions.OnClick)
        val target = checkNotNull(awaitAnnotations(1).single().content.callout)
        assertNear(target.x, A4_WIDTH / 2)
    }

    @Test
    fun aBoxWithNothingWrittenMakesNothing() {
        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.3f, 0.3f))
        awaitField().performTextInput("   ")
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_pen)).performScrollTo().performClick()
        composeRule.waitForIdle()
        hands.new().stroke(FINGER, at(page, 0.2f, 0.6f), at(page, 0.4f, 0.7f))

        // Annotations are added in order: the stroke alone means the box made none.
        assertThat(awaitAnnotations(1).single().content.kind).isEqualTo(AnnotationKind.Ink)
    }

    @Test
    fun aCalloutIsDraggedFromWhatItPointsToAndWrittenInTheStyleChosen() {
        openStyleSheet()
        choose(string(R.string.viewer_text_box_callout))
        choose(string(R.string.viewer_font_size_points, "18"))
        // The second "Yellow" is the fill's, after the text's colors.
        composeRule.onAllNodesWithContentDescription(string(R.string.viewer_color_yellow))[1].performScrollTo().performClick()
        closeStyleSheet()
        assertThat(annotating.textBox).isEqualTo(AnnotatingTool.Callout)
        assertHint(R.string.viewer_text_box_hint_callout)

        val page = pageBounds()
        val target = at(page, 0.2f, 0.2f)
        hands.new().stroke(FINGER, target, at(page, 0.5f, 0.45f))
        awaitField().performTextInput(NOTE)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_annotate_done)).performClick()

        val written = awaitAnnotations(1).single().content
        assertThat(written.kind).isEqualTo(AnnotationKind.FreeText)
        assertThat(written.text).isEqualTo(NOTE)
        assertThat(written.fontSize).isEqualTo(18f)
        assertThat(written.interiorColor).isEqualTo(YELLOW)
        assertThat(written.borderWidth).isEqualTo(AnnotatingTool.Callout.shipped.width)
        assertThat(written.lineStart).isEqualTo(LineEnding.OpenArrow)
        val pointed = checkNotNull(written.callout)
        val expected = pointsOf(page, target)
        assertNear(pointed.x, expected.x)
        assertNear(pointed.y, expected.y)
        assertThat(written.bounds.left).isGreaterThan(pointed.x)
    }

    @Test
    fun aTapWithTheCalloutSaysToDragAndMakesNothing() {
        openStyleSheet()
        choose(string(R.string.viewer_text_box_callout))
        closeStyleSheet()

        hands.new().tap(FINGER, at(pageBounds(), 0.4f, 0.4f))
        assertHint(R.string.viewer_text_box_hint_drag)
        assertThat(fieldIsOpen()).isFalse()
        assertThat(annotations()).isEmpty()
    }

    @Test
    fun undoTakesBackWhatWasTypedThenTheBoxAndRedoTypesItAgain() {
        val undo = composeRule.onNodeWithContentDescription(string(R.string.viewer_undo))
        val redo = composeRule.onNodeWithContentDescription(string(R.string.viewer_redo))
        assertThat(isEnabled(undo)).isFalse()
        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.3f, 0.3f))
        awaitField().performTextInput(NOTE)
        composeRule.waitForIdle()
        assertThat(isEnabled(undo)).isTrue()
        assertThat(isEnabled(redo)).isFalse()

        undo.performClick()
        awaitFieldText("")
        assertThat(isEnabled(redo)).isTrue()
        redo.performClick()
        awaitFieldText(NOTE)
        undo.performClick()
        undo.performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(TEXT_BOX_FIELD_TAG), TIMEOUT_MS)
        assertThat(isEnabled(undo)).isFalse()
        assertThat(annotations()).isEmpty()
    }

    @Test
    fun aStyleChosenWhileWritingIsTheBoxs() {
        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.3f, 0.3f))
        awaitField().performTextInput(NOTE)
        openStyleSheet()
        choose(string(R.string.viewer_font_size_points, "24"))
        // The first "Blue" is the text's, before the fill's colors.
        composeRule.onAllNodesWithContentDescription(string(R.string.viewer_color_blue))[0].performScrollTo().performClick()
        closeStyleSheet()
        // The box stayed open through it.
        assertThat(annotations()).isEmpty()
        hands.new().tap(FINGER, at(page, 0.5f, 0.8f))

        val written = awaitAnnotations(1).single().content
        assertThat(written.fontSize).isEqualTo(24f)
        assertThat(written.color).isEqualTo(BLUE)
        assertThat(written.text).isEqualTo(NOTE)
    }

    @Test
    fun rightToLeftTextStartsAtTheTapAndGoesLeft() {
        val page = pageBounds()
        val tap = at(page, 0.6f, 0.3f)
        hands.new().tap(FINGER, tap)
        awaitField().performTextInput(HEBREW)
        hands.new().tap(FINGER, at(page, 0.5f, 0.8f))

        val written = awaitAnnotations(1).single().content
        assertThat(written.text).isEqualTo(HEBREW)
        val tapped = pointsOf(page, tap)
        assertNear(written.bounds.right, tapped.x)
        assertThat(written.bounds.left).isLessThan(tapped.x)
        assertThat(written.bounds.left).isAtLeast(tapped.x - ROOM_WIDTH)
    }

    private fun awaitField(): SemanticsNodeInteraction {
        composeRule.waitUntilExactlyOneExists(hasTestTag(TEXT_BOX_FIELD_TAG), TIMEOUT_MS)
        return field
    }

    private fun fieldIsOpen(): Boolean = composeRule.onAllNodesWithTag(TEXT_BOX_FIELD_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun awaitFieldText(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            val nodes = composeRule.onAllNodesWithTag(TEXT_BOX_FIELD_TAG).fetchSemanticsNodes()
            nodes.singleOrNull()?.config?.getOrElseNullable(SemanticsProperties.EditableText) { null }?.text == text
        }
    }

    private fun hasClickLabel(label: String) = SemanticsMatcher("clicking it does \"$label\"") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun openStyleSheet() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_text_box)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun choose(label: String) {
        composeRule.onNodeWithContentDescription(label).performScrollTo().performClick()
    }

    private fun closeStyleSheet() {
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun assertHint(id: Int) {
        composeRule.waitUntilExactlyOneExists(hasText(string(id)), TIMEOUT_MS)
    }

    private fun isEnabled(node: SemanticsNodeInteraction): Boolean =
        !node.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)

    /** The place [x] and [y] of the way across and down [page], in the root's coordinates. */
    private fun at(page: Rect, x: Float, y: Float) = Offset(page.left + page.width * x, page.top + page.height * y)

    /** [place] on [page] in points of the page. */
    private fun pointsOf(page: Rect, place: Offset): Point = ((place - page.topLeft) / (page.width / A4_WIDTH)).let { Point(it.x, it.y) }

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    /** The annotations on every page, in page order. */
    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().size >= count }
        composeRule.waitForIdle()
        return annotations().also { assertThat(it).hasSize(count) }
    }

    private fun assertNear(actual: Float, expected: Float) {
        assertWithMessage("$actual is near $expected").that(abs(actual - expected)).isLessThan(POINT_TOLERANCE)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "text-boxes.pdf"
        const val AUTHOR = "Ana"
        const val NOTE = "Check this figure"
        const val HEBREW = "בדיקה שנייה"
        const val PAGES = 3
        const val YELLOW = 0xFFEB3B
        const val BLUE = 0x1565C0
        const val A4_WIDTH = 595f

        /** How wide a box opened by a tap is, with room on the page for it. */
        const val ROOM_WIDTH = 216f
        const val POINT_TOLERANCE = 1f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
