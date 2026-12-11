// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

class DocumentLayoutTest {
    private val a4 = PageSize(595f, 842f)
    private val landscape = PageSize(842f, 595f)

    @Test
    fun stacksPagesAtTheSameWidthWithMarginAndGaps() {
        val layout = DocumentLayout(listOf(a4, landscape, a4), pageWidth = 1000, margin = 40, gap = 30)

        assertThat(layout.width).isEqualTo(1080L)
        assertThat(layout.left(1)).isEqualTo(40L)
        // 842 / 595 * 1000 rounds up to 1416; 595 / 842 * 1000 to 707.
        assertThat(layout.height(0)).isEqualTo(1416)
        assertThat(layout.height(1)).isEqualTo(707)
        assertThat(layout.top(0)).isEqualTo(40)
        assertThat(layout.top(1)).isEqualTo(40 + 1416 + 30)
        assertThat(layout.top(2)).isEqualTo(40 + 1416 + 30 + 707 + 30)
        assertThat(layout.height).isEqualTo(layout.bottom(2) + 40)
    }

    @Test
    fun fitZoomRendersEveryPageExactlyAsWideAsTheLayout() {
        // Widths whose zoom does not divide exactly; rounding up must never add a pixel column.
        for (width in listOf(595f, 612f, 841.89f, 1190.55f, 37.3f, 3000.7f)) {
            for (pixels in listOf(1, 333, 1000, 1001, 1080, 2560, 4096)) {
                val size = PageSize(width, width * 1.3f)
                assertThat(size.pixelWidth(DocumentLayout.fitZoom(size, pixels))).isEqualTo(pixels)
            }
        }
    }

    @Test
    fun pageHeightIsWhatTheEngineRendersAtTheFitZoom() {
        val size = PageSize(612f, 792f)
        val layout = DocumentLayout(listOf(size), pageWidth = 1080, margin = 0, gap = 0)
        assertThat(layout.height(0)).isEqualTo(size.pixelHeight(layout.fitZoom(0)))
    }

    @Test
    fun absurdlyTallPagesAreCutOff() {
        val layout = DocumentLayout(listOf(PageSize(1f, 1e9f), a4), pageWidth = 1000, margin = 0, gap = 0)
        assertThat(layout.height(0)).isEqualTo(1000 * DocumentLayout.MAX_ASPECT_RATIO)
        assertThat(layout.height(1)).isEqualTo(1416)
    }

    @Test
    fun findsThePagesInAnArea() {
        val layout = DocumentLayout(List(10) { a4 }, pageWidth = 1000, margin = 40, gap = 30)
        val slot = 1416 + 30

        assertThat(layout.pagesIn(0.0, 0.0, 1080.0, 40.0)).isEmpty()
        assertThat(layout.pagesIn(0.0, 0.0, 1080.0, 41.0)).containsExactly(0)
        assertThat(layout.pagesIn(0.0, 40.0 + 1416, 1080.0, 40.0 + slot)).isEmpty()
        assertThat(layout.pagesIn(0.0, 100.0, 1080.0, 100.0 + 2 * slot)).containsExactly(0, 1, 2).inOrder()
        assertThat(layout.pagesIn(0.0, 40.0 + 9 * slot, 1080.0, 1e9)).containsExactly(9)
        assertThat(layout.pagesIn(0.0, 500.0, 1080.0, 500.0)).isEmpty()
        // Only the margin beside the pages.
        assertThat(layout.pagesIn(0.0, 100.0, 40.0, 3000.0)).isEmpty()
    }

    @Test
    fun pageAtFindsTheSlotOfARow() {
        val layout = DocumentLayout(List(3) { a4 }, pageWidth = 1000, margin = 40, gap = 30)
        assertThat(layout.pageAt(500.0, 0.0)).isEqualTo(0)
        assertThat(layout.pageAt(500.0, 40.0 + 1416 + 10)).isEqualTo(0)
        assertThat(layout.pageAt(500.0, 40.0 + 1416 + 30)).isEqualTo(1)
        assertThat(layout.pageAt(500.0, 1e9)).isEqualTo(2)
    }

    @Test
    fun theMiddleOfTwoPagesBelongsToTheFirstWhateverTheScreensWidth() {
        for (rightToLeft in listOf(false, true)) {
            for (width in 1000..1003) {
                val mode = LayoutMode(twoPages = true, coverAlone = false, rightToLeft = rightToLeft)
                val layout = DocumentLayout.arrange(List(4) { a4 }, mode, LayoutFrame(width, margin = 40, gap = 30))
                val y = layout.top(2) + 10.0
                assertThat(layout.pageAt(layout.width / 2.0, y)).isEqualTo(2)
                assertThat(layout.pageAt(layout.left(3) + 1.0, y)).isEqualTo(3)
                assertThat(layout.pageAt(if (rightToLeft) 0.0 else 1e9, y)).isEqualTo(3)
            }
        }
    }
}
