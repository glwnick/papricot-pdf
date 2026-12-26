// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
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
 * The reader stays on the page they are reading as pages move, and each page looks as itself wherever it goes
 * (docs/adr/0065-following-pages.md): every page here has a color of its own.
 */
@RunWith(AndroidJUnit4::class)
class FollowingPagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel
    private var isShown by mutableStateOf(true)

    private val document get() = (viewModel.state.value as ViewerUiState.Showing).document
    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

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
        val pages = COLORS.map { FakePage(paperColor = it) }
        composeRule.runOnIdle { viewModel.open { FakeDocument(pages).asSource("colors.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                if (isShown) ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
        assertOn(page = 0, COLORS[0])
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun edit(edit: DocumentEdit) = onMain { val _ = document.file.edit(edit) }

    private fun undo() = onMain { val _ = document.file.undo() }

    private fun redo() = onMain { val _ = document.file.redo() }

    private fun onMain(block: suspend () -> Unit) = runBlocking(Dispatchers.Main) { block() }

    private fun shownPage() = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /** Waits until the reader is on [page] and the middle of the screen has the page's own [color]. */
    private fun assertOn(page: Int, color: Int) {
        val expected = context.getString(R.string.viewer_page_of, page + 1, document.pageCount)
        try {
            composeRule.waitUntil(TIMEOUT_MS) { shownPage() == expected && composeRule.runOnUiThread { document.renderer.isViewComplete } }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("On ${shownPage()}, not on $expected", e)
        }
        composeRule.waitForIdle()
        val pixels = canvas.captureToImage().toPixelMap()
        val shown = pixels[pixels.width / 2, pixels.height / 2].toArgb()
        val apart = listOf(16, 8, 0).maxOf { abs((shown shr it and 0xFF) - (color shr it and 0xFF)) }
        assertWithMessage("${Integer.toHexString(shown)} on page $expected, not ${Integer.toHexString(color)}").that(apart).isAtMost(2)
    }

    @Test
    fun theReaderStaysOnTheirPageThroughEditsPageChangesUndoAndRedo() {
        edit(DocumentEdit.AddAnnotation(PageIndex(0), AnnotationsDocument.NOTE.content))
        edit(DocumentEdit.MovePages(listOf(PageIndex(0)), before = 3))
        assertOn(page = 2, COLORS[0])
        edit(DocumentEdit.InsertBlankPage(before = 0, PageSize(595f, 842f)))
        assertOn(page = 3, COLORS[0])
        edit(DocumentEdit.RotatePages(listOf(PageIndex(3)), quarterTurns = 1))
        assertThat(document.pageSizes[3]).isEqualTo(PageSize(842f, 595f))
        composeRule.waitForIdle()

        repeat(3) { undo() }
        assertOn(page = 0, COLORS[0])
        redo()
        assertOn(page = 2, COLORS[0])
        undo()
        undo()
        assertThat(document.changes.editState.canUndo).isFalse()
        assertOn(page = 0, COLORS[0])
    }

    @Test
    fun theNextPageShowsWhereTheReadersPageIsDeleted() {
        edit(DocumentEdit.DeletePages(listOf(PageIndex(0), PageIndex(1))))
        assertOn(page = 0, COLORS[2])
        undo()
        assertOn(page = 2, COLORS[2])
    }

    @Test
    fun pagesThatMoveWhileNoScreenShowsThemAreFollowedToo() {
        composeRule.runOnIdle { isShown = false }
        composeRule.waitForIdle()
        edit(DocumentEdit.MovePages(listOf(PageIndex(0)), before = COLORS.size))
        composeRule.runOnIdle { isShown = true }
        // The end of the document may stop the view before it: the page is on screen, if not at its top.
        composeRule.waitUntil(TIMEOUT_MS) { document.place.anchor.page >= COLORS.size - 2 }
        assertThat(document.pageCount).isEqualTo(COLORS.size)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
        val COLORS = listOf(
            0xFFE57373,
            0xFF81C784,
            0xFF64B5F6,
            0xFFFFD54F,
            0xFFBA68C8,
            0xFF4DB6AC,
            0xFFA1887F,
            0xFF90A4AE
        ).map { it.toInt() }
    }
}
