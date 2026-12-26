// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.DocumentLayout
import eu.gn33.papricot.feature.viewer.canvas.Flow
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.RenderPlanner
import eu.gn33.papricot.feature.viewer.canvas.RenderView
import eu.gn33.papricot.feature.viewer.canvas.Viewport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Documents open where the reader left them (docs/adr/0018-remembered-place.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class RememberedPlaceTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeDocumentEngine()
    private val history = RecordingHistory()
    private val viewModel = ViewerViewModel(
        engine,
        DocumentSources { error("Requests open their documents themselves here") },
        ReadOnlyFiles,
        history,
        ImageFactory { pixels -> FakeImage(pixels.width, pixels.height) },
        ViewerRuntime(
            dispatcher,
            dispatcher,
            TraceSections.None,
            thumbnails = { byteArrayOf(1) },
            settings = ViewerSettings(64L * 1024 * 1024)
        ),
    )

    /** Where the reader moves the screen to. */
    private var screen by mutableStateOf(ReadingPlace.START)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        block()
        viewModel.closeDocument()
        advanceUntilIdle()
        engine.assertNoLeaks()
    }

    private class Request(override val uri: String?, private val document: FakeDocument) : DocumentRequest {
        override suspend fun open(): DocumentSource = document.asSource("Atlas.pdf")
    }

    private val shown: ShownDocument get() = (viewModel.state.value as ViewerUiState.Showing).document

    /** Opens the document and does what its screen does: takes the place it opens at, and draws the first view. */
    private fun TestScope.open(document: FakeDocument = ATLAS, uri: String? = URI) {
        viewModel.open(Request(uri, document))
        advanceUntilIdle()
        show()
    }

    private fun TestScope.show() {
        screen = shown.place
        shown.livePlace.follow { screen }
        val layout = DocumentLayout(shown.pageSizes, pageWidth = 595, margin = 0, gap = 0)
        val viewport = Viewport(595, 842)
        shown.renderer.update(RenderPlanner.plan(layout, RenderView(Camera().clamped(layout, viewport), viewport)))
        advanceUntilIdle()
    }

    private fun TestScope.moveTo(place: ReadingPlace) {
        screen = place
        Snapshot.sendApplyNotifications()
        runCurrent()
    }

    @Test
    fun aDocumentOpensWhereTheReaderLeftIt() = test {
        open()
        assertThat(shown.place).isEqualTo(ReadingPlace.START)
        moveTo(PLACE)
        // Opening another document closes this one.
        open(uri = "content://b")
        assertThat(shown.place).isEqualTo(ReadingPlace.START)

        open()
        assertThat(shown.place).isEqualTo(PLACE)
    }

    @Test
    fun thePlaceIsKeptOnceTheReaderStaysThere() = test {
        open()
        assertThat(history.kept).isEmpty()
        repeat(5) { page ->
            moveTo(ReadingPlace(CameraAnchor(page, 0.5)))
            advanceTimeBy(PlaceMemory.SETTLED_MS / 2)
        }
        // Still moving.
        assertThat(history.kept).isEmpty()

        moveTo(PLACE)
        advanceTimeBy(PlaceMemory.SETTLED_MS + 1)
        assertThat(history.kept).containsExactly(URI to PLACE.toStored())

        // The app leaves the screen and the document closes, with nothing new to tell.
        viewModel.onShownChange(false)
        viewModel.closeDocument()
        assertThat(history.kept).hasSize(1)
    }

    @Test
    fun leavingTheAppKeepsThePlaceAtOnce() = test {
        open()
        moveTo(PLACE)
        viewModel.onShownChange(false)
        assertThat(history.places[URI]).isEqualTo(PLACE.toStored())
    }

    @Test
    fun theScreenTheReaderLeftStillTellsThePlace() = test {
        open()
        val reader = { PLACE }
        shown.livePlace.follow(reader)
        // The screen goes before the document closes, as when it is recreated or left.
        shown.livePlace.unfollow(reader)
        assertThat(shown.place).isEqualTo(PLACE)
        viewModel.closeDocument()
        assertThat(history.places[URI]).isEqualTo(PLACE.toStored())
    }

    @Test
    fun aScreenThatGoesLeavesTheNewerOneAlone() = test {
        open()
        val older = { ReadingPlace.START }
        shown.livePlace.follow(older)
        shown.livePlace.follow { PLACE }
        shown.livePlace.unfollow(older)
        assertThat(shown.place).isEqualTo(PLACE)
    }

    @Test
    fun thePagesAroundThePlaceHaveTheirSizesAtOnce() = test {
        val pages = List(2500) { index -> FakePage(size = if (index >= 2000) WIDE else FakePage.A4, unloadable = index == 2301) }
        history.places[URI] = ReadingPlace(CameraAnchor(page = 2300, offset = 0.0)).toStored()
        viewModel.open(Request(URI, FakeDocument(pages)))
        advanceUntilIdle()

        // Before anything is drawn: exact around the place, the rest estimated.
        assertThat(shown.pageSizes).hasSize(2500)
        assertThat(shown.pageSizes.subList(2290, 2310).toSet()).containsExactly(WIDE)
        assertThat(shown.pageSizes.first()).isEqualTo(WIDE)
        assertThat(shown.renderer.damagedPages).containsExactly(2301)

        show()
        assertThat(shown.pageSizes.first()).isEqualTo(FakePage.A4)
        assertThat(shown.pageSizes).isEqualTo(pages.map { it.size })
    }

    @Test
    fun aPlaceOnAMovedPageIsKeptByItsNumberInTheFile() = test {
        open()
        moveTo(PLACE)
        val page = PLACE.anchor.page
        val _ = shown.file.edit(DocumentEdit.MovePages(listOf(PageIndex(page)), before = 0))
        // What the canvas does.
        moveTo(PLACE.copy(anchor = PLACE.anchor.copy(page = 0)))
        viewModel.closeDocument()
        assertThat(history.places[URI]).isEqualTo(PLACE.toStored())
    }

    @Test
    fun whatIsKnownOfPagesFollowsThem() = test {
        val pages = List(5) { FakePage(size = if (it == 4) WIDE else FakePage.A4, text = listOf(FakeTextRun("page $it", LINE))) }
        open(FakeDocument(pages))
        val texts = shown.contents.texts
        val moved = mutableListOf<Int?>()
        shown.followers += PagesFollower { moved += it.of(4) }

        val _ = shown.file.edit(DocumentEdit.MovePages(listOf(PageIndex(4)), before = 0))
        assertThat(shown.pageSizes).isEqualTo(listOf(WIDE) + List(4) { FakePage.A4 })
        assertThat(shown.contents.texts).isNotSameInstanceAs(texts)
        assertThat(moved).containsExactly(0)

        val _ = shown.file.edit(DocumentEdit.RotatePages(listOf(PageIndex(0)), quarterTurns = 1))
        assertThat(shown.pageSizes.first()).isEqualTo(PageSize(WIDE.height, WIDE.width))
        val _ = shown.file.edit(DocumentEdit.InsertBlankPage(before = 1, PageSize(200f, 300f)))
        advanceUntilIdle()
        assertThat(shown.pageCount).isEqualTo(6)
        assertThat(shown.pageSizes[1]).isEqualTo(PageSize(200f, 300f))

        val _ = shown.file.edit(DocumentEdit.DeletePages(listOf(PageIndex(0), PageIndex(1))))
        advanceUntilIdle()
        assertThat(shown.pageSizes).isEqualTo(List(4) { FakePage.A4 })
        assertThat(shown.pageLabels.pageCount).isEqualTo(4)
        repeat(4) { val _ = shown.file.undo() }
        advanceUntilIdle()
        assertThat(shown.pageSizes).isEqualTo(pages.map { it.size })
    }

    @Test
    fun aDocumentThatLostPagesOpensAtItsLastPage() = test {
        history.places[URI] = PLACE.toStored()
        open(FakeDocument(List(3) { FakePage() }))
        assertThat(shown.place.anchor).isEqualTo(CameraAnchor(page = 2, offset = 0.0))
        assertThat(shown.place.layout).isEqualTo(PLACE.layout)
    }

    @Test
    fun aDocumentThatNeedsAPasswordOpensWhereTheReaderLeftItToo() = test {
        history.places[URI] = PLACE.toStored()
        viewModel.open(Request(URI, FakeDocument(List(100) { FakePage() }, password = "leaf")))
        advanceUntilIdle()
        viewModel.submitPassword("wrong")
        advanceUntilIdle()
        viewModel.submitPassword("leaf")
        advanceUntilIdle()
        assertThat(shown.place).isEqualTo(PLACE)
    }

    @Test
    fun tryingAgainAfterTheEngineStoppedReturnsToThePlace() = test {
        // Not on the history, so only the viewer itself can know the place.
        open(uri = null)
        moveTo(PLACE)
        val gate = CompletableDeferred<Unit>()
        engine.beforeRender = { gate.await() }
        // The reader zooms in, which needs a render the engine never finishes.
        val layout = DocumentLayout(shown.pageSizes, pageWidth = 1190, margin = 0, gap = 0)
        val viewport = Viewport(1190, 1684)
        shown.renderer.update(RenderPlanner.plan(layout, RenderView(Camera().clamped(layout, viewport), viewport)))
        runCurrent()
        engine.simulateEngineDeath()
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.state.value).isEqualTo(ViewerUiState.Failed(ViewerUiState.Failed.Reason.EngineStopped))

        engine.beforeRender = {}
        viewModel.retry()
        advanceUntilIdle()
        assertThat(shown.place).isEqualTo(PLACE)
        assertThat(history.kept).isEmpty()
    }

    private companion object {
        val LINE = Rect(20f, 20f, 200f, 32f)
        const val URI = "content://a"
        val ATLAS = FakeDocument(List(100) { FakePage() })
        val WIDE = PageSize(842f, 595f)
        val PLACE = ReadingPlace(CameraAnchor(page = 41, offset = 0.25, centerX = 0.4, topY = 0.1, zoom = 2.5f), LayoutMode(Flow.Paged))
    }
}
