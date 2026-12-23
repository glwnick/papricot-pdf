// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.PAGE_COUNTER_TAG
import eu.gn33.papricot.feature.viewer.canvas.PAGE_SCROLLER_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Reaching pages: "Go to page", the page scroller (by touch and TalkBack) and the keyboard's page keys. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PageNavigationTest {
    /** Before [composeRule], which starts the activity. */
    @get:Rule(order = 0)
    val accessibilityRule = ConnectedAccessibilityRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
    private val scroller get() = composeRule.onNodeWithTag(PAGE_SCROLLER_TAG)

    private fun open(document: FakeDocument = FakeDocument(List(PAGES) { FakePage() })) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        waitUntilShown(context.getString(R.string.viewer_page_of, 1, document.pages.size))
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    /** Waits until the page described as [description] ("Page 900 of 1000") is drawn. */
    private fun waitUntilShown(description: String) =
        composeRule.waitUntilExactlyOneExists(hasContentDescription(description), TIMEOUT_MS)

    private fun currentPosition(): String = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun openGoToPage(): SemanticsNodeInteraction {
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.viewer_go_to_page_menu)).performClick()
        // The field takes focus, which brings up the keyboard, once the dialog's window is shown.
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(GO_TO_PAGE_FIELD_TAG) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        return composeRule.onNodeWithTag(GO_TO_PAGE_FIELD_TAG)
    }

    private fun barsShown(): Boolean = composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun goToPageShowsThePageAndHidesTheBars() {
        open()
        val field = openGoToPage()
        composeRule.onNodeWithText(context.getString(R.string.viewer_go_to_page_range, PAGES)).assertIsDisplayed()
        field.performTextInput("900")
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_of, 900, PAGES), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.viewer_go)).assertIsEnabled().performClick()

        waitUntilShown(context.getString(R.string.viewer_page_of, 900, PAGES))
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 900, PAGES))
        composeRule.waitUntil(TIMEOUT_MS) { !barsShown() }
    }

    @Test
    fun goToPageSaysWhenThereIsNoSuchPage() {
        open()
        openGoToPage().performTextInput("1200")
        composeRule.onNodeWithText(context.getString(R.string.viewer_go_to_page_none, PAGES)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.viewer_go)).assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.viewer_cancel)).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(GO_TO_PAGE_FIELD_TAG), TIMEOUT_MS)
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
    }

    @Test
    fun goToPageTakesTheDocumentsOwnLabelsAndTheKeyboardsGoKey() {
        open(PageLabelsDocument.fake)
        val count = PageLabelsDocument.LABELS.size
        // The labels arrive right after the first view.
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(
                hasText(context.getString(R.string.viewer_page_label_of, "Cover", 1, count))
            ).fetchSemanticsNodes().isNotEmpty()
        }
        val field = openGoToPage()
        composeRule.onNodeWithText(context.getString(R.string.viewer_go_to_page_number_or_label)).assertExists()
        field.performTextInput("II")
        composeRule.onNodeWithText(
            context.getString(R.string.viewer_page_label_of, "ii", 3, count),
            useUnmergedTree = true
        ).assertIsDisplayed()
        field.performKeyInput { pressKey(Key.Enter) }

        waitUntilShown(context.getString(R.string.viewer_page_of, 3, count))
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_label_of, "ii", 3, count))
    }

    @Test
    fun draggingTheScrollerPreviewsThePageAndLettingGoGoesThere() {
        open()
        val last = context.getString(R.string.viewer_page_of, PAGES, PAGES)
        scroller.performTouchInput {
            down(center)
            // Far past the end of the track: the thumb stops at the last page.
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, height * 100f))
        }
        // The bubble names the page; the document has not moved yet.
        composeRule.onNodeWithText(last).assertIsDisplayed()
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
        composeRule.waitUntil(TIMEOUT_MS) { engine.renderRequests.any { it.page.value == PAGES - 1 } }

        scroller.performTouchInput { up() }
        waitUntilShown(last)
        assertThat(currentPosition()).isEqualTo(last)
    }

    @Test
    fun theScrollerShowsWithTheBarsAndWhileTheDocumentMoves() {
        open()
        scroller.assertIsDisplayed()
        canvas.performTouchInput { click(center) }
        composeRule.waitUntil(TIMEOUT_MS) { !barsShown() }
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
        canvas.performTouchInput { swipeUp(durationMillis = 800) }
        scroller.assertExists()
        // And it fades a moment after the document stops.
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
    }

    @Test
    fun thePageCounterShowsWhileScrollingAndHidesWithTheScroller() {
        open()
        val counter = composeRule.onNodeWithTag(PAGE_COUNTER_TAG)
        // With the bars, beside the thumb (its pill appears a frame or so after the scroller, the first time).
        composeRule.waitUntil(TIMEOUT_MS) { counterText() == context.getString(R.string.viewer_page_counter, 1, PAGES) }
        counter.assertIsDisplayed()
        canvas.performTouchInput { click(center) }
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
        counter.assertDoesNotExist()

        // While the document moves, with the current page; then it fades with the scroller, never apart from it.
        canvas.performTouchInput { swipeUp(durationMillis = 800) }
        scroller.assertExists()
        composeRule.waitUntil(TIMEOUT_MS) { counterText() != null }
        val page = scroller.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toInt()
        assertThat(page).isGreaterThan(0)
        assertThat(counterText()).isEqualTo(context.getString(R.string.viewer_page_counter, page + 1, PAGES))
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, page + 1, PAGES))
        var apart = false
        composeRule.waitUntil(TIMEOUT_MS) {
            val scrollerShown = composeRule.onAllNodes(hasTestTag(PAGE_SCROLLER_TAG)).fetchSemanticsNodes().isNotEmpty()
            val counterShown = composeRule.onAllNodes(hasTestTag(PAGE_COUNTER_TAG)).fetchSemanticsNodes().isNotEmpty()
            apart = apart || scrollerShown != counterShown
            !scrollerShown
        }
        assertThat(apart).isFalse()
        counter.assertDoesNotExist()
    }

    @Test
    fun theBubbleTakesTheCountersPlaceWhileDraggingAndTalkBackDoesNotReadIt() {
        open(PageLabelsDocument.fake)
        val count = PageLabelsDocument.LABELS.size
        // The first page's label, once the labels have arrived right after the first view.
        composeRule.waitUntil(TIMEOUT_MS) { counterText() == context.getString(R.string.viewer_page_label_counter, "Cover", 1, count) }
        // The scroller already says the page: screen readers skip the counter, which is neither visible nor important to them.
        accessibilityNodeWithText(checkNotNull(counterText()))?.let { node ->
            assertThat(node.isVisibleToUser).isFalse()
            assertThat(node.isImportantForAccessibility).isFalse()
        }

        scroller.performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
            moveBy(Offset(0f, height * 100f))
        }
        composeRule.onNodeWithTag(PAGE_COUNTER_TAG).assertDoesNotExist()
        scroller.performTouchInput { up() }
        composeRule.waitUntil(TIMEOUT_MS) { counterText()?.endsWith("($count / $count)") == true }
    }

    /** What the page counter says, or null while it is not there. */
    private fun counterText(): String? = composeRule
        .onAllNodes(hasAnyAncestor(hasTestTag(PAGE_COUNTER_TAG)), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .firstNotNullOfOrNull { node -> node.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString("") }

    /** The node of the window's accessibility tree, as accessibility services see it, that shows [text], if any. */
    private fun accessibilityNodeWithText(text: String): AccessibilityNodeInfo? {
        var root: AccessibilityNodeInfo? = null
        composeRule.waitUntil(TIMEOUT_MS) {
            root = instrumentation.uiAutomation.rootInActiveWindow
            root != null
        }
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            node.takeIf { it.text?.toString() == text || it.contentDescription?.toString() == text }
                ?: (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let(::find) }
        return find(checkNotNull(root))
    }

    @Test
    fun talkBackTurnsPagesWithTheScroller() {
        open()
        val info = scroller.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertThat(info.current).isEqualTo(0f)
        assertThat(info.range).isEqualTo(0f..(PAGES - 1).toFloat())

        // Through the accessibility tree TalkBack reads, where swiping up on an adjustable control scrolls it forward.
        val node = accessibilityNode(context.getString(R.string.viewer_page_scroller))
        assertThat(
            AccessibilityNodeInfoCompat.wrap(node).stateDescription.toString()
        ).isEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
        assertThat(node.actionList).contains(AccessibilityAction.ACTION_SCROLL_FORWARD)
        composeRule.runOnUiThread { assertThat(node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)).isTrue() }
        waitUntilShown(context.getString(R.string.viewer_page_of, 2, PAGES))
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 2, PAGES))
    }

    @Test
    fun pageKeysWorkFromTheStartWithoutTouchingAnything() {
        open()
        // The canvas has focus from the start, so a keyboard works at once.
        canvas.assertIsFocused().performKeyInput { pressKey(Key.MoveEnd) }
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, PAGES, PAGES))
        composeRule.waitUntil(TIMEOUT_MS) { !barsShown() }
        canvas.performKeyInput { pressKey(Key.MoveHome) }
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
        canvas.performKeyInput { repeat(PAGE_DOWNS) { pressKey(Key.PageDown) } }
        val down = currentPosition()
        assertThat(down).isNotEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
        canvas.performKeyInput { repeat(PAGE_DOWNS) { pressKey(Key.PageUp) } }
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, 1, PAGES))
    }

    @Test
    fun pageKeysWorkWhileABarButtonHasFocus() {
        open()
        // Keys sent the way a keyboard sends them, so Android leaves touch mode first, as it does for a real key press.
        // From the document back into the bar: its last button is the menu.
        sendKey(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_MOVE_END)
        assertThat(currentPosition()).isEqualTo(context.getString(R.string.viewer_page_of, PAGES, PAGES))
    }

    /** Presses and releases [code] with [meta] keys held, through Android's input system. */
    private fun sendKey(code: Int, meta: Int = 0) {
        val time = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0, meta))
        instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0, meta))
        composeRule.waitForIdle()
    }

    /** The node with [description] in the accessibility tree of the window, as accessibility services see it. */
    private fun accessibilityNode(description: String): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        composeRule.waitUntil("\"$description\" is in the accessibility tree of the active window", TIMEOUT_MS) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            found = root?.let { find(it, description) }
            found != null
        }
        return checkNotNull(found)
    }

    private fun find(node: AccessibilityNodeInfo, description: String): AccessibilityNodeInfo? {
        if (node.contentDescription?.toString() == description) return node
        return (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let { find(it, description) } }
    }

    private companion object {
        const val NAME = "navigation.pdf"
        const val PAGES = 1000
        const val PAGE_DOWNS = 3
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
