// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.net.Uri
import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentPlace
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
import java.util.concurrent.ConcurrentHashMap

/** A document closed and opened again shows the same part of the same page, at the same zoom and layout (ADR 0018). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RememberedPlaceDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val history = PlacesOnly()
    private lateinit var viewModel: ViewerViewModel

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    @Before
    fun open() {
        val document = FakeDocument(List(PAGES) { FakePage() })
        viewModel = ViewerViewModel(
            engine,
            DocumentSources {
                document.asSource(NAME)
            },
            ReadOnlyFiles, history, BitmapPageImageFactory, ViewerSettings(BUDGET_BYTES)
        )
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.runOnIdle { viewModel.show(URI) }
        waitUntilShown(1)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun description(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun waitUntilShown(page: Int) = composeRule.waitUntilAtLeastOneExists(hasContentDescription(description(page)), TIMEOUT_MS)

    private fun position(): String = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun bounds(page: Int): Rect {
        val node = composeRule.onNodeWithContentDescription(description(page)).fetchSemanticsNode()
        return Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    }

    /** Shows the bars, which moving the document hid. */
    private fun showBars() {
        if (composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isEmpty()) {
            canvas.performTouchInput { click(center) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        }
        composeRule.waitForIdle()
    }

    private fun menu(item: Int) {
        showBars()
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(item)).performClick()
    }

    private fun goTo(page: Int) {
        menu(R.string.viewer_go_to_page_menu)
        composeRule.onNodeWithText(context.getString(R.string.viewer_go_to_page_number)).performTextInput(page.toString())
        composeRule.onNodeWithText(context.getString(R.string.viewer_go)).performClick()
        waitUntilShown(page)
    }

    private fun closeAndOpenAgain(page: Int) {
        composeRule.runOnIdle { viewModel.close(URI) }
        composeRule.waitUntilDoesNotExist(hasTestTag(DOCUMENT_CANVAS_TAG), TIMEOUT_MS)
        composeRule.runOnIdle { viewModel.show(URI) }
        waitUntilShown(page)
        composeRule.waitForIdle()
    }

    @Test
    fun itOpensAtTheSameSpotAndZoom() {
        goTo(PAGE)
        canvas.performTouchInput { swipeUp(startY = centerY, endY = centerY - height / 10, durationMillis = SLOW_MS) }
        canvas.performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        val position = position()
        val page = position.substringAfter("Page ").substringBefore(" ").toInt()
        val before = bounds(page)

        closeAndOpenAgain(page)
        assertThat(position()).isEqualTo(position)
        val after = bounds(page)
        assertThat(after.left).isWithin(1f).of(before.left)
        assertThat(after.top).isWithin(1f).of(before.top)
        assertThat(after.width).isWithin(1f).of(before.width)
    }

    @Test
    fun itOpensInTheSameLayout() {
        menu(R.string.viewer_page_layout_menu)
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_LAYOUT_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithText(context.getString(R.string.viewer_layout_paged)).performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(PAGE_LAYOUT_SHEET_TAG), TIMEOUT_MS)
        goTo(PAGE)
        // Measured with the bars shown, as they are when a document opens: this test's activity is not edge to edge, so
        // on Android 9 the canvas is taller without them, and a page centered in it sits elsewhere.
        showBars()
        val before = bounds(PAGE)

        closeAndOpenAgain(PAGE)
        assertThat(bounds(PAGE)).isEqualTo(before)
        // Page by page: no other page is on screen.
        assertThat(composeRule.onAllNodes(hasContentDescription(description(PAGE + 1))).fetchSemanticsNodes()).isEmpty()
        assertThat(checkNotNull(history.places[URI.toString()]).layout).isEqualTo("paged cover-alone")
    }

    private class PlacesOnly : DocumentHistory {
        val places = ConcurrentHashMap<String, DocumentPlace>()

        override val thumbnailSize: Int = 168

        override suspend fun record(uri: String, displayName: String): Boolean = true

        override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) = Unit

        override suspend fun place(uri: String): DocumentPlace? = places[uri]

        override fun keepPlace(uri: String, place: DocumentPlace) {
            places[uri] = place
        }
    }

    private companion object {
        val URI: Uri = Uri.parse("content://eu.gn33.papricot.test/document/places")
        const val NAME = "places.pdf"
        const val PAGES = 200
        const val PAGE = 120
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val SLOW_MS = 1_000L
    }
}
