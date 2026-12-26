// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The thumbnails panel (ADR 0020) in each of its places, with the fake engine. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ThumbnailsPanelTest {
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
    private val grid get() = composeRule.onNodeWithTag(PAGE_THUMBNAILS_TAG)

    /** Opens a document in a window that says it is [width] wide, which decides where the panel shows. */
    private fun open(width: Int, pages: List<FakePage> = List(PAGES) { FakePage() }, height: Int = 600) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { FakeDocument(pages).asSource("thumbnails.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                TestWindow(width.dp, if (width >= BESIDE) height.dp else 800.dp, exact = width >= BESIDE) {
                    val state by viewModel.state.collectAsState()
                    ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                }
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

    private fun thumbnail(page: Int) = composeRule.onNode(
        hasContentDescription(pageOf(page)) and hasAnyAncestor(hasTestTag(PAGE_THUMBNAILS_TAG))
    )

    private fun openThumbnails() {
        // After a tap that shows the bars, the canvas waits first whether it becomes a double tap.
        val menu = context.getString(R.string.viewer_more_options)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(menu), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(menu).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText(context.getString(R.string.viewer_thumbnails)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    private fun shownPage() = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun waitUntilOn(page: Int) = try {
        composeRule.waitUntil(TIMEOUT_MS) { shownPage() == pageOf(page) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("The document is on ${shownPage()}, not on ${pageOf(page)}", e)
    }

    private fun renderedThumbnails(): Set<Int> = composeRule.runOnIdle {
        val cache = checkNotNull(viewModel.state.value as? ViewerUiState.Showing).document.renderer.cache
        (0 until PAGES).filter { page -> cache.keysOf(page).any { it.isThumbnail } }.map { it + 1 }.toSet()
    }

    private fun goesToAPageAndCloses(width: Int) {
        open(width)
        openThumbnails()
        thumbnail(1).assertIsDisplayed().assertIsSelected()
        composeRule.waitUntil(TIMEOUT_MS) { renderedThumbnails().containsAll(listOf(1, 2, 3)) }

        grid.performScrollToIndex(TARGET - 1)
        thumbnail(TARGET).performClick()

        waitUntilOn(TARGET)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)

        // Opened again, it is where the reader is. The bars went with the jump; a tap brings them back.
        composeRule.waitUntilDoesNotExist(hasContentDescription(context.getString(R.string.viewer_more_options)), TIMEOUT_MS)
        canvas.performClick()
        openThumbnails()
        thumbnail(TARGET).assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun onPhonesATapInTheSheetGoesToThePageAndClosesIt() = goesToAPageAndCloses(width = 400)

    @Test
    fun onMediumWindowsATapInTheSideSheetGoesToThePageAndClosesIt() = goesToAPageAndCloses(width = 700)

    @Test
    fun theSideSheetClosesWithItsButton() {
        open(width = 700)
        openThumbnails()
        composeRule.onNodeWithText(context.getString(R.string.viewer_close)).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        // Closed for good, and ready to open again.
        openThumbnails()
        thumbnail(1).assertIsSelected()
    }

    @Test
    fun onWideWindowsThePanelStaysBesideTheDocumentAndFollowsIt() {
        open(width = BESIDE)
        val alone = bounds()
        openThumbnails()
        val beside = bounds()
        assertThat(beside.left).isEqualTo(alone.left)
        assertThat(beside.width).isLessThan(alone.width)
        thumbnail(1).assertIsSelected()

        grid.performScrollToIndex(TARGET - 1)
        thumbnail(TARGET).performSemanticsAction(SemanticsActions.OnClick)
        // Two pages are side by side here: 150 and 151, and the reader is on both.
        waitUntilOn(TARGET)
        thumbnail(TARGET).assertIsSelected()
        thumbnail(TARGET + 1).assertIsSelected()

        // The reader moves on in the document; the panel comes along.
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, SCROLL_BACK_PX) }
        composeRule.waitForIdle()
        assertThat(shownPage()).isNotEqualTo(pageOf(TARGET))
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        composeRule.onAllNodes(hasAnyAncestor(hasTestTag(PAGE_THUMBNAILS_TAG)) and selected).assertCountEquals(2)
    }

    @Test
    fun otherPanelsLeaveThePanelBesideTheDocumentOpenAndItReadsAsTheDocumentDoes() {
        open(width = BESIDE)
        openThumbnails()
        assertThat(left(thumbnail(1))).isLessThan(left(thumbnail(2)))

        composeRule.onNodeWithContentDescription(
            context.getString(R.string.viewer_more_options)
        ).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_layout_menu)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText(context.getString(R.string.viewer_layout_right_to_left)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertThat(left(thumbnail(1))).isGreaterThan(left(thumbnail(2)))
    }

    @Test
    fun backAndATapBesideTheSideSheetCloseIt() {
        open(width = 700)
        openThumbnails()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)

        openThumbnails()
        composeRule.onNode(isDialog()).performTouchInput { click(Offset(2f, centerY)) }
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        assertThat(shownPage()).isEqualTo(pageOf(1))
    }

    @Test
    fun aDamagedPageSaysSoAndTheOthersAreRendered() {
        open(width = 400, pages = List(PAGES) { FakePage(damaged = it == DAMAGED - 1) })
        openThumbnails()
        composeRule.waitUntil(TIMEOUT_MS) { renderedThumbnails().containsAll(listOf(1, DAMAGED + 1)) }
        val damaged = context.getString(R.string.viewer_page_damaged, DAMAGED)
        composeRule.onNode(hasContentDescription(damaged) and hasAnyAncestor(hasTestTag(PAGE_THUMBNAILS_TAG))).assertIsDisplayed()
        assertThat(renderedThumbnails()).doesNotContain(DAMAGED)
    }

    @Test
    fun onSquareWindowsThePanelKeepsThePlaceAndTheZoom() {
        // Wider than tall without the panel, taller than wide beside it: two pages side by side all the same.
        open(width = BESIDE, height = 800)
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, SCROLL_PX) }
        canvas.performTouchInput { doubleClick(Offset(width / 4f, height / 4f)) }
        composeRule.waitForIdle()
        val place = place()
        assertThat(place.anchor.zoom).isGreaterThan(1f)

        openThumbnails()
        assertSamePlace(place)
        composeRule.onNodeWithText(context.getString(R.string.viewer_close)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        assertSamePlace(place)
    }

    private fun place() = composeRule.runOnIdle { checkNotNull(viewModel.state.value as? ViewerUiState.Showing).document.place }

    private fun assertSamePlace(expected: ReadingPlace) {
        val now = place().anchor
        assertThat(now.page).isEqualTo(expected.anchor.page)
        assertThat(now.offset).isWithin(0.01).of(expected.anchor.offset)
        assertThat(now.zoom).isEqualTo(expected.anchor.zoom)
    }

    /** Opens the panel beside the document with the keyboard's focus on its "Close" button. */
    private fun openWithFocusOnClose() {
        open(width = BESIDE)
        openThumbnails()
        // A real key press leaves touch mode, where buttons take no focus.
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNodeWithText(context.getString(R.string.viewer_close)).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithText(context.getString(R.string.viewer_close)).assertIsFocused()
    }

    // One key that moves the document per test: it hides the bars, and Android 9 then shows a window of its own over the
    // app ("Viewing full screen"), which takes the keys after it.

    @Test
    fun theDocumentsKeysWorkInThePanelBesideIt() {
        openWithFocusOnClose()
        sendKey(KeyEvent.KEYCODE_MOVE_END)
        assertThat(shownPage()).isEqualTo(pageOf(PAGES))
    }

    @Test
    fun theDocumentsKeysWorkAfterThePanelBesideItClosed() {
        openWithFocusOnClose()
        sendKey(KeyEvent.KEYCODE_ENTER)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        sendKey(KeyEvent.KEYCODE_MOVE_END)
        assertThat(shownPage()).isEqualTo(pageOf(PAGES))
    }

    private fun sendKey(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        composeRule.waitForIdle()
    }

    @Test
    fun theSheetsGridReachesTheBottomOfTheScreen() {
        open(width = 400)
        openThumbnails()
        // To its full height.
        grid.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        val screen = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInWindow
        assertThat(grid.fetchSemanticsNode().boundsInWindow.bottom).isWithin(1f).of(screen.bottom)
    }

    private fun left(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().positionInRoot.x

    /** Also what is off the test's screen. */
    private fun bounds(): Rect = canvas.fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }

    private companion object {
        const val PAGES = 200
        const val TARGET = 150
        const val DAMAGED = 2

        /** Wide enough for the panel beside the document, with no button of the top bar cut by the phone's edge. */
        const val BESIDE = 980

        const val SCROLL_PX = 5_000f

        /** Dozens of pages back. */
        const val SCROLL_BACK_PX = -50_000f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
