// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.IntRect
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class PageGeometryTest {
    private val geometry =
        PageGeometry(
            clipLeft = 0,
            clipTop = 0,
            clipWidth = 1000,
            clipHeight = 1400,
            contentLeft = 40,
            contentTop = 20,
            pageWidth = 1000,
            pageHeight = 1400,
            pointScale = 1.5f,
            viewZoom = 1.5f,
        )

    @Test
    fun anAreaIsRoundedToTheNearestPixels() {
        // 10.3 * 1.5 = 15.45, 20.5 * 1.5 = 30.75, 100.3 * 1.5 = 150.45, 50.5 * 1.5 = 75.75
        assertThat(geometry.areaOf(Rect(10.3f, 20.5f, 100.3f, 50.5f))).isEqualTo(IntRect(55, 51, 190, 96))
    }

    @Test
    fun aCoverTakesEveryPixelAnImageReaches() {
        assertThat(geometry.coverOf(Rect(10.3f, 20.5f, 100.3f, 50.5f))).isEqualTo(IntRect(55, 50, 191, 96))
    }

    @Test
    fun aCoverOnWholePixelsTakesNoMore() {
        // A rounding error in points must not add a pixel the image does not reach.
        assertThat(geometry.coverOf(Rect(10.000001f, 20f, 99.99999f, 50f))).isEqualTo(IntRect(55, 50, 190, 95))
    }

    @Test
    fun aPageTheLayoutLostIsNowhere() {
        val frame = LayoutFrame(readingWidth = 1000, margin = 20, gap = 10)
        val layout = DocumentLayout.arrange(listOf(PageSize(600f, 800f)), LayoutMode(), frame)
        val viewport = Viewport(width = 1040, height = 1400)
        assertThat(PageGeometry.of(layout, Camera(1f, 0.0, 0.0), viewport, page = 0).pageWidth).isEqualTo(1000)
        assertThat(PageGeometry.of(layout, Camera(1f, 0.0, 0.0), viewport, page = 1)).isEqualTo(PageGeometry.NONE)
    }

    @Test
    fun aCoverStaysWithinTheChild() {
        assertThat(geometry.coverOf(Rect(-100f, -100f, 2000f, 2000f))).isEqualTo(IntRect(0, 0, 1000, 1400))
        assertThat(geometry.coverOf(Rect(-100f, -100f, -50f, -50f)).isEmpty).isTrue()
    }
}
