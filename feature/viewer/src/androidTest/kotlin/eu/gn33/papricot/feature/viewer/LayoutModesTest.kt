// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.PAGE_SCROLLER_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Layout modes chosen in the "Page layout" sheet (ADR 0015): paging with swipes and keys, two pages, right to left. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LayoutModesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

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
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        waitUntilShown(1)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageDescription(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun waitUntilShown(page: Int) = composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageDescription(page)), TIMEOUT_MS)

    private fun currentPosition(): String = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun bounds(page: Int): Rect = composeRule.onNodeWithContentDescription(pageDescription(page)).fetchSemanticsNode().boundsInRoot

    private fun screen(): Rect = canvas.fetchSemanticsNode().boundsInRoot

    /** Shows the bars, which moving the document hid, with a tap: the menu is in them. */
    private fun showBars() {
        if (composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isEmpty()) {
            canvas.performTouchInput { click(center) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        }
        composeRule.waitForIdle()
    }

    /** Opens the sheet from the bar's menu, makes the [choices] (their labels), and closes it again. */
    private fun choose(vararg choices: Int) {
        showBars()
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_layout_menu)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_LAYOUT_SHEET_TAG), TIMEOUT_MS)
        choices.forEach { composeRule.onNodeWithText(context.getString(it)).performClick() }
        // Back closes the sheet, as it does for a reader.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_LAYOUT_SHEET_TAG), TIMEOUT_MS)
    }

    /** Waits until the canvas says it is on [page] and that page fills the middle of the screen. */
    private fun waitUntilOn(page: Int) {
        composeRule.waitUntil(TIMEOUT_MS) { currentPosition() == pageDescription(page) }
        waitUntilShown(page)
        composeRule.waitForIdle()
        val screen = screen()
        val bounds = bounds(page)
        assertThat(bounds.left).isAtLeast(screen.left)
        assertThat(bounds.right).isAtMost(screen.right)
        assertThat(bounds.center.x).isWithin(2f).of(screen.center.x)
    }

    @Test
    fun pageByPageKeepsThePageAndASwipeTurnsIt() {
        canvas.performKeyInput { repeat(2) { pressKey(Key.PageDown) } }
        // The page is read with the bars shown: this test's activity is not edge to edge, so on Android 9 showing
        // the navigation bar makes the canvas shorter and moves the middle of the screen (the app's is edge to edge).
        showBars()
        val before = currentPosition()
        choose(R.string.viewer_layout_paged)
        assertThat(currentPosition()).isEqualTo(before)
        val page = before.substringAfter("Page ").substringBefore(" ").toInt()
        waitUntilOn(page)

        canvas.performTouchInput { swipeLeft(durationMillis = SWIPE_MS) }
        waitUntilOn(page + 1)
        canvas.performTouchInput { swipeRight(durationMillis = SWIPE_MS) }
        waitUntilOn(page)
    }

    @Test
    fun aShortSlowDragSettlesBackOnThePage() {
        choose(R.string.viewer_layout_paged)
        waitUntilOn(1)
        canvas.performTouchInput { swipeLeft(startX = centerX + width / 8, endX = centerX - width / 8, durationMillis = SLOW_MS) }
        waitUntilOn(1)
    }

    @Test
    fun pageDownTurnsAPageInPageByPage() {
        choose(R.string.viewer_layout_paged)
        canvas.performKeyInput { pressKey(Key.PageDown) }
        waitUntilOn(2)
        canvas.performKeyInput { pressKey(Key.MoveEnd) }
        waitUntilOn(PAGES)
    }

    /** While the reader turns pages without the bars, the scroller shows for a moment, so it can be grabbed. */
    @Test
    fun theScrollerShowsWhilePagesTurnInPageByPage() {
        choose(R.string.viewer_layout_paged)
        canvas.performTouchInput { swipeLeft(durationMillis = SWIPE_MS) }
        waitUntilOn(2)
        composeRule.waitUntilDoesNotExist(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)

        canvas.performTouchInput { swipeLeft(durationMillis = SWIPE_MS) }
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_SCROLLER_TAG), TIMEOUT_MS)
        assertThat(composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun rightToLeftTurnsThePageWithASwipeToTheRight() {
        choose(R.string.viewer_layout_paged, R.string.viewer_layout_right_to_left)
        waitUntilOn(1)
        canvas.performTouchInput { swipeRight(durationMillis = SWIPE_MS) }
        waitUntilOn(2)
    }

    @Test
    fun twoPagesShowSideBySide() {
        choose(R.string.viewer_layout_two_pages)
        // The cover is alone; pages 2 and 3 share the next row, page 2 on the left.
        waitUntilShown(2)
        waitUntilShown(3)
        val left = bounds(2)
        val right = bounds(3)
        assertThat(left.top).isEqualTo(right.top)
        assertThat(left.right).isLessThan(right.left)
    }

    /** TalkBack asks the page scroller for the page after or before the current one; with two pages, that one is often on screen. */
    @Test
    fun talkBackTurnsTwoPagesWithTheScroller() {
        choose(R.string.viewer_layout_two_pages)
        showBars()
        val seen = mutableListOf(currentPage())
        while (seen.last() < PAGES && seen.size <= PAGES) {
            val before = turn(1)
            assertWithMessage("after a step forward from page $before").that(currentPage()).isGreaterThan(before)
            seen += currentPage()
        }
        while (currentPage() > 1) {
            val before = turn(-1)
            assertWithMessage("after a step back from page $before").that(currentPage()).isLessThan(before)
        }
    }

    private fun currentPage(): Int = currentPosition().substringAfter("Page ").substringBefore(" ").toInt()

    /** Turns the page scroller by [step] pages, as TalkBack does; returns the page it was on. */
    private fun turn(step: Int): Int {
        showBars()
        val before = currentPage()
        composeRule.onNodeWithTag(
            PAGE_SCROLLER_TAG
        ).performSemanticsAction(SemanticsActions.SetProgress) { val _ = it((before - 1 + step).toFloat()) }
        composeRule.waitForIdle()
        return before
    }

    private companion object {
        const val NAME = "modes.pdf"
        const val PAGES = 12
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val SWIPE_MS = 150L
        const val SLOW_MS = 1_000L
    }
}
