// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeBox
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * After an edit the canvas shows the page as it is now (docs/adr/0048-editing-performance.md): an image with the
 * changed part drawn over it looks exactly like the same image rendered whole again, at zoom 1 and in tiles zoomed in.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class EditRedrawTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    private val shown get() = (viewModel.state.value as ViewerUiState.Showing).document

    /** Paper with boxes around the middle of the page, so a seam or a shift of the patch would show. */
    private val document = FakeDocument(
        List(PAGES) {
            FakePage(
                paperColor = PAPER,
                boxes = listOf(FakeBox(Rect(200f, 300f, 400f, 560f), BOX), FakeBox(Rect(290f, 410f, 330f, 450f), INNER_BOX)),
            )
        },
    )

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("Opened by request") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("boxes.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        awaitViewDrawn()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    @Test
    fun aPatchedPageLooksAsWhenRenderedWholeAtZoomOne() {
        assertPatchedLooksAsWhole()
    }

    @Test
    fun aPatchedTileLooksAsWhenRenderedWholeZoomedIn() {
        val page = composeRule.onNodeWithContentDescription(pageOne()).fetchSemanticsNode().boundsInRoot
        val baseZoom = engine.renderRequests.first().zoom
        // Zoomed in around the middle of the page, where the square goes.
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { doubleClick(page.center) }
        composeRule.waitUntil(TIMEOUT_MS) {
            engine.renderRequests.any { abs(it.zoom / baseZoom - Camera.DOUBLE_TAP_ZOOM) < ZOOM_TOLERANCE }
        }
        awaitViewDrawn()
        assertPatchedLooksAsWhole()
    }

    private fun assertPatchedLooksAsWhole() {
        runBlocking(Dispatchers.Main) {
            val _ = shown.file.edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE))
        }
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnUiThread { hasPatches() && shown.renderer.isViewComplete } }
        awaitViewDrawn()
        val patched = composeRule.onRoot().captureToImage().toPixelMap()

        // The whole page changed, as the renderer is told: every image of it is rendered whole.
        composeRule.runOnIdle { shown.renderer.redraw(listOf(PageChange(PageIndex(0), listOf(WHOLE_PAGE)))) }
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnUiThread { !hasPatches() && shown.renderer.isViewComplete } }
        awaitViewDrawn()
        val whole = composeRule.onRoot().captureToImage().toPixelMap()

        assertSame(patched, whole)
    }

    private fun hasPatches(): Boolean = shown.renderer.cache.keysOf(0).any { shown.renderer.cache.patchesOf(it).isNotEmpty() }

    /**
     * Waits until the view has every image and is drawn. The state is read on the main thread, not once Compose is idle:
     * while many images arrive (tiles on the slow Android 9 emulator) Compose stays busy drawing each, longer than an
     * idle wait lasts.
     */
    private fun awaitViewDrawn() {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.runOnUiThread { viewModel.state.value is ViewerUiState.Showing && shown.renderer.isViewComplete }
        }
        composeRule.waitForIdle()
    }

    private fun assertSame(patched: PixelMap, whole: PixelMap) {
        assertThat(patched.width).isEqualTo(whole.width)
        var differing = 0
        var first = ""
        for (y in 0 until whole.height) {
            for (x in 0 until whole.width) {
                val a = patched[x, y].toArgb()
                val b = whole[x, y].toArgb()
                val apart = listOf(24, 16, 8, 0).maxOf { abs((a shr it and 0xFF) - (b shr it and 0xFF)) }
                if (apart <= COLOR_TOLERANCE) continue
                if (differing++ == 0) first = "($x, $y): ${Integer.toHexString(a)} patched, ${Integer.toHexString(b)} whole"
            }
        }
        assertWithMessage("Pixels that differ from the page rendered whole, first at $first").that(differing).isEqualTo(0)
    }

    private fun pageOne() = context.getString(R.string.viewer_page_of, 1, PAGES)

    private companion object {
        const val PAGES = 3
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val ZOOM_TOLERANCE = 0.05f

        /** Hardware bitmaps drawn on the GPU may round a level differently; a seam or shift differs by far more. */
        const val COLOR_TOLERANCE = 2
        const val PAPER = 0xFFF4F0E6.toInt()
        const val BOX = 0xFF3A6EA5.toInt()
        const val INNER_BOX = 0xFFD94F2B.toInt()
        val WHOLE_PAGE = Rect(0f, 0f, 595f, 842f)

        /** A small square over the middle of the boxes, half transparent, so it changes only that part of the page. */
        val SQUARE = AnnotationsDocument.SQUARE.content.copy(bounds = Rect(270f, 390f, 330f, 450f))
    }
}
