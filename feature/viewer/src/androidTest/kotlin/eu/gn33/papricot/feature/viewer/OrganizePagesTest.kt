// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.waitUntilNodeCount
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Organizing pages (docs/adr/0066-organizing-pages.md): every action, by touch, mouse, keyboard and TalkBack's actions. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OrganizePagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    private val document get() = (viewModel.state.value as ViewerUiState.Showing).document
    private val restoration = StateRestorationTester(composeRule)
    private val grid get() = composeRule.onNodeWithTag(ORGANIZE_GRID_TAG)

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun open(
        shown: FakeDocument = FakeDocument(List(PAGES) { FakePage() }),
        width: Int = PHONE,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        startApp(shown)
        restoration.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                PapricotTheme {
                    TestWindow(width.dp, 700.dp, exact = width > PHONE) {
                        val state by viewModel.state.collectAsState()
                        ViewerScreen(
                            state = state,
                            onOpenClick = {},
                            onPasswordSubmit = {},
                            onPasswordCancel = {},
                            onRetry = {},
                            changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                        )
                    }
                }
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_BUTTON_TAG), TIMEOUT_MS)
    }

    /** What the app holds once it started and opened [shown]. */
    private fun startApp(shown: FakeDocument) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { shown.asSource("pages.pdf") } }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
    }

    private fun organize() {
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    private fun page(number: Int): SemanticsNodeInteraction {
        val caption = context.getString(R.string.viewer_page_of, number, document.pageCount)
        return composeRule.onNode(hasContentDescription(caption) and hasAnyAncestor(hasTestTag(ORGANIZE_GRID_TAG)))
    }

    private fun tap(tag: String) = composeRule.onNodeWithTag(tag).performClick()

    private fun tapNamed(name: Int) = composeRule.onNodeWithContentDescription(context.getString(name)).performClick()

    /** The pages in their order now, by the numbers they were opened with; copies have higher ones. */
    private fun order() = composeRule.runOnIdle { document.changes.pageIds.let { ids -> List(ids.pageCount) { ids.idOf(it) + 1 } } }

    private fun assertOrder(vararg pages: Int) {
        try {
            composeRule.waitUntil(TIMEOUT_MS) { order() == pages.toList() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("The pages are ${order()}, not ${pages.toList()}", e)
        }
        composeRule.waitForIdle()
    }

    /** The middle of page [number] in the grid, moved by [part] of its width. */
    private fun at(number: Int, part: Float = 0f): Offset {
        val bounds = page(number).fetchSemanticsNode().boundsInRoot
        val origin = grid.fetchSemanticsNode().boundsInRoot.topLeft
        return bounds.center - origin + Offset(bounds.width * part, 0f)
    }

    private fun drag(from: Offset, to: Offset, hold: Long = LONG_PRESS_MS) {
        grid.performTouchInput {
            down(from)
            advanceEventTime(hold)
            move()
        }
        composeRule.waitForIdle()
        grid.performTouchInput {
            for (step in 1..STEPS) moveTo(from + (to - from) * (step / STEPS.toFloat()))
            up()
        }
    }

    private fun action(page: Int, label: String) = composeRule.runOnUiThread {
        val actions = page(page).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertThat(actions.single { it.label == label }.action()).isTrue()
    }

    @Test
    fun pagesSelectedAreTurnedCopiedAndDeletedAndItIsAllUndone() {
        open()
        organize()
        // Until a page is selected, the bar offers what can come in.
        composeRule.onNodeWithTag(INSERT_BLANK_TAG).assertIsEnabled()
        composeRule.onNodeWithTag(ORGANIZE_DELETE_TAG).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.viewer_organize_hint)).assertIsDisplayed()

        page(2).performClick()
        page(3).performClick()
        page(3).performClick()
        page(2).assertIsSelected()
        page(3).assertIsNotSelected()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.viewer_pages_selected, 1, 1)).assertIsDisplayed()

        val upright = document.pageSizes[1]
        tap(ORGANIZE_RIGHT_TAG)
        composeRule.waitUntil(TIMEOUT_MS) { document.pageSizes[1].width == upright.height }
        repeat(3) { turn ->
            tap(ORGANIZE_RIGHT_TAG)
            composeRule.waitUntil(TIMEOUT_MS) { document.changes.steps == turn + 2 }
        }
        assertThat(document.pageSizes[1]).isEqualTo(upright)

        tap(ORGANIZE_DUPLICATE_TAG)
        assertOrder(1, 2, PAGES + 1, 3, 4, 5, 6, 7, 8)
        // The copy is what is moved next.
        page(3).assertIsSelected()
        page(2).assertIsNotSelected()

        tap(ORGANIZE_DELETE_TAG)
        assertOrder(1, 2, 3, 4, 5, 6, 7, 8)
        composeRule.onNodeWithTag(ORGANIZE_DELETE_TAG).assertDoesNotExist()
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_undo)), TIMEOUT_MS)
        composeRule.onNodeWithText(context.getString(R.string.viewer_undo)).performClick()
        assertOrder(1, 2, BACK, 3, 4, 5, 6, 7, 8)

        repeat(5) { tapNamed(R.string.viewer_undo) }
        assertOrder(1, 2, 3, 4, 5, 6, 7, 8)
        composeRule.waitUntil(TIMEOUT_MS) { !document.changes.editState.canUndo }
        tapNamed(R.string.viewer_organize_done)
        composeRule.waitUntilDoesNotExist(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).assertIsDisplayed()
    }

    /** The document is drawn behind the organizer: what stands on its pages asked for the place of one that was gone. */
    @Test
    fun aPageOnScreenWithLinksIsDeleted() {
        val links = listOf(Link(Rect(10f, 10f, 200f, 100f), LinkTarget.Page(PageIndex(0))))
        open(FakeDocument(List(3) { FakePage(PageSize(600f, 200f), links = links) }))
        composeRule.waitUntilNodeCount(hasContentDescription(context.getString(R.string.viewer_link_to_page, "1")), 3, TIMEOUT_MS)
        organize()
        page(2).performClick()
        page(3).performClick()
        tap(ORGANIZE_DELETE_TAG)
        assertOrder(1)
        tapNamed(R.string.viewer_undo)
        composeRule.waitUntil(TIMEOUT_MS) { document.pageCount == 3 }
        composeRule.waitForIdle()
    }

    @Test
    fun aDocumentKeepsAPage() {
        open()
        organize()
        tapNamed(R.string.viewer_pages_select_all)
        composeRule.onNodeWithTag(ORGANIZE_DELETE_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(ORGANIZE_MOVE_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(ORGANIZE_EXTRACT_TAG).assertIsEnabled()
        tapNamed(R.string.viewer_pages_select_none)
        page(1).assertIsNotSelected()
    }

    @Test
    fun pagesAreMovedToAPageNamed() {
        open()
        organize()
        page(1).performClick()
        page(3).performClick()
        tap(ORGANIZE_MOVE_TAG)
        composeRule.onNodeWithTag(PAGE_PLACE_FIELD_TAG).performTextInput("5")
        composeRule.onNodeWithText(context.getString(R.string.viewer_pages_after)).performClick()
        composeRule.onNode(hasText(context.getString(R.string.viewer_pages_move)) and hasAnyAncestor(androidx.compose.ui.test.isDialog()))
            .performClick()
        assertOrder(2, 4, 5, 1, 3, 6, 7, 8)
        page(4).assertIsSelected()
        page(5).assertIsSelected()
    }

    @Test
    fun aPageHeldIsDraggedToItsPlace() {
        open()
        organize()
        drag(at(1), at(3, part = 0.3f))
        assertOrder(2, 3, 1, 4, 5, 6, 7, 8)
        page(3).assertIsNotSelected()
        // Held and let go where it was, it is selected.
        drag(at(2), at(2))
        page(2).assertIsSelected()
        assertOrder(2, 3, 1, 4, 5, 6, 7, 8)
    }

    @Test
    fun aSelectedPageTakesTheOthersWithIt() {
        open()
        organize()
        page(1).performClick()
        page(5).performClick()
        drag(at(5), at(3, part = -0.3f))
        assertOrder(2, 1, 5, 3, 4, 6, 7, 8)
    }

    @Test
    fun aQuickSwipeMovesNoPage() {
        open()
        organize()
        drag(at(4), at(1), hold = 0)
        composeRule.waitForIdle()
        assertThat(order()).isEqualTo((1..PAGES).toList())
        page(4).assertIsNotSelected()
    }

    @Test
    fun aMouseDragsAPageAtOnce() {
        open(width = TABLET)
        organize()
        val from = at(1)
        val to = at(2, part = 0.3f)
        grid.performMouseInput {
            moveTo(from)
            press()
            for (step in 1..STEPS) moveTo(from + (to - from) * (step / STEPS.toFloat()))
            release()
        }
        assertOrder(2, 1, 3, 4, 5, 6, 7, 8)
    }

    @Test
    fun aPageDraggedToTheEdgeScrollsThePagesOn() {
        open(FakeDocument(List(LONG) { FakePage() }))
        organize()
        val from = at(1)
        grid.performTouchInput {
            down(from)
            advanceEventTime(LONG_PRESS_MS)
            move()
            moveTo(bottomCenter + Offset(0f, -2f))
        }
        val last = context.getString(R.string.viewer_page_of, LONG, LONG)
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(last) and hasAnyAncestor(hasTestTag(ORGANIZE_GRID_TAG)), TIMEOUT_MS)
        composeRule.waitForIdle()
        grid.performTouchInput { up() }
        composeRule.waitUntil(TIMEOUT_MS) { order().indexOf(1) > LONG - ROOM }
    }

    @Test
    fun inARightToLeftWindowPagesAreDraggedToo() {
        // The pages of this document still read from left to right.
        open(direction = LayoutDirection.Rtl)
        organize()
        assertThat(at(1).x).isLessThan(at(2).x)
        drag(at(1), at(2, part = 0.3f))
        assertOrder(2, 1, 3, 4, 5, 6, 7, 8)
    }

    @Test
    fun talkBackMovesPagesWithoutDragging() {
        open()
        organize()
        action(2, context.getString(R.string.viewer_pages_move_before, "1"))
        assertOrder(2, 1, 3, 4, 5, 6, 7, 8)
        action(2, context.getString(R.string.viewer_pages_move_after, "3"))
        assertOrder(2, 3, 1, 4, 5, 6, 7, 8)
        page(1).performClick()
        page(2).performClick()
        action(6, context.getString(R.string.viewer_pages_move_here_after))
        assertOrder(1, 4, 5, 6, 2, 3, 7, 8)
        val said = context.resources.getQuantityString(R.plurals.viewer_pages_moved, 2, 2, 5)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(said), TIMEOUT_MS)
    }

    @Test
    fun theKeyboardDoesItToo() {
        open()
        organize()
        press(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnUiThread { document.pageCount } == PAGES && isSelected(PAGES) }
        press(KeyEvent.KEYCODE_ESCAPE)
        composeRule.waitUntil(TIMEOUT_MS) { !isSelected(1) }
        page(2).performClick()
        press(KeyEvent.KEYCODE_D, KeyEvent.META_CTRL_ON)
        assertOrder(1, 2, PAGES + 1, 3, 4, 5, 6, 7, 8)
        press(KeyEvent.KEYCODE_FORWARD_DEL)
        assertOrder(1, 2, 3, 4, 5, 6, 7, 8)
        press(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
        assertOrder(1, 2, BACK, 3, 4, 5, 6, 7, 8)
        press(KeyEvent.KEYCODE_Y, KeyEvent.META_CTRL_ON)
        assertOrder(1, 2, 3, 4, 5, 6, 7, 8)
    }

    private fun isSelected(page: Int) =
        page(page).fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Selected) == true

    private fun press(key: Int, meta: Int = 0) {
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(now, now, action, key, 0, meta))
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aSignedDocumentAsksFirst() {
        open(SIGNED)
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_signatures_pages_title)), TIMEOUT_MS)
        composeRule.onNodeWithTag(ORGANIZE_GRID_TAG).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.viewer_signatures_pages)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()

        // Turned, the screen is as it was; after Android stopped the app, nobody has accepted anything yet.
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.runOnIdle { viewModel.closeDocument() }
        startApp(SIGNED)
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_BUTTON_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(ORGANIZE_GRID_TAG).assertDoesNotExist()
    }

    @Test
    fun aSelectionMadeAfterPagesMovedIsGoneOnceTheAppWasStopped() {
        open()
        organize()
        page(2).performClick()
        tap(ORGANIZE_DUPLICATE_TAG)
        assertOrder(1, 2, PAGES + 1, 3, 4, 5, 6, 7, 8)

        // The document opened again does not have those changes yet, so its pages are not the ones selected.
        composeRule.runOnIdle { viewModel.closeDocument() }
        startApp(FakeDocument(List(PAGES) { FakePage() }))
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ORGANIZE_RIGHT_TAG).assertDoesNotExist()
    }

    @Test
    fun theSelectionStaysAsTheScreenTurns() {
        open()
        organize()
        page(2).performClick()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        page(2).assertIsSelected()
        page(1).assertIsNotSelected()

        tap(ORGANIZE_MOVE_TAG)
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_PLACE_FIELD_TAG), TIMEOUT_MS)
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_PLACE_FIELD_TAG), TIMEOUT_MS)
    }

    @Test
    fun anUndoWhileAPageIsDraggedLeavesItInTheHand() {
        open()
        organize()
        page(1).performClick()
        tap(ORGANIZE_DUPLICATE_TAG)
        assertOrder(1, PAGES + 1, 2, 3, 4, 5, 6, 7, 8)
        val end = at(PAGES + 1, part = 0.4f)
        val third = at(4)
        grid.performTouchInput {
            down(third)
            advanceEventTime(LONG_PRESS_MS)
            move()
        }
        composeRule.waitForIdle()
        press(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
        assertOrder(1, 2, 3, 4, 5, 6, 7, 8)
        grid.performTouchInput {
            moveTo(end)
            up()
        }
        assertOrder(1, 2, 4, 5, 6, 7, 8, 3)
    }

    private companion object {
        val SIGNED = FakeDocument(List(2) { FakePage() }, signatureCount = 1)
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val PAGES = 8

        /** A page that comes back after it was deleted counts as a new one: here the copy, which was the first new one. */
        const val BACK = PAGES + 2

        const val LONG = 60
        const val PHONE = 400
        const val TABLET = 1000
        const val STEPS = 10
        const val LONG_PRESS_MS = 1_000L

        /** How many pages may be on screen after the one let go at the end. */
        const val ROOM = 12
    }
}
