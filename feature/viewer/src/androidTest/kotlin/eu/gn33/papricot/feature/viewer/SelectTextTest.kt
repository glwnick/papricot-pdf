// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import eu.gn33.papricot.core.model.Rect as PageRect

/** Selecting text with a long press, the handles, the menu and the keys (ADR 0023). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SelectTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)
    private val restoration = StateRestorationTester(composeRule)
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
    private val startHandle get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_selection_start))
    private val endHandle get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_selection_end))

    @Before
    fun emptyClipboard() = instrumentation.runOnMainSync { clipboard.setPrimaryClip(ClipData.newPlainText("", NOTHING)) }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun open(document: FakeDocument = DOCUMENT) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("words.pdf") } }
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageOf(0)), TIMEOUT_MS)
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page + 1, DOCUMENT.pages.size)

    private fun topOf(page: Int) = composeRule.onNodeWithContentDescription(pageOf(page)).fetchSemanticsNode().positionInRoot.y

    /** The place of the letter at [index] of the line at [line] of a page, on screen. */
    private fun place(index: Float, line: Int, page: Int = 0): Offset {
        val node = composeRule.onNodeWithContentDescription(pageOf(page)).fetchSemanticsNode()
        val shown = Rect(node.positionInRoot, node.size.toSize())
        val scale = shown.width / FakePage.A4.width
        val canvas = canvas.fetchSemanticsNode().positionInRoot
        return shown.topLeft - canvas + Offset((LEFT + index * LETTER) * scale, (TOP + line * LEADING + HEIGHT / 2) * scale)
    }

    private fun longPress(index: Float, line: Int, page: Int = 0) {
        val place = place(index, line, page)
        canvas.performTouchInput { longClick(place, LONG_PRESS_MS) }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
    }

    /** Takes hold of the handle that is at [from] and drags it on to [to], both places in the text. */
    private fun drag(isEnd: Boolean, from: Offset, to: Offset, finish: TouchInjectionScope.() -> Unit = { up() }) {
        val origin = canvas.fetchSemanticsNode().positionInRoot
        val handle = (if (isEnd) endHandle else startHandle).fetchSemanticsNode().boundsInRoot.center - origin
        canvas.performTouchInput {
            down(handle)
            repeat(STEPS) { moveTo(handle + (to - from) * ((it + 1f) / STEPS)) }
            finish()
        }
        composeRule.waitForIdle()
    }

    /** In the menu, a window of Android's own. Compose, which shows it, goes on only while it is the one that waits. */
    private fun menuItem(text: String): UiObject2 {
        composeRule.waitUntil("\"$text\" in the menu", TIMEOUT_MS) { device.hasObject(By.text(text)) }
        // A touch while the menu still appears goes to the page behind it.
        device.waitForIdle()
        return device.findObject(By.text(text))
    }

    private fun assertNotInMenu(text: String) =
        composeRule.waitUntil("no \"$text\" in the menu", TIMEOUT_MS) { !device.hasObject(By.text(text)) }

    private val copy get() = context.getString(android.R.string.copy)

    private fun assertCopies(text: String) {
        menuItem(copy).click()
        composeRule.waitUntil("a copy", TIMEOUT_MS) { copied() != NOTHING }
        assertThat(copied()).isEqualTo(text)
        assertThat(clipboard.primaryClip?.description?.label).isNull()
        startHandle.assertDoesNotExist()
    }

    private fun copied() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    private fun awaitLinks() {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasContentDescription(context.getString(R.string.viewer_link_to_address, ADDRESS)))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun press(code: Int, meta: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(0, 0, action, code, 0, meta))
        composeRule.waitForIdle()
    }

    @Test
    fun aLongPressSelectsAWordToCopy() {
        open()
        longPress(8f, line = 0)
        assertCopies("second")
        assertNotInMenu(copy)
    }

    @Test
    fun aWordIsSelectedEvenIfItsPageIsReadAfterTheFingerLeft() {
        val isRead = CompletableDeferred<Unit>()
        engine.beforeTextLayout = { isRead.await() }
        open()
        val place = place(8f, line = 0)
        canvas.performTouchInput { longClick(place, LONG_PRESS_MS) }
        composeRule.waitForIdle()
        startHandle.assertDoesNotExist()
        isRead.complete(Unit)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_search)).assertExists()
        assertCopies("second")
    }

    @Test
    fun handlesChangeTheSelectionLetterByLetterAcrossLines() {
        open()
        longPress(8f, line = 0)
        drag(isEnd = true, from = place(12f, line = 0), to = place(3f, line = 2))
        drag(isEnd = false, from = place(6f, line = 0), to = place(8f, line = 0))
        assertCopies("cond third\nfourth fifth sixth\nsev")
    }

    @Test
    fun aHandleDraggedPastTheOtherGoesOnAsThatOne() {
        open()
        longPress(8f, line = 1)
        drag(isEnd = true, from = place(12f, line = 1), to = place(6f, line = 0))
        assertCopies("second third\nfourth")
    }

    @Test
    fun aLongPressDraggedOnSelectsWords() {
        open()
        val (from, to) = place(8f, line = 0) to place(9f, line = 1)
        canvas.performTouchInput {
            down(from)
            advanceEventTime(LONG_PRESS_MS)
        }
        composeRule.mainClock.advanceTimeBy(LONG_PRESS_MS)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
        canvas.performTouchInput {
            repeat(STEPS) { moveTo(from + (to - from) * ((it + 1f) / STEPS)) }
            up()
        }
        assertCopies("second third\nfourth fifth")
    }

    @Test
    fun theDocumentMovesOnUnderAHandleAtTheBottom() {
        open()
        longPress(1f, line = 0)
        val bottom = Offset(place(1f, line = 0).x, canvas.fetchSemanticsNode().size.height - 1f)
        drag(isEnd = true, from = place(5f, line = 0), to = bottom) {
            repeat(SCROLL_FRAMES) { moveBy(Offset(if (it % 2 == 0) 1f else -1f, 0f), FRAME_MS) }
            up()
        }
        // The handle may be behind the navigation bar now, where the document stopped.
        menuItem(copy).click()
        composeRule.waitUntil(TIMEOUT_MS) { copied() != NOTHING }
        assertThat(copied()).startsWith("first second third\n")
        assertThat(copied()!!.lines().filter { it == LINES.first() }.size).isAtLeast(2)
    }

    @Test
    fun fromRightToLeftTheStartIsAtTheRight() {
        val line = FakeTextRun("שלום עולם", PageRect(LEFT, TOP, LEFT + 9 * LETTER, TOP + HEIGHT), rightToLeft = true)
        open(FakeDocument(List(DOCUMENT.pages.size) { FakePage(text = listOf(line)) }))
        longPress(7f, line = 0)
        assertThat(startHandle.fetchSemanticsNode().boundsInRoot.left).isGreaterThan(endHandle.fetchSemanticsNode().boundsInRoot.left)
        drag(isEnd = true, from = place(5f, line = 0), to = place(2f, line = 0))
        assertCopies("שלום עו")
    }

    @Test
    fun selectAllIsTheWholeDocument() {
        open()
        longPress(8f, line = 0)
        menuItem(context.getString(android.R.string.selectAll)).click()
        startHandle.assertExists()
        assertNotInMenu(context.getString(android.R.string.selectAll))
        assertCopies(List(DOCUMENT.pages.size) { LINES }.flatten().joinToString("\n"))
    }

    @Test
    fun aTapOrEscapeOrBackGivesTheSelectionUpAndNothingElse() {
        open()
        val giveUp = listOf<() -> Unit>(
            { canvas.performTouchInput { click(center) } },
            { press(KeyEvent.KEYCODE_ESCAPE) },
            { press(KeyEvent.KEYCODE_BACK) },
        )
        for (action in giveUp) {
            longPress(8f, line = 0)
            action()
            composeRule.waitUntilDoesNotExist(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
            composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_search)).assertExists()
        }
        assertNotInMenu(copy)
    }

    @Test
    fun keysSelectAllAndCopy() {
        open()
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntil(TIMEOUT_MS) { copied()?.startsWith("first second") == true }
        startHandle.assertDoesNotExist()
    }

    @Test
    fun shiftDownOnAPagesLastLineGoesToTheNextPagesFirstLine() {
        open()
        longPress(10f, line = 2)
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntil("a copy", TIMEOUT_MS) { copied() != NOTHING }
        // From the end of "eighth" to the same place in the next page's first line.
        assertThat(copied()).isEqualTo("eighth\nfirst second t")
    }

    @Test
    fun aLongPressBesideTheTextIsNone() {
        open()
        val blank = place(5f, line = 12)
        val before = topOf(page = 1)
        canvas.performTouchInput {
            down(blank)
            advanceEventTime(LONG_PRESS_MS)
        }
        composeRule.mainClock.advanceTimeBy(LONG_PRESS_MS)
        composeRule.waitForIdle()
        startHandle.assertDoesNotExist()
        // The finger that rested can still move the document.
        canvas.performTouchInput {
            repeat(STEPS) { moveBy(Offset(0f, -20f)) }
            advanceEventTime(LONG_PRESS_MS)
            up()
        }
        composeRule.waitForIdle()
        assertThat(topOf(page = 1)).isLessThan(before)
    }

    @Test
    fun aLongPressOnALinkSelectsItsText() {
        val area = PageRect(LEFT, TOP, LEFT + 18 * LETTER, TOP + HEIGHT)
        val link = Link(area, LinkTarget.External(ADDRESS))
        open(FakeDocument(DOCUMENT.pages.map { it.copy(links = listOf(link)) }))
        awaitLinks()
        longPress(8f, line = 0)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertCopies("second")
    }

    @Test
    fun withTextSelectedATapOnALinkOnlyGivesItUp() {
        val link = Link(PageRect(LEFT, 300f, LEFT + 200, 350f), LinkTarget.External(ADDRESS))
        open(FakeDocument(DOCUMENT.pages.map { it.copy(links = listOf(link)) }))
        awaitLinks()
        longPress(8f, line = 0)
        val onLink = place(5f, line = 7)
        canvas.performTouchInput { click(onLink) }
        composeRule.waitUntilDoesNotExist(hasContentDescription(context.getString(R.string.viewer_selection_start)), TIMEOUT_MS)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        // The next one follows it.
        canvas.performTouchInput { click(onLink) }
        composeRule.waitUntilExactlyOneExists(isDialog(), TIMEOUT_MS)
    }

    @Test
    fun aSlowCopyIsGivenUpWithItsSelection() {
        val isRead = CompletableDeferred<Unit>()
        engine.beforeTextLayout = { if (it.value == DOCUMENT.pages.lastIndex) isRead.await() }
        open()
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_selection_reading)), TIMEOUT_MS)
        press(KeyEvent.KEYCODE_ESCAPE)
        composeRule.waitUntilDoesNotExist(hasText(context.getString(R.string.viewer_selection_reading)), TIMEOUT_MS)
        longPress(8f, line = 0)
        isRead.complete(Unit)
        Thread.sleep(READING_MS)
        composeRule.waitForIdle()
        assertThat(copied()).isEqualTo(NOTHING)
        startHandle.assertExists()
        assertCopies("second")
    }

    @Test
    fun scrollingWithEverythingSelectedDrawsThePagesFirst() {
        val read = CopyOnWriteArrayList<Int>()
        engine.beforeTextLayout = { read += it.value }
        open()
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntil(TIMEOUT_MS) { 0 in read }
        val isDrawn = CompletableDeferred<Unit>()
        engine.beforeRender = { isDrawn.await() }
        repeat(FLINGS) { canvas.performTouchInput { swipeUp() } }
        Thread.sleep(READING_MS)
        composeRule.waitForIdle()
        assertThat(read).doesNotContain(DOCUMENT.pages.lastIndex)
        isDrawn.complete(Unit)
        composeRule.waitUntil(TIMEOUT_MS) { DOCUMENT.pages.lastIndex in read }
    }

    @Test
    fun theSelectionOutlivesTheScreen() {
        open()
        longPress(8f, line = 0)
        menuItem(copy)
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_selection_end)), TIMEOUT_MS)
        assertCopies("second")
    }

    @Test
    fun pagesWithoutTextSaySo() {
        open(FakeDocument(List(DOCUMENT.pages.size) { FakePage() }))
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_selection_empty)), TIMEOUT_MS)
        assertThat(copied()).isEqualTo(NOTHING)
    }

    @Test
    fun moreTextThanOtherAppsCanTakeSaysSo() {
        val line = FakeTextRun("x".repeat(50_000), PageRect(LEFT, TOP, LEFT + 200, TOP + HEIGHT))
        open(FakeDocument(List(6) { FakePage(text = listOf(line)) }))
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_selection_too_long)), TIMEOUT_MS)
        assertThat(copied()).isEqualTo(NOTHING)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val LONG_PRESS_MS = 800L
        const val SCROLL_FRAMES = 150
        const val FRAME_MS = 16L
        const val STEPS = 10
        const val FLINGS = 6
        const val READING_MS = 500L
        const val ADDRESS = "https://example.org/"
        const val NOTHING = "nothing yet"

        /** In points: the letters of the pages' text are as wide as each other. */
        const val LEFT = 80f
        const val TOP = 100f
        const val LETTER = 20f
        const val HEIGHT = 24f
        const val LEADING = 30f

        val LINES = listOf("first second third", "fourth fifth sixth", "seventh eighth")
        val DOCUMENT = FakeDocument(
            List(6) {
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
