// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

/** The layout modes of ADR 0015: rows of one or two pages, continuous or paged, left to right or right to left. */
class LayoutModesTest {
    private val a4 = PageSize(595f, 842f)
    private val landscape = PageSize(842f, 595f)

    // A tablet in landscape: 2000 pixels of reading width, 40 of margin, 30 between pages, 1400 between the bars.
    private val frame = LayoutFrame(readingWidth = 2000, margin = 40, gap = 30, fitHeight = 1400, slotWidth = 2080)

    private fun layout(mode: LayoutMode, pages: Int = 5, sizes: List<PageSize> = List(pages) { a4 }) =
        DocumentLayout.arrange(sizes, mode, frame)

    @Test
    fun twoPagesShareARowWithTheCoverAlone() {
        // An odd reading width, which a spread of two equal pages cannot split evenly.
        val layout = DocumentLayout.arrange(List(5) { a4 }, LayoutMode(twoPages = true, coverAlone = true), frame.copy(readingWidth = 2001))
        assertThat(layout.rowCount).isEqualTo(3)
        assertThat(layout.pagesOf(0)).isEqualTo(0..0)
        assertThat(layout.pagesOf(1)).isEqualTo(1..2)
        assertThat(layout.pagesOf(2)).isEqualTo(3..4)
        // The two pages and the gap fill the reading width, but for a pixel of centering; page 1 is on the left.
        assertThat(layout.width(1) + 30 + layout.width(2)).isIn(1999..2000)
        assertThat(layout.left(1)).isIn(40L..41L)
        assertThat(layout.left(2)).isEqualTo(layout.left(1) + layout.width(1) + 30)
        // Pages of the same shape are exactly the same size, side by side.
        assertThat(layout.width(1)).isEqualTo(layout.width(2))
        assertThat(layout.height(1)).isEqualTo(layout.height(2))
        assertThat(layout.top(1)).isEqualTo(layout.top(2))
        // The cover alone is as wide as one page of a spread, centered.
        assertThat(layout.width(0)).isEqualTo(layout.width(1))
        assertThat(layout.left(0) + layout.width(0) / 2).isWithin(1L).of(40L + 1000)
    }

    @Test
    fun withoutTheCoverAloneTheFirstTwoPagesShareARowAndAnOddLastPageIsAlone() {
        val layout = layout(LayoutMode(twoPages = true, coverAlone = false))
        assertThat((0 until layout.rowCount).map { layout.pagesOf(it) }).containsExactly(0..1, 2..3, 4..4).inOrder()
    }

    @Test
    fun rightToLeftPutsTheFirstPageOfASpreadOnTheRight() {
        val layout = layout(LayoutMode(twoPages = true, coverAlone = false, rightToLeft = true))
        assertThat(layout.left(0)).isGreaterThan(layout.left(1))
        assertThat(layout.left(1)).isEqualTo(40L)
    }

    @Test
    fun pagesOfASpreadGetTheSameHeightWhateverTheirShape() {
        val layout = layout(LayoutMode(twoPages = true, coverAlone = false), sizes = listOf(a4, landscape))
        assertThat(layout.height(0)).isWithin(1).of(layout.height(1))
        assertThat(layout.width(1)).isGreaterThan(layout.width(0))
        assertThat(layout.width(0) + 30 + layout.width(1)).isIn(1999..2000)
    }

    @Test
    fun fitPageMakesEveryPageFitBetweenTheBars() {
        val layout = layout(LayoutMode(fit = ZoomFit.Page))
        for (page in 0 until layout.pageCount) {
            assertThat(layout.height(page)).isAtMost(1400)
            assertThat(layout.width(page)).isLessThan(2000)
        }
        // Centered in the reading width.
        assertThat(layout.left(0) + layout.width(0) / 2).isWithin(1L).of(40L + 1000)
    }

    @Test
    fun pagedFlowPutsOneRowPerScreenSideBySide() {
        val layout = layout(LayoutMode(flow = Flow.Paged, fit = ZoomFit.Page))
        assertThat(layout.axis).isEqualTo(DocumentLayout.Axis.Horizontal)
        assertThat(layout.width).isEqualTo(5 * 2080L)
        for (row in 0 until layout.rowCount) {
            assertThat(layout.slotStart(row)).isEqualTo(row * 2080L)
            assertThat(layout.slotLength(row)).isEqualTo(2080L)
            val page = layout.pagesOf(row).first
            // Centered in its screen, across and between the bars.
            assertThat(layout.left(page) + layout.width(page) / 2).isWithin(1L).of(row * 2080L + 1040)
            assertThat(layout.top(page) + layout.height(page) / 2).isWithin(1L).of(40L + 700)
        }
        assertThat(layout.pagesIn(2080.0 * 2, 0.0, 2080.0 * 3, 2000.0)).containsExactly(2)
        assertThat(layout.rowAt(2080.0 * 3 + 5)).isEqualTo(3)
    }

    @Test
    fun pagedFlowRightToLeftStartsAtTheRightEnd() {
        val layout = layout(LayoutMode(flow = Flow.Paged, rightToLeft = true, fit = ZoomFit.Page))
        assertThat(layout.slotStart(0)).isEqualTo(4 * 2080L)
        assertThat(layout.slotStart(4)).isEqualTo(0L)
        assertThat(layout.rowAt(10.0)).isEqualTo(4)
        assertThat(layout.pagesIn(0.0, 0.0, 2080.0, 2000.0)).containsExactly(4)
        // Pages come in document order, also across several rows and within spreads.
        val spreads = layout(LayoutMode(flow = Flow.Paged, twoPages = true, coverAlone = false, rightToLeft = true, fit = ZoomFit.Page))
        assertThat(spreads.pagesIn(0.0, 0.0, spreads.width.toDouble(), 2000.0)).containsExactly(0, 1, 2, 3, 4).inOrder()
    }

    @Test
    fun anAnchorKeepsThePageAcrossModes() {
        val viewport = Viewport(width = 2080, height = 1600, topPadding = 160, bottomPadding = 40)
        val continuous = layout(LayoutMode(), pages = 40)
        val reading = CameraAnchor(page = 17, offset = 0.3).camera(continuous, viewport)
        val anchor = reading.anchor(continuous, viewport)
        assertThat(anchor.page).isEqualTo(17)

        for (mode in listOf(
            LayoutMode(twoPages = true),
            LayoutMode(flow = Flow.Paged, fit = ZoomFit.Page),
            LayoutMode(flow = Flow.Paged, twoPages = true, rightToLeft = true, fit = ZoomFit.Page),
        )) {
            val other = layout(mode, pages = 40)
            val camera = anchor.copy(offset = 0.0).camera(other, viewport)
            val shown = camera.anchor(other, viewport)
            assertThat(other.pagesOf(other.rowOf(17))).contains(shown.page)
        }
    }

    @Test
    fun pagedAnchorsRoundTrip() {
        val viewport = Viewport(width = 2080, height = 1600, topPadding = 160, bottomPadding = 40)
        for (rightToLeft in listOf(false, true)) {
            val paged = layout(LayoutMode(flow = Flow.Paged, rightToLeft = rightToLeft, fit = ZoomFit.Page), pages = 9)
            for (page in 0 until 9) {
                val camera = CameraAnchor(page, 0.0).camera(paged, viewport)
                assertThat(camera.anchor(paged, viewport).page).isEqualTo(page)
                // The page fills the screen: its slot starts at the left edge.
                assertThat(camera.scrollX).isEqualTo(paged.slotStart(paged.rowOf(page)).toDouble())
            }
        }
    }

    @Test
    fun twoPagesAreTheDefaultOnlyOnATabletInLandscape() {
        val density = Density(1f)
        // Tablet in landscape and portrait, phone in landscape and portrait (sizes in dp at density 1).
        assertThat(density.defaultLayoutMode(IntSize(1280, 800)).twoPages).isTrue()
        assertThat(density.defaultLayoutMode(IntSize(800, 1280)).twoPages).isFalse()
        assertThat(density.defaultLayoutMode(IntSize(915, 412)).twoPages).isFalse()
        assertThat(density.defaultLayoutMode(IntSize(412, 915)).twoPages).isFalse()
        assertThat(density.defaultLayoutMode(IntSize(1280, 800))).isEqualTo(LayoutMode(twoPages = true))
    }
}
