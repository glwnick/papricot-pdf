// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ComponentCallbacks2
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.RenderPlanner
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The document canvas with a real ViewModel and renderer, on the fake engine, as the user drives it. */
@RunWith(AndroidJUnit4::class)
class DocumentCanvasTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private var viewModel: ViewerViewModel? = null

    /** A distinct paper color per page, so a screenshot tells which page is where. */
    private val colors = List(PAGES) { Color.HSVToColor(floatArrayOf(it * 360f / PAGES, 0.4f, 0.95f)) }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel?.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun open(
        document: FakeDocument = coloredDocument(),
        restoration: StateRestorationTester? = null,
        budgetBytes: Long = BUDGET_BYTES,
    ) {
        val model =
            ViewerViewModel(
                engine,
                DocumentSources { error("URIs are not used here") },
                ReadOnlyFiles,
                DocumentHistory.None,
                BitmapPageImageFactory,
                ViewerSettings(budgetBytes),
            )
        viewModel = model
        composeRule.runOnIdle { model.open { document.asSource("long.pdf") } }
        val content: @Composable () -> Unit = {
            PapricotTheme {
                val state by model.state.collectAsState()
                ViewerScreen(
                    state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {}
                )
            }
        }
        if (restoration == null) composeRule.setContent(content) else restoration.setContent(content)
    }

    private fun coloredDocument() = FakeDocument(List(PAGES) { FakePage(paperColor = colors[it]) })

    private fun pageLabel(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun waitUntilShown(page: Int) = composeRule.waitUntil(TIMEOUT_MS) {
        composeRule.onAllNodesWithContentDescription(pageLabel(page)).fetchSemanticsNodes().isNotEmpty()
    }

    /** The page the canvas says the reader is on (the top bar, which shows it too, hides once the document moves). */
    private fun currentPage(): Int {
        val position = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        return (1..PAGES).first { pageLabel(it) == position }
    }

    /** Checks that the middle of the visible part of [page] shows that page's paper. */
    private fun assertPageDrawn(page: Int) {
        waitUntilShown(page)
        composeRule.waitForIdle()
        val image = composeRule.onRoot().captureToImage().toPixelMap()
        val bounds = composeRule.onNodeWithContentDescription(pageLabel(page)).fetchSemanticsNode().boundsInRoot
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().boundsInRoot
        val visible: Rect = bounds.intersect(canvas)
        val color = image[visible.center.x.toInt(), visible.center.y.toInt()]
        assertColorNear(color.toArgb(), colors[page - 1], "middle of page $page")
        assertThat(visible.isEmpty).isFalse()
    }

    @Test
    fun showsTheFirstPagesAtOnceAndLaterPagesAsTheyScrollIntoView() {
        open()
        assertPageDrawn(1)
        composeRule.onNodeWithText(pageLabel(1)).assertIsDisplayed()

        repeat(3) { composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { swipeUp(durationMillis = 800) } }
        val page = currentPage()
        assertThat(page).isGreaterThan(2)
        assertPageDrawn(page)
    }

    @Test
    fun aFastFlingKeepsMovingAfterTheFingerLifts() {
        open()
        waitUntilShown(1)
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { swipeUp(durationMillis = 60) }
        composeRule.waitForIdle()
        val page = currentPage()
        // A slow drag over the same distance moves less than two pages; the fling carries it further.
        assertThat(page).isAtLeast(4)
        assertPageDrawn(page)
    }

    @Test
    fun pinchZoomRendersSharpTilesAtTheZoomOnScreen() {
        open()
        waitUntilShown(1)
        val baseZoom = engine.renderRequests.first().zoom
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput {
            pinch(center - Offset(100f, 0f), center - Offset(300f, 0f), center + Offset(100f, 0f), center + Offset(300f, 0f))
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(TIMEOUT_MS) { engine.renderRequests.any { it.zoom > baseZoom * 2 } }

        val tiles = engine.renderRequests.filter { it.zoom > baseZoom * 2 }
        assertThat(tiles.all { it.region.width <= RenderPlanner.TILE_SIZE && it.region.height <= RenderPlanner.TILE_SIZE }).isTrue()
        // Fingers 200 pixels apart moved to 600: three times the zoom, one zoom for every tile.
        assertThat(tiles.map { it.zoom }.toSet()).hasSize(1)
        assertThat(tiles.first().zoom / baseZoom).isWithin(ZOOM_TOLERANCE).of(3f)
        assertPageDrawn(currentPage())
    }

    @Test
    fun doubleTapZoomsInAndAgainBack() {
        open()
        waitUntilShown(1)
        val baseZoom = engine.renderRequests.first().zoom
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

        canvas.performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        // Zoomed in, the page is wider than the screen, so it scrolls sideways; sharp tiles at 250% follow.
        assertThat(horizontalScrollRange()).isGreaterThan(0f)
        composeRule.waitUntil(
            TIMEOUT_MS
        ) { engine.renderRequests.any { abs(it.zoom / baseZoom - Camera.DOUBLE_TAP_ZOOM) < ZOOM_TOLERANCE } }

        canvas.performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        assertThat(horizontalScrollRange()).isEqualTo(0f)
        assertPageDrawn(currentPage())
    }

    private fun horizontalScrollRange(): Float =
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].maxValue()

    @Test
    fun accessibilityServicesCanScrollTheDocument() {
        open()
        waitUntilShown(1)
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
            assertThat(scrollBy(0f, SCROLL_FOR_A11Y)).isTrue()
        }
        composeRule.waitForIdle()
        assertThat(currentPage()).isGreaterThan(2)
    }

    @Test
    fun positionSurvivesTheActivityBeingRecreated() {
        val restoration = StateRestorationTester(composeRule)
        open(restoration = restoration)
        waitUntilShown(1)
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, SCROLL_FOR_A11Y) }
        composeRule.waitForIdle()
        val page = currentPage()

        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertThat(currentPage()).isEqualTo(page)
        assertPageDrawn(page)
    }

    @Test
    fun staysWithinItsMemoryBudgetAndGivesMemoryBackInTheBackground() {
        // Room for about four phone-width pages: the visible ones and a little ahead.
        val budget = 24L * 1024 * 1024
        open(budgetBytes = budget)
        waitUntilShown(1)
        val renderer = { (checkNotNull(viewModel).state.value as ViewerUiState.Showing).document.renderer }
        repeat(SCROLLS) {
            composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { swipeUp(durationMillis = 400) }
            composeRule.waitForIdle()
            composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { renderer().isViewComplete } }
            composeRule.runOnIdle { assertThat(renderer().cache.bytes).isAtMost(budget) }
        }

        composeRule.runOnIdle {
            checkNotNull(viewModel).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            assertThat(renderer().cache.bytes).isEqualTo(0)
        }
        // Back in view, the pages on screen are rendered again.
        assertPageDrawn(currentPage())
    }

    @Test
    fun aPageTheReaderReachesBeforeItsSizeIsReadShowsInItsOwnShape() {
        // Page 1 takes long to draw, and the last pages, of another shape, are far beyond those read before it.
        val pageOne = CompletableDeferred<Unit>()
        engine.beforeRender = { request -> if (request.page.value < LONG_PAGES / 2) pageOne.await() }
        open(FakeDocument(List(LONG_PAGES) { FakePage(size = if (it < LONG_PAGES / 2) FakePage.A4 else PageSize(842f, 595f)) }))
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performKeyInput { pressKey(Key.MoveEnd) }

        val last = context.getString(R.string.viewer_page_of, LONG_PAGES, LONG_PAGES)
        composeRule.waitUntil(TIMEOUT_MS) {
            val renderer = (checkNotNull(viewModel).state.value as ViewerUiState.Showing).document.renderer
            composeRule.runOnIdle { renderer.isViewComplete }
        }
        val size = composeRule.onNodeWithContentDescription(last).fetchSemanticsNode().size
        assertThat(size.width).isGreaterThan(size.height)
        pageOne.complete(Unit)
    }

    @Test
    fun damagedPageSaysSoAndTheOthersStillShow() {
        open(FakeDocument(listOf(FakePage(damaged = true), FakePage(paperColor = colors[1]), FakePage())))
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithContentDescription(
                context.getString(R.string.viewer_page_damaged, 1)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_damaged, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_of, 1, 3)).assertIsDisplayed()
    }

    private fun assertColorNear(actual: Int, expected: Int, where: String) {
        val channels = listOf(16, 8, 0).map { shift -> abs((actual shr shift and 0xFF) - (expected shr shift and 0xFF)) }
        assertWithMessage("${Integer.toHexString(actual)} instead of ${Integer.toHexString(expected)} at the $where")
            .that(channels.max()).isAtMost(COLOR_TOLERANCE)
    }

    private companion object {
        const val PAGES = 30
        const val LONG_PAGES = 300
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val ZOOM_TOLERANCE = 0.05f
        const val COLOR_TOLERANCE = 3
        const val SCROLL_FOR_A11Y = 6000f
        const val SCROLLS = 8
    }
}
