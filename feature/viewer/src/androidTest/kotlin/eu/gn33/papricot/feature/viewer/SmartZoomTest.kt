// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.TwoColumnsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.ZOOM_STEP
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Smart zoom on a two-column page (ADR 0016): a double tap fits the tapped column; zoom commands and keys. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SmartZoomTest {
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
    private val pageDescription get() = context.getString(R.string.viewer_page_of, 1, 1)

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
        composeRule.runOnIdle { viewModel.open { TwoColumnsDocument.fake.asSource("columns.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageDescription), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    /** The page's place on screen, not clipped to the screen: zoomed in, it is wider than the screen. */
    private fun page(): Rect {
        val node = composeRule.onNodeWithContentDescription(pageDescription).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    /** Where page point [x] (in points of the A4 page) is on screen. */
    private fun Rect.screenX(x: Float): Float = left + width * x / A4_WIDTH

    /** Waits until the page stops changing size, as a zoom animation ends. */
    private fun settledPage(): Rect {
        var last = page()
        composeRule.waitUntil(TIMEOUT_MS) {
            val now = page()
            (now == last).also { last = now }
        }
        return last
    }

    @Test
    fun aDoubleTapOnAColumnFitsItToTheScreen() {
        val before = page()
        val column = TwoColumnsDocument.LEFT_COLUMN
        canvas.performTouchInput {
            doubleClick(
                Offset(before.screenX((column.left + column.right) / 2), before.top + before.height * 0.4f)
            )
        }
        composeRule.waitUntil(TIMEOUT_MS) { page().width > before.width * 1.5f }
        val after = settledPage()
        val screen = canvas.fetchSemanticsNode().boundsInRoot
        val margin = with(composeRule.density) { 16.dp.toPx() }
        // Far to the right the page node is clipped, so its width comes from the zoom: the document is as wide as
        // the screen at zoom 1, and the canvas's horizontal scroll range says how much wider it is now.
        val range = canvas.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        val zoom = (range.maxValue() + screen.width) / screen.width
        val zoomed = Rect(after.left, after.top, after.left + before.width * zoom, after.bottom)
        // The column's text, from x 56 to 203 points, now spans the screen less its margins.
        assertThat(zoomed.screenX(56f)).isWithin(margin).of(screen.left + margin)
        assertThat(zoomed.screenX(203f)).isWithin(margin).of(screen.right - margin)

        // A second double tap goes back to the whole page.
        canvas.performTouchInput { doubleClick(center) }
        composeRule.waitUntil(TIMEOUT_MS) { page().width < after.width / 1.5f }
        assertThat(settledPage().width).isWithin(1f).of(before.width)
    }

    /** Reading a page's text cannot be interrupted, as in the real engine; the reader does not wait for it. */
    @Test
    fun aDoubleTapOnAPageWhoseTextIsSlowZoomsAroundTheFinger() {
        val text = CompletableDeferred<Unit>()
        engine.beforeTextBlocks = { withContext(NonCancellable) { text.await() } }
        try {
            val before = page()
            canvas.performTouchInput { doubleClick(Offset(before.center.x, before.top + before.height * 0.4f)) }
            composeRule.waitUntil(SLOW_TEXT_TIMEOUT_MS) { page().width > before.width * 1.5f }
            assertThat(settledPage().width).isWithin(2f).of(before.width * DOUBLE_TAP_ZOOM)
        } finally {
            text.complete(Unit)
        }
    }

    @Test
    fun aDoubleTapAwayFromTextZoomsAroundTheFinger() {
        val before = page()
        // Below both columns, where the page has no text.
        canvas.performTouchInput { doubleClick(Offset(before.center.x, before.top + before.height * 0.85f)) }
        composeRule.waitUntil(TIMEOUT_MS) { page().width > before.width * 1.5f }
        assertThat(settledPage().width).isWithin(2f).of(before.width * DOUBLE_TAP_ZOOM)
    }

    @Test
    fun zoomKeysAndCommandsZoomInStepsAndBack() {
        val before = page()
        canvas.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Equals) } }
        composeRule.waitUntil(TIMEOUT_MS) { page().width > before.width * 1.1f }
        assertThat(settledPage().width).isWithin(2f).of(before.width * ZOOM_STEP)

        canvas.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Zero) } }
        composeRule.waitUntil(TIMEOUT_MS) { page().width < before.width * 1.1f }
        assertThat(settledPage().width).isWithin(1f).of(before.width)

        // Zooming moved the document, which hid the bars; a tap shows them and their menu again.
        canvas.performTouchInput { click(center) }
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.viewer_zoom_in)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { page().width > before.width * 1.1f }
        assertThat(settledPage().width).isWithin(2f).of(before.width * ZOOM_STEP)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SLOW_TEXT_TIMEOUT_MS = 3_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val A4_WIDTH = 595f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
