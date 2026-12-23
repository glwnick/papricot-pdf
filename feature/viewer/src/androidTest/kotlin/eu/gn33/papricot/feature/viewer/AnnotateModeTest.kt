// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.PAGE_SCROLLER_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Annotate mode (docs/adr/0038-annotate-mode.md): its bars in place of the reading ones with the page left where it was,
 * which pointers draw and which move the document, undo and redo, the tools' styles, and TalkBack and keyboards.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AnnotateModeTest {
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

    /** Whether the engine fails every edit, as MuPDF does on a page it cannot change. */
    @Volatile
    private var editsFail = false

    /** The fake engine, keeping the sessions it opens, so the tests can read their annotations. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?): OpenResult {
            val result = fake.open(source, password)
            if (result !is OpenResult.Opened) return result
            sessions += result.session
            val failing = object : DocumentSession by result.session {
                override suspend fun edit(edit: DocumentEdit, scripts: FormScripts): EditResult =
                    if (editsFail) throw DocumentDamagedException(PageIndex(0)) else result.session.edit(edit, scripts)
            }
            return OpenResult.Opened(failing)
        }
    }
    private lateinit var viewModel: ViewerViewModel
    private var annotating by mutableStateOf(Annotating(author = AUTHOR))

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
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
                    onAnnotatingChange = { change -> keep(change) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
    }

    /** How long the settings take to keep a change; the app's take a while, written to a file. */
    private var keepingMs = 0L

    private fun keep(change: (Annotating) -> Annotating) {
        if (keepingMs == 0L) {
            annotating = change(annotating)
        } else {
            val _ = Handler(Looper.getMainLooper()).postDelayed({ annotating = change(annotating) }, keepingMs)
        }
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun enteringAndLeavingAnnotateModeNeverMovesThePage() {
        val before = pageBounds()
        startAnnotating()
        composeRule.onNodeWithTag(TOOL_BAR_TAG).assertIsDisplayed()
        assertThat(pageBounds()).isEqualTo(before)

        composeRule.onNodeWithContentDescription(string(R.string.viewer_annotate_done)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        assertThat(composeRule.onAllNodes(hasTestTag(TOOL_BAR_TAG)).fetchSemanticsNodes()).isEmpty()
        assertThat(pageBounds()).isEqualTo(before)
    }

    @Test
    fun aFingerDrawsAnInkAnnotationInThePensStyleWithTheAuthorName() {
        startAnnotating()
        val page = pageBounds()
        val from = Offset(page.left + page.width * 0.2f, page.top + page.height * 0.3f)
        val to = Offset(page.left + page.width * 0.6f, page.top + page.height * 0.4f)
        canvas.performTouchInput {
            down(from - canvasOrigin())
            for (step in 1..STEPS) moveTo(from + (to - from) * (step / STEPS.toFloat()) - canvasOrigin())
            up()
        }
        val ink = awaitAnnotations(1).single()
        val pen = AnnotatingTool.Pen.shipped
        assertThat(ink.content.kind).isEqualTo(AnnotationKind.Ink)
        assertThat(ink.content.color).isEqualTo(pen.color)
        assertThat(ink.content.borderWidth).isEqualTo(pen.width)
        assertThat(ink.content.opacity).isEqualTo(pen.opacity)
        assertThat(ink.content.author).isEqualTo(AUTHOR)
        // Its points are where the finger went, in points of the page.
        val points = ink.content.ink.single()
        val scale = page.width / A4_WIDTH
        assertNear(points.first().x, (from.x - page.left) / scale)
        assertNear(points.first().y, (from.y - page.top) / scale)
        assertNear(points.last().x, (to.x - page.left) / scale)
        assertNear(points.last().y, (to.y - page.top) / scale)
        // Drawing does not move the document.
        assertThat(pageBounds()).isEqualTo(page)
    }

    @Test
    fun undoAndRedoTakeTheStrokeBackAndMakeItAgain() {
        startAnnotating()
        val undo = composeRule.onNodeWithContentDescription(string(R.string.viewer_undo))
        val redo = composeRule.onNodeWithContentDescription(string(R.string.viewer_redo))
        undo.assertIsNotEnabled()
        redo.assertIsNotEnabled()
        drawWithAFinger()
        awaitAnnotations(1)

        composeRule.waitUntil(TIMEOUT_MS) { isEnabled(undo) }
        undo.performClick()
        awaitAnnotations(0)
        composeRule.waitUntil(TIMEOUT_MS) { isEnabled(redo) }
        redo.performClick()
        awaitAnnotations(1)

        // Ctrl+Z and Ctrl+Y do the same from the keyboard.
        canvas.requestFocus()
        canvas.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        awaitAnnotations(0)
        canvas.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Y) } }
        awaitAnnotations(1)
        undo.assertIsEnabled()
    }

    @Test
    fun twoFingersScrollTheDocumentAndDrawNothing() {
        startAnnotating()
        val before = pageBounds()
        scrollWithTwoFingers()
        assertThat(pageBounds().top).isLessThan(before.top)
        assertThat(annotations()).isEmpty()
    }

    @Test
    fun theScrollerShowsOnlyWhileTheDocumentMoves() {
        // The bars stay while annotating; the scroller and its page counter would stay over the page's edge with them.
        composeRule.onNodeWithTag(PAGE_SCROLLER_TAG).assertIsDisplayed()
        startAnnotating()
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
        scrollWithTwoFingers()
        composeRule.onNodeWithTag(PAGE_SCROLLER_TAG).assertExists()
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
    }

    /** Two fingers moving up together over the canvas, which scrolls the document in annotate mode. */
    private fun scrollWithTwoFingers() {
        canvas.performTouchInput {
            down(0, center + Offset(-100f, 0f))
            down(1, center + Offset(100f, 0f))
            repeat(STEPS) {
                moveBy(0, Offset(0f, -40f))
                moveBy(1, Offset(0f, -40f))
            }
            up(0)
            up(1)
        }
        composeRule.waitForIdle()
    }

    @Test
    fun withAStylusOnlyAFingerScrollsAndAStylusDraws() {
        annotating = annotating.copy(stylusOnly = true)
        startAnnotating()
        val before = pageBounds()
        drawWithAFinger()
        composeRule.waitForIdle()
        assertThat(pageBounds().top).isLessThan(before.top)
        assertThat(annotations()).isEmpty()

        // The finger moved the page, so the stylus draws in the middle of the screen, where a page is.
        val screen = canvas.fetchSemanticsNode().boundsInRoot
        injectedStroke(screen.center, screen.center + Offset(screen.width * 0.2f, screen.height * 0.05f))
        assertThat(awaitAnnotations(1).single().content.kind).isEqualTo(AnnotationKind.Ink)
    }

    @Test
    fun aPointerOfUnknownKindDrawsAsAFingerDoes() {
        // Android 9's input command and some touch screens say nothing of the tool; such a pointer is not a stylus.
        startAnnotating()
        val page = pageBounds()
        val from = Offset(page.left + page.width * 0.2f, page.top + page.height * 0.3f)
        injectedStroke(from, from + Offset(page.width * 0.4f, 0f), MotionEvent.TOOL_TYPE_UNKNOWN, InputDevice.SOURCE_TOUCHSCREEN)
        assertThat(awaitAnnotations(1).single().content.kind).isEqualTo(AnnotationKind.Ink)

        // With a stylus only, it moves the document instead.
        annotating = annotating.copy(stylusOnly = true)
        composeRule.waitForIdle()
        val before = pageBounds()
        val middle = canvas.fetchSemanticsNode().boundsInRoot.center
        injectedStroke(middle, middle + Offset(0f, -page.height * 0.2f), MotionEvent.TOOL_TYPE_UNKNOWN, InputDevice.SOURCE_TOUCHSCREEN)
        composeRule.waitForIdle()
        assertThat(pageBounds().top).isLessThan(before.top)
        assertThat(annotations()).hasSize(1)
    }

    @Test
    fun theStylusOnlyButtonTurnsTheSettingOnAndOff() {
        startAnnotating()
        val toggle = composeRule.onNodeWithContentDescription(string(R.string.viewer_stylus_only))
        assertThat(toggle.fetchSemanticsNode().config[SemanticsProperties.Role]).isEqualTo(Role.Switch)
        toggle.assertIsOff().performClick()
        toggle.assertIsOn()
        assertThat(annotating.stylusOnly).isTrue()
        toggle.performClick()
        assertThat(annotating.stylusOnly).isFalse()
    }

    @Test
    fun toolsAreOneChoiceWithLabelsAndTooltips() {
        startAnnotating()
        val pen = composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_pen))
        val highlighter = composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_highlighter))
        assertThat(pen.fetchSemanticsNode().config[SemanticsProperties.Role]).isEqualTo(Role.RadioButton)
        pen.assertIsSelected()
        highlighter.assertIsNotSelected().performClick()
        highlighter.assertIsSelected()
        pen.assertIsNotSelected()

        highlighter.performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.viewer_tool_highlighter)).assertIsDisplayed()

        // The highlighter draws in its own style.
        drawWithAFinger()
        val drawn = awaitAnnotations(1).single().content
        val shipped = AnnotatingTool.Highlighter.shipped
        assertThat(drawn.color).isEqualTo(shipped.color)
        assertThat(drawn.borderWidth).isEqualTo(shipped.width)
        assertThat(drawn.opacity).isEqualTo(shipped.opacity)
    }

    @Test
    fun theStyleSheetChangesHowTheToolDraws() {
        startAnnotating()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_color_red)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_width_points, "4")).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_opacity_percent, 75)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_color_red)).assertIsSelected()
        assertThat(annotating.styleOf(AnnotatingTool.Pen).color).isEqualTo(RED)
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)

        drawWithAFinger()
        val drawn = awaitAnnotations(1).single().content
        assertThat(drawn.color).isEqualTo(RED)
        assertThat(drawn.borderWidth).isEqualTo(4f)
        assertThat(drawn.opacity).isEqualTo(0.75f)
    }

    @Test
    fun changesMadeOneAfterTheOtherInTheStyleSheetAllStay() {
        keepingMs = KEEPING_MS
        startAnnotating()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
        // Each before the settings kept the one before it.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_color_red)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_width_points, "4")).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_opacity_percent, 75)).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotating.styleOf(AnnotatingTool.Pen).opacity == 0.75f }
        val pen = annotating.styleOf(AnnotatingTool.Pen)
        assertThat(pen.color).isEqualTo(RED)
        assertThat(pen.width).isEqualTo(4f)
    }

    @Test
    fun aStyleChosenRightAfterAnotherShapeIsThatShapes() {
        keepingMs = KEEPING_MS
        startAnnotating()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_shapes)).performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_shape)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOL_STYLE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_shape_ellipse)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_opacity_percent, 50)).performScrollTo().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { annotating.shape == AnnotatingTool.Ellipse && annotating.styles.isNotEmpty() }
        assertThat(annotating.styles.keys).containsExactly(AnnotatingTool.Ellipse)
        assertThat(annotating.styleOf(AnnotatingTool.Ellipse).opacity).isEqualTo(0.5f)
    }

    @Test
    fun backLeavesAnnotateMode() {
        startAnnotating()
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        assertThat(composeRule.onAllNodes(hasTestTag(TOOL_BAR_TAG)).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun withAKeyboardTheToolsAreReachedAndChosen() {
        startAnnotating()
        // A key press takes Android out of touch mode, as a keyboard does; Compose's own key input would not.
        sendKey(KeyEvent.KEYCODE_TAB)
        val highlighter = composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_highlighter))
        highlighter.requestFocus().assertIsFocused()
        sendKey(KeyEvent.KEYCODE_ENTER)
        highlighter.assertIsSelected()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_eraser)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_text)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_TAB)
        val shapes = composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_shapes))
        shapes.assertIsFocused()
        sendKey(KeyEvent.KEYCODE_ENTER)
        shapes.assertIsSelected()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_text_box)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_note)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_stamp)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_shape)).assertIsFocused()
    }

    @Test
    fun aStrokeThePageCannotTakeIsToldAndDrawingGoesOn() {
        startAnnotating()
        editsFail = true
        drawWithAFinger()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_edit_damaged, 1)), TIMEOUT_MS)
        assertThat(annotations()).isEmpty()

        editsFail = false
        drawWithAFinger()
        assertThat(awaitAnnotations(1).single().content.kind).isEqualTo(AnnotationKind.Ink)
    }

    private fun sendKey(code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(action, code))
        composeRule.waitForIdle()
    }

    private fun startAnnotating() {
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    /** A finger stroke across the middle of the canvas. */
    private fun drawWithAFinger() {
        canvas.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(-20f, -40f)) }
            up()
        }
    }

    /**
     * A stroke from [from] to [to], in the root's coordinates, injected as Android's input would send it: of a stylus, or
     * of a pointer of [toolType] from [source].
     */
    private fun injectedStroke(
        from: Offset,
        to: Offset,
        toolType: Int = MotionEvent.TOOL_TYPE_STYLUS,
        source: Int = InputDevice.SOURCE_STYLUS,
    ) {
        val origin = composeRule.onRoot().fetchSemanticsNode().positionOnScreen
        val down = SystemClock.uptimeMillis()
        val events = buildList {
            add(MotionEvent.ACTION_DOWN to from)
            for (step in 1..STEPS) add(MotionEvent.ACTION_MOVE to from + (to - from) * (step / STEPS.toFloat()))
            add(MotionEvent.ACTION_UP to to)
        }
        events.forEachIndexed { index, (action, at) ->
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            }
            val coords = MotionEvent.PointerCoords().apply {
                x = origin.x + at.x
                y = origin.y + at.y
                pressure = 1f
                size = 1f
            }
            val event = MotionEvent.obtain(
                down, down + index * EVENT_GAP_MS, action, 1, arrayOf(properties), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, source, 0,
            )
            assertThat(instrumentation.uiAutomation.injectInputEvent(event, true)).isTrue()
            event.recycle()
        }
    }

    private fun canvasOrigin(): Offset = canvas.fetchSemanticsNode().boundsInRoot.topLeft

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    private fun isEnabled(node: SemanticsNodeInteraction): Boolean =
        !node.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)

    /** The annotations on every page, in page order. */
    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().size == count }
        return annotations()
    }

    private fun assertNear(actual: Float, expected: Float) {
        assertThat(abs(actual - expected)).isLessThan(POINT_TOLERANCE)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "annotate.pdf"
        const val PAGES = 12
        const val AUTHOR = "Alex"
        const val STEPS = 10
        const val EVENT_GAP_MS = 16L
        const val RED = 0xD32F2F
        const val KEEPING_MS = 1_000L
        const val A4_WIDTH = 595f
        const val POINT_TOLERANCE = 2f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
