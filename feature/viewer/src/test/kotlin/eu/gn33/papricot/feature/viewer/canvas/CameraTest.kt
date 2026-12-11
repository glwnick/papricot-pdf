// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

class CameraTest {
    private val a4 = PageSize(595f, 842f)

    // Like a phone: 1080 wide, pages 1000 wide with 40 margins.
    private val layout = DocumentLayout(List(20) { a4 }, pageWidth = 1000, margin = 40, gap = 30)
    private val viewport = Viewport(width = 1080, height = 2000, bottomPadding = 60)

    @Test
    fun startsAtTheTopWithTheDocumentFillingTheWidth() {
        val camera = Camera().clamped(layout, viewport)
        assertThat(camera).isEqualTo(Camera(1f, 0.0, 0.0))
    }

    @Test
    fun narrowDocumentIsCentered() {
        val camera = Camera().clamped(layout, viewport.copy(width = 2000))
        assertThat(camera.scrollX).isEqualTo(-460.0)
    }

    @Test
    fun scrollingStopsAtBothEndsAndTheEndClearsTheNavigationBar() {
        assertThat(Camera().scrolledBy(0.0, -500.0, layout, viewport).scrollY).isEqualTo(0.0)
        val end = Camera().scrolledBy(0.0, 1e12, layout, viewport)
        assertThat(end.scrollY).isEqualTo(layout.height + 60.0 - 2000)
        assertThat(end.visibleBottom(viewport)).isEqualTo(layout.height + 60.0)
    }

    @Test
    fun zoomKeepsTheFocusPointInPlace() {
        val start = Camera(1f, 0.0, 3000.0)
        val zoomed = start.zoomedBy(2f, focusX = 300f, focusY = 800f, layout, viewport)

        assertThat(zoomed.zoom).isEqualTo(2f)
        // The layout point under the focus stays under it.
        val layoutX = (start.scrollX + 300) / start.zoom
        val layoutY = (start.scrollY + 800) / start.zoom
        assertThat(zoomed.screenX(layoutX)).isWithin(1e-6).of(300.0)
        assertThat(zoomed.screenY(layoutY)).isWithin(1e-6).of(800.0)
    }

    @Test
    fun zoomStaysWithinLimits() {
        assertThat(Camera().zoomedBy(0.1f, 0f, 0f, layout, viewport).zoom).isEqualTo(Camera.MIN_ZOOM)
        assertThat(Camera().zoomedBy(1000f, 0f, 0f, layout, viewport).zoom).isEqualTo(Camera.MAX_ZOOM)
    }

    @Test
    fun zoomingOutRecentersAndStopsAtTheEdges() {
        val zoomedIn = Camera(4f, 3000.0, 4000.0).clamped(layout, viewport)
        val back = zoomedIn.zoomedBy(0.25f, 1000f, 0f, layout, viewport)
        assertThat(back.zoom).isEqualTo(1f)
        assertThat(back.scrollX).isEqualTo(0.0)
    }

    @Test
    fun anchorSurvivesANewLayout() {
        val camera = Camera(1f, 0.0, layout.top(7) + 300.0).clamped(layout, viewport)
        val anchor = camera.anchor(layout, viewport)
        assertThat(anchor.page).isEqualTo(7)

        // Rotated to a wider screen: page 7 is still at the top, the same share of it scrolled past.
        val wide = DocumentLayout(List(20) { a4 }, pageWidth = 1500, margin = 40, gap = 30)
        val wideViewport = Viewport(width = 1580, height = 1000)
        val restored = anchor.camera(wide, wideViewport)
        val slot = wide.height(7) + wide.gap
        assertThat((restored.visibleTop() - wide.top(7)) / slot).isWithin(1e-9).of(300.0 / (layout.height(7) + layout.gap))
    }

    @Test
    fun startOfTheDocumentStaysTheStart() {
        val anchor = Camera().clamped(layout, viewport).anchor(layout, viewport)
        val other = DocumentLayout(List(20) { a4 }, pageWidth = 700, margin = 40, gap = 30)
        assertThat(anchor.camera(other, viewport).scrollY).isWithin(1e-9).of(0.0)
    }

    @Test
    fun theStartClearsTheTopBarsAndPagesScrollUnderThem() {
        val barred = viewport.copy(topPadding = 200)
        val start = CameraAnchor.START.camera(layout, barred)
        assertThat(start).isEqualTo(Camera(1f, 0.0, -200.0))
        // Page 1 starts below the bars, its margin above it.
        assertThat(start.screenY(layout.top(0).toDouble())).isEqualTo(200.0 + layout.top(0))
        assertThat(start.scrolledBy(0.0, -50.0, layout, barred)).isEqualTo(start)
        assertThat(start.scrolledBy(0.0, 150.0, layout, barred).scrollY).isEqualTo(-50.0)
        // The end is where it was without the padding.
        assertThat(Camera().scrolledBy(0.0, 1e12, layout, barred).scrollY).isEqualTo(layout.height + 60.0 - 2000)
    }

    @Test
    fun anchorIsWhatShowsBelowTheTopBars() {
        val barred = viewport.copy(topPadding = 200)
        val camera = Camera(1f, 0.0, layout.top(7) - 200.0).clamped(layout, barred)
        val anchor = camera.anchor(layout, barred)
        assertThat(anchor.page).isEqualTo(7)
        assertThat(anchor.camera(layout, barred)).isEqualTo(camera)
        assertThat(Camera(1f, 0.0, -200.0).anchor(layout, barred)).isEqualTo(CameraAnchor.START)
        // On a screen with a smaller padding (bars of another height), page 7 still starts just below them.
        val other = viewport.copy(topPadding = 120)
        assertThat(anchor.camera(layout, other).screenY(layout.top(7).toDouble())).isWithin(1e-9).of(120.0)
    }

    @Test
    fun scrollOffsetsStayExactInVeryLongDocuments() {
        val long = DocumentLayout(List(5000) { a4 }, pageWidth = 1000, margin = 40, gap = 30)
        val deep = Camera(Camera.MAX_ZOOM, 5000.0, long.top(4990) * Camera.MAX_ZOOM.toDouble()).clamped(long, viewport)
        val moved = deep.scrolledBy(0.0, 1.0, long, viewport)
        assertThat(moved.scrollY - deep.scrollY).isEqualTo(1.0)
    }
}
