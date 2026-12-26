// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class DocumentCanvasStateTest {
    // Like a phone: 1080 wide, pages 1000 by 1415 with 40 margins and 30 between pages, under 300 pixels of top bars
    // and above a 60 pixel navigation bar.
    private val layout = DocumentLayout(List(1000) { PageSize(595f, 842f) }, pageWidth = 1000, margin = 40, gap = 30)
    private val viewport = Viewport(width = 1080, height = 2000, topPadding = 300, bottomPadding = 60)

    private fun state(anchor: CameraAnchor = CameraAnchor.START) = DocumentCanvasState(anchor).also { it.setLayout(layout, viewport) }

    /** Where [page]'s top edge is on screen. */
    private fun DocumentCanvasState.screenTopOf(
        page: Int
    ): Double = camera.screenY(this@DocumentCanvasStateTest.layout.top(page).toDouble())

    @Test
    fun goingToAPageShowsItsTopBelowTheBarsWithHalfAGapAbove() {
        val state = state()
        state.goTo(899)
        // The page before ends half a gap under the bars, where its shadow stays hidden.
        assertThat(state.screenTopOf(899)).isEqualTo(300.0 + 15)
        assertThat(state.camera.screenY(layout.bottom(898).toDouble())).isEqualTo(300.0 - 15)
        assertThat(state.currentPage).isEqualTo(899)
        assertThat(state.anchor().page).isEqualTo(898)
    }

    @Test
    fun theViewStaysOnItsPageAsPagesBeforeItGo() {
        val state = state()
        state.goTo(500)
        state.scrollBy(0f, 321f)
        val top = state.screenTopOf(500)
        state.follow(List(990) { PageSize(595f, 842f) }, { page -> (page - 10).takeIf { it >= 0 } }, { it })
        assertThat(state.currentPage).isEqualTo(490)
        assertThat(state.screenTopOf(490)).isWithin(0.01).of(top)
    }

    @Test
    fun aPageThatMovesAloneIsShownWhereItWent() {
        val state = state()
        state.goTo(500)
        state.follow(
            List(1000) { PageSize(595f, 842f) },
            { page -> if (page == 500) 2 else if (page in 2..499) page + 1 else page },
            { it }
        )
        assertThat(state.currentPage).isEqualTo(2)
    }

    @Test
    fun whereThePageIsGoneTheNearestOneIsShownFromItsTop() {
        val state = state()
        state.goTo(999)
        state.follow(List(999) { PageSize(595f, 842f) }, { page -> page.takeIf { it < 999 } }, { 998 })
        assertThat(state.currentPage).isEqualTo(998)
    }

    @Test
    fun goingToTheFirstPageIsTheStartOfTheDocument() {
        val state = state()
        state.scrollBy(0f, 50_000f)
        state.goTo(0)
        assertThat(state.camera.scrollY).isEqualTo(viewport.minScrollY)
    }

    @Test
    fun goingToTheLastPageStopsAtTheEnd() {
        val state = state()
        state.goTo(999)
        val end = state.camera
        state.scrollBy(0f, 1e9f)
        assertThat(state.camera).isEqualTo(end)
        assertThat(state.currentPage).isEqualTo(999)
    }

    @Test
    fun goingToAPageKeepsTheZoomAndTheHorizontalPosition() {
        val state = state()
        state.zoomBy(2f, Offset(800f, 1000f))
        val before = state.camera
        state.goTo(500)
        assertThat(state.camera.zoom).isEqualTo(before.zoom)
        assertThat(state.camera.scrollX).isEqualTo(before.scrollX)
        assertThat(state.screenTopOf(500)).isEqualTo(300.0 + 15 * 2)
    }

    @Test
    fun goingToAPageBeforeTheLayoutOpensThere() {
        val state = DocumentCanvasState(CameraAnchor.START)
        state.goTo(42)
        state.setLayout(layout, viewport)
        assertThat(state.currentPage).isEqualTo(42)
    }

    @Test
    fun pageDownScrollsTheSpaceBetweenTheBarsLessALittle() {
        val state = state()
        state.goTo(10)
        val before = state.camera.scrollY
        state.scrollByScreen(forward = true)
        // 2000 - 300 - 60 pixels between the bars, 90% of it.
        assertThat(state.camera.scrollY - before).isWithin(0.01).of(1476.0)
        state.scrollByScreen(forward = false)
        assertThat(state.camera.scrollY).isWithin(0.01).of(before)
    }

    @Test
    fun homeAndEndGoToTheStartAndTheEnd() {
        val state = state()
        state.goTo(500)
        state.scrollToEnd(end = true)
        assertThat(state.progress).isEqualTo(1f)
        assertThat(state.currentPage).isEqualTo(999)
        state.scrollToEnd(end = false)
        assertThat(state.progress).isEqualTo(0f)
        assertThat(state.camera.scrollY).isEqualTo(viewport.minScrollY)
    }

    @Test
    fun progressGoesFromTheFirstPageToTheLast() {
        val state = state()
        assertThat(state.canScroll).isTrue()
        assertThat(state.pageAtProgress(0f)).isEqualTo(0)
        assertThat(state.pageAtProgress(1f)).isEqualTo(999)
        assertThat(state.pageAtProgress(0.5f)).isIn(498..501)
        // The thumb's place for the page on screen points back at that page.
        state.goTo(700)
        assertThat(state.pageAtProgress(state.progress)).isEqualTo(state.currentPage)
    }

    /** Every layout a reader can choose, with pages so wide that several rows are on screen, and with tall ones. */
    @Test
    fun turningPageByPageReachesBothEndsInEveryLayout() {
        val frame = LayoutFrame(readingWidth = 1000, margin = 40, gap = 30, fitHeight = 1560, slotWidth = 1080)
        for (size in listOf(PageSize(595f, 842f), PageSize(1280f, 720f), PageSize(2000f, 300f))) {
            for (bits in 0 until 16) {
                val mode = LayoutMode(
                    flow = if (bits and 1 == 0) Flow.Continuous else Flow.Paged,
                    twoPages = bits and 2 != 0,
                    rightToLeft = bits and 4 != 0,
                    fit = if (bits and 8 == 0) ZoomFit.Width else ZoomFit.Page,
                )
                val layout = DocumentLayout.arrange(List(60) { size }, mode, frame)
                val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(layout, viewport) }
                assertWithMessage("scrolls in $mode, $size").that(state.canScroll).isTrue()
                val places = mutableListOf(state.currentPage)
                fun turn(step: Int): Boolean {
                    val before = state.currentPage
                    val next = state.pageToTurnTo((before + step).coerceIn(0, 59))
                    if (next == before) return false
                    state.goTo(next)
                    assertWithMessage(
                        "turn by $step from $before in $mode, $size"
                    ).that((state.currentPage - before) * step).isGreaterThan(0)
                    places += state.currentPage
                    return places.size < 200
                }
                while (turn(1)) continue
                assertWithMessage("the end of $mode, $size").that(state.progress).isWithin(0.001f).of(1f)
                while (turn(-1)) continue
                assertWithMessage("the start of $mode, $size").that(state.progress).isWithin(0.001f).of(0f)
                assertThat(places.size).isLessThan(200)
            }
        }
    }

    /** Slides on a phone: three on the screen, so the middle of it is on another page than the top. */
    private val slides = DocumentLayout(List(20) { PageSize(1280f, 720f) }, pageWidth = 1000, margin = 40, gap = 30)

    @Test
    fun theReaderIsOnThePageTheyWentToUntilTheyMove() {
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(slides, viewport) }
        // Also near the end, where the document stops before the page is at the top.
        for (page in listOf(5, 4, 18, 19, 0)) {
            state.goTo(page)
            assertThat(state.currentPage).isEqualTo(page)
        }
        state.goTo(5)
        // The thumb, touched and let go without a drag, stays on the page.
        assertThat(state.pageAtProgress(state.progress)).isEqualTo(5)
        state.scrollBy(0f, 1f)
        assertThat(state.currentPage).isEqualTo(6)

        state.goTo(18)
        state.scrollToEnd(end = true)
        assertThat(state.currentPage).isEqualTo(19)
    }

    @Test
    fun thePageTheReaderWentToStaysTheirsInANewLayout() {
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(slides, viewport) }
        state.goTo(5)
        // The panel opens beside the document.
        state.setLayout(
            DocumentLayout(List(20) { PageSize(1280f, 720f) }, pageWidth = 600, margin = 40, gap = 30),
            viewport.copy(width = 680)
        )
        assertThat(state.currentPage).isEqualTo(5)
    }

    @Test
    fun thePageTheReaderWentToSurvivesRecreation() {
        for (moved in listOf(false, true)) {
            val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(slides, viewport) }
            state.goTo(5)
            if (moved) state.scrollBy(0f, 1f)
            val saved = checkNotNull(with(DocumentCanvasState.Saver) { SaverScope { true }.save(state) })
            val restored = checkNotNull(DocumentCanvasState.Saver.restore(saved)).also { it.setLayout(slides, viewport) }
            assertThat(restored.currentPage).isEqualTo(if (moved) 6 else 5)
        }
    }

    @Test
    fun aDocumentThatFitsOnTheScreenDoesNotScroll() {
        val short = DocumentLayout(List(1) { PageSize(595f, 842f) }, pageWidth = 1000, margin = 40, gap = 30)
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(short, viewport) }
        assertThat(state.canScroll).isFalse()
        assertThat(state.progress).isEqualTo(0f)
    }

    @Test
    fun goingToAPointShowsItWhereTheTopOfAPageWouldBe() {
        val state = state()
        state.goTo(500, PageView.At(Point(50f, 400f)))
        val pointScale = layout.fitZoom(500)
        assertThat(state.camera.screenY(layout.top(500) + 400.0 * pointScale)).isWithin(0.1).of(300.0 + 15)
        assertThat(state.currentPage).isEqualTo(500)
        assertThat(state.readingPlace).isEqualTo(PagePoint(500, 400f))
        assertThat(state.isWhereReaderWent).isTrue()

        // Moving on, the place is the one below the bars: a little above where the point was, it is not reached yet.
        state.scrollBy(0f, -100f)
        assertThat(state.isWhereReaderWent).isFalse()
        assertThat(state.readingPlace.page).isEqualTo(500)
        assertThat(state.readingPlace.y).isLessThan(400f)
        state.scrollBy(0f, 100f)
        assertThat(state.readingPlace.y).isAtLeast(400f)
        assertThat(state.readingPlace.y).isLessThan(420f)
    }

    @Test
    fun goingToAPointOutOfViewAcrossThePageMovesThere() {
        val state = state()
        state.zoomBy(3f, Offset(0f, 1000f))
        assertThat(state.camera.scrollX).isEqualTo(0.0)
        val column = Point(320f, 100f)
        state.goTo(10, PageView.At(column))
        assertThat(
            state.camera.screenX(layout.left(10) + column.x.toDouble() * layout.fitZoom(10))
        ).isWithin(0.1).of(layout.margin.toDouble())

        // In view already, the view stays where it is across the page.
        val before = state.camera.scrollX
        state.goTo(11, PageView.At(Point(400f, 100f)))
        assertThat(state.camera.scrollX).isEqualTo(before)
    }

    @Test
    fun goingToAPointInPagedFlowShowsItsPage() {
        val mode = LayoutMode(flow = Flow.Paged, fit = ZoomFit.Width)
        val sizes = List(20) { PageSize(595f, 1_684f) }
        val paged = DocumentLayout.arrange(sizes, mode, LayoutFrame(1000, 40, 30, fitHeight = 1560, slotWidth = 1080))
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(paged, viewport) }
        state.goTo(7, PageView.At(Point(0f, 600f)))
        assertThat(state.currentPage).isEqualTo(7)
        assertThat(state.camera.scrollX).isEqualTo(paged.slotStart(7).toDouble())
        assertThat(state.camera.screenY(paged.top(7) + 600.0 * paged.fitZoom(7))).isWithin(0.1).of(300.0 + 15)
    }

    @Test
    fun goingToAnAreaShowsItAQuarterDownWhatTheReaderSees() {
        val state = DocumentCanvasState(CameraAnchor.START)
        // A keyboard covers much of the screen: the reader sees it from 300 to 1100.
        state.setLayout(layout, viewport.copy(bottomCover = 840))
        val match = Rect(100f, 400f, 150f, 412f)
        assertThat(state.showsWhole(500, match)).isFalse()
        state.goTo(500, PageView.Around(match))
        assertThat(state.camera.screenY(layout.top(500) + 400.0 * layout.fitZoom(500))).isWithin(0.1).of(300.0 + 200)
        assertThat(state.showsWhole(500, match)).isTrue()
        assertThat(state.currentPage).isEqualTo(500)
        assertThat(state.readingPlace).isEqualTo(PagePoint(500, 400f))
        // It is under the keyboard once the document is scrolled down by as much.
        state.scrollBy(0f, -620f)
        assertThat(state.showsWhole(500, match)).isFalse()
    }

    @Test
    fun theEndOfTheDocumentComesOutFromUnderWhatCoversIt() {
        val covered = viewport.copy(bottomCover = 840)
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(layout, covered) }
        val lastLine = Rect(100f, 800f, 150f, 812f)
        state.goTo(999, PageView.Around(lastLine))
        assertThat(state.showsWhole(999, lastLine)).isTrue()
        // Without it, the document ends where it did.
        state.setLayout(layout, viewport)
        val end = state().also { it.scrollToEnd(end = true) }
        assertThat(state.camera).isEqualTo(end.camera)
    }

    @Test
    fun goingToAnAreaOutOfViewAcrossThePagePutsItInTheMiddle() {
        val state = state()
        state.zoomBy(3f, Offset(0f, 1000f))
        val match = Rect(320f, 400f, 340f, 412f)
        state.goTo(10, PageView.Around(match))
        val middle = state.camera.screenX(layout.left(10) + 330.0 * layout.fitZoom(10))
        assertThat(middle).isWithin(0.1).of(540.0)
        // In view already, the view stays where it is across the page.
        val before = state.camera.scrollX
        state.goTo(11, PageView.Around(Rect(330f, 100f, 350f, 112f)))
        assertThat(state.camera.scrollX).isEqualTo(before)
    }

    @Test
    fun goingToAnAreaInPagedFlowShowsOnlyItsPage() {
        val mode = LayoutMode(flow = Flow.Paged, fit = ZoomFit.Width)
        val paged = DocumentLayout.arrange(List(20) { PageSize(595f, 842f) }, mode, LayoutFrame(1000, 40, 30, 1560, slotWidth = 1080))
        val state = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(paged, viewport) }
        state.zoomBy(3f, Offset(0f, 1000f))
        val atRightEdge = Rect(570f, 100f, 590f, 112f)
        state.goTo(7, PageView.Around(atRightEdge))
        assertThat(state.showsWhole(7, atRightEdge)).isTrue()
        assertThat(state.camera.scrollX).isWithin(0.1).of((paged.slotStart(7) + paged.slotLength(7)) * 3.0 - 1080)
    }

    @Test
    fun atTheStartTheReaderIsAtTheTopOfTheFirstPage() {
        assertThat(state().readingPlace).isEqualTo(PagePoint(0, 0f))
    }

    @Test
    fun thePointGoneToSurvivesRecreation() {
        val state = state()
        // Near the end, where the document stops before the point is at the top.
        state.goTo(999, PageView.At(Point(0f, 800f)))
        val saved = checkNotNull(with(DocumentCanvasState.Saver) { SaverScope { true }.save(state) })
        val restored = checkNotNull(DocumentCanvasState.Saver.restore(saved)).also { it.setLayout(layout, viewport) }
        assertThat(restored.readingPlace).isEqualTo(PagePoint(999, 800f))
    }
}
