// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.TextAlignment
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.TEXT_BOX_FIELD_TAG
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Text typed on the pages in Edit mode (docs/adr/0079-text-on-pages.md). */
@RunWith(AndroidJUnit4::class)
class PageTextTest {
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
    private var annotating by mutableStateOf(Annotating())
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
        composeRule.onNodeWithTag(EDIT_BUTTON_TAG).performClick()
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
    fun aTapStartsTextThereAndATapElsewhereLeavesItOnThePage() {
        assertHint(R.string.viewer_text_box_hint_box)
        val page = pageBounds()
        val tap = at(page, 0.3f, 0.3f)
        write(tap, NOTE)

        val written = awaitAnnotations(1).single().content
        assertThat(written.kind).isEqualTo(AnnotationKind.PageText)
        assertThat(written.text).isEqualTo(NOTE)
        assertThat(written.author).isEmpty()
        assertThat(written.color).isEqualTo(0)
        assertThat(written.textStyle).isEqualTo(PageTextStyle())
        val tapped = pointsOf(page, tap)
        assertNear(written.bounds.left, tapped.x)
        assertThat(written.bounds.top).isLessThan(tapped.y)
        assertThat(written.bounds.bottom).isGreaterThan(tapped.y)
        composeRule.waitForIdle()
        assertThat(fieldIsOpen()).isFalse()
    }

    @Test
    fun theStyleChosenWhileWritingIsTheTexts() {
        val page = pageBounds()
        val tap = at(page, 0.6f, 0.3f)
        hands.new().tap(FINGER, tap)
        awaitField().performTextInput(NOTE)
        openStyleSheet()
        choose(string(R.string.viewer_font_serif))
        choose(string(R.string.viewer_style_bold))
        choose(string(R.string.viewer_style_italic))
        choose(string(R.string.viewer_font_size_points, "18"))
        choose(string(R.string.viewer_color_blue))
        choose(string(R.string.viewer_align_end))
        closeStyleSheet()
        assertThat(annotations()).isEmpty()
        hands.new().tap(FINGER, at(page, 0.5f, 0.8f))

        val written = awaitAnnotations(1).single().content
        val style = PageTextStyle(PageFont.Bundled(BundledFont.Serif), bold = true, italic = true, TextAlignment.End)
        assertThat(written.textStyle).isEqualTo(style)
        assertThat(written.fontSize).isEqualTo(18f)
        assertThat(written.color).isEqualTo(BLUE)
        // Its end is where the tap was.
        assertNear(written.bounds.right, pointsOf(page, tap).x)
        assertThat(annotating.styleOf(AnnotatingTool.PageText).text).isEqualTo(style)
    }

    @Test
    fun aFontWithoutItalicLettersOffersNone() {
        openStyleSheet()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_style_italic)).assertExists()
        choose(string(R.string.viewer_font_mono))
        composeRule.waitUntilDoesNotExist(hasContentDescription(string(R.string.viewer_style_italic)), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_style_bold)).assertExists()
        closeStyleSheet()
    }

    @Test
    fun textSelectedIsWrittenAnewRestyledAndDeletedAndEachIsTakenBack() {
        val page = pageBounds()
        write(at(page, 0.2f, 0.3f), NOTE)
        val first = awaitAnnotations(1).single().content
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_select)).performClick()
        assertHint(R.string.viewer_page_select_hint)
        hands.new().tap(FINGER, at(page, 0.22f, 0.3f))
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)

        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_edit_text)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(NOTE_FIELD_TAG).performTextReplacement(LONGER)
        composeRule.onNodeWithText(string(R.string.viewer_note_save)).performClick()
        val longer = awaitContent { it.text == LONGER }
        // It grew on one line, from where it was.
        assertNear(longer.bounds.left, first.bounds.left)
        assertNear(longer.bounds.height, first.bounds.height)
        assertThat(longer.bounds.width).isGreaterThan(first.bounds.width)

        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
        composeRule.onNode(
            hasContentDescription(string(R.string.viewer_page_text_style)) and hasAnyAncestor(hasTestTag(ANNOTATION_MENU_TAG))
        )
            .performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_TEXT_STYLE_SHEET_TAG), TIMEOUT_MS)
        choose(string(R.string.viewer_style_bold))
        awaitContent { it.textStyle?.bold == true }
        closeStyleSheet()
        // The style of the next text stays as it was.
        assertThat(annotating.styleOf(AnnotatingTool.PageText).text.bold).isFalse()

        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_delete)).performClick()
        awaitAnnotations(0)
        val undo = composeRule.onNodeWithContentDescription(string(R.string.viewer_undo))
        undo.performClick()
        awaitContent { it.text == LONGER && it.textStyle?.bold == true }
        repeat(2) { undo.performClick() }
        assertThat(awaitContent { it.text == NOTE }).isEqualTo(first)
    }

    @Test
    fun annotateModeAndTheListLeaveTextOnThePageAlone() {
        val page = pageBounds()
        write(at(page, 0.2f, 0.3f), NOTE)
        awaitAnnotations(1)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_annotate_done)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_BUTTON_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_select)).performScrollTo().performClick()
        hands.new().tap(FINGER, at(page, 0.22f, 0.3f))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ANNOTATION_MENU_TAG).assertDoesNotExist()
        assertHint(R.string.viewer_select_hint)
    }

    @Test
    fun backFinishesTheTextThenLeaves() {
        val page = pageBounds()
        hands.new().tap(FINGER, at(page, 0.2f, 0.3f))
        awaitField().performTextInput(NOTE)
        val device = UiDevice.getInstance(instrumentation)
        // The first may only put the keyboard away.
        composeRule.waitUntil(TIMEOUT_MS) {
            if (fieldIsOpen()) device.pressBack()
            composeRule.waitForIdle()
            !fieldIsOpen()
        }
        awaitAnnotations(1)
        composeRule.onNodeWithTag(ANNOTATE_TOP_BAR_TAG).assertExists()
        device.pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
    }

    private fun write(at: Offset, text: String) {
        hands.new().tap(FINGER, at)
        awaitField().performTextInput(text)
        hands.new().tap(FINGER, at(pageBounds(), 0.5f, 0.8f))
    }

    private fun awaitContent(isIt: (AnnotationContent) -> Boolean): AnnotationContent {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().singleOrNull()?.content?.let(isIt) == true }
        composeRule.waitForIdle()
        return annotations().single().content
    }

    private fun awaitField(): SemanticsNodeInteraction {
        composeRule.waitUntilExactlyOneExists(hasTestTag(TEXT_BOX_FIELD_TAG), TIMEOUT_MS)
        return field
    }

    private fun fieldIsOpen(): Boolean = composeRule.onAllNodesWithTag(TEXT_BOX_FIELD_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun openStyleSheet() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_page_text_style)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_TEXT_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun choose(label: String) {
        composeRule.onNodeWithContentDescription(label).performScrollTo().performClick()
    }

    private fun closeStyleSheet() {
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_TEXT_STYLE_SHEET_TAG), TIMEOUT_MS)
    }

    private fun assertHint(id: Int) {
        composeRule.waitUntilExactlyOneExists(hasText(string(id)), TIMEOUT_MS)
    }

    /** The place [x] and [y] of the way across and down [page], in the root's coordinates. */
    private fun at(page: Rect, x: Float, y: Float) = Offset(page.left + page.width * x, page.top + page.height * y)

    /** [place] on [page] in points of the page. */
    private fun pointsOf(page: Rect, place: Offset): Point = ((place - page.topLeft) / (page.width / A4_WIDTH)).let { Point(it.x, it.y) }

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    /** The annotations on every page, in page order. */
    private fun annotations(): List<Annotation> = runBlocking { (0 until PAGES).flatMap { sessions.single().annotations(PageIndex(it)) } }

    private fun awaitAnnotations(count: Int): List<Annotation> {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().size == count }
        composeRule.waitForIdle()
        return annotations().also { assertThat(it).hasSize(count) }
    }

    private fun assertNear(actual: Float, expected: Float) {
        assertWithMessage("$actual is near $expected").that(abs(actual - expected)).isLessThan(POINT_TOLERANCE)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "page-text.pdf"
        const val NOTE = "Check this figure"
        const val LONGER = "Check this figure again"
        const val PAGES = 3
        const val BLUE = 0x1565C0
        const val A4_WIDTH = 595f
        const val POINT_TOLERANCE = 1f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
