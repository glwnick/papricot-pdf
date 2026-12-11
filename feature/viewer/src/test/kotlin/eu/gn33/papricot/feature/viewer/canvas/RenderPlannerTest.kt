// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

class RenderPlannerTest {
    private val a4 = PageSize(595f, 842f)

    // A phone: 1080 by 2200 pixels, pages 1000 wide (1416 tall).
    private val layout = DocumentLayout(List(30) { a4 }, pageWidth = 1000, margin = 40, gap = 30)
    private val viewport = Viewport(width = 1080, height = 2200)

    @Test
    fun atZoomOneTheVisiblePagesNeedOnlyTheirBaseImages() {
        val plan = RenderPlanner.plan(layout, RenderView(Camera().clamped(layout, viewport), viewport))

        // Pages 1 and 2 are on screen; the base image is pixel for pixel what zoom 1 shows, so no tiles.
        assertThat(plan.required.map { it.key.page }).containsExactly(0, 1).inOrder()
        assertThat(plan.images.all { it.key.isBase }).isTrue()
        val first = plan.required.first().request
        assertThat(first.region).isEqualTo(PixelRegion(0, 0, 1000, 1416))
        assertThat(RenderPlanner.isSharp(first.zoom, RenderPlanner.viewZoom(layout, 0, Camera()))).isTrue()
    }

    @Test
    fun plansBaseImagesOfTheNextPagesInTheScrollDirectionFirst() {
        val middle = Camera(1f, 0.0, layout.top(10).toDouble()).clamped(layout, viewport)

        val down = RenderPlanner.plan(layout, RenderView(middle, viewport, direction = 1))
        assertThat(down.required.map { it.key.page }).containsExactly(10, 11)
        assertThat(down.images.drop(down.requiredCount).map { it.key.page }).containsExactly(12, 13, 9, 8).inOrder()

        val up = RenderPlanner.plan(layout, RenderView(middle, viewport, direction = -1))
        assertThat(up.images.drop(up.requiredCount).map { it.key.page }.take(2)).containsExactly(9, 8).inOrder()
    }

    @Test
    fun zoomedInTheVisibleAreaIsCoveredByTilesAtTheZoomOnScreen() {
        val camera = Camera(3f, 900.0, layout.top(4) * 3.0 + 500).clamped(layout, viewport)
        val plan = RenderPlanner.plan(layout, RenderView(camera, viewport))

        val zoom = RenderPlanner.viewZoom(layout, 4, camera)
        val visibleTiles = plan.images.filter { !it.key.isBase && it.key.page == 4 }
        assertThat(visibleTiles).isNotEmpty()
        visibleTiles.forEach { tile ->
            assertThat(tile.key.zoom).isEqualTo(zoom)
            assertThat(tile.request.region.left % RenderPlanner.TILE_SIZE).isEqualTo(0)
            assertThat(tile.request.region.top % RenderPlanner.TILE_SIZE).isEqualTo(0)
            assertThat(tile.request.fitsInside(a4)).isTrue()
        }

        // Every screen pixel over page 5 lies in a planned tile.
        val scale = zoom / layout.fitZoom(4)
        val regions = visibleTiles.map { it.request.region }
        for (screenY in 0 until viewport.height step 97) {
            for (screenX in 0 until viewport.width step 89) {
                val pageX = ((screenX + camera.scrollX) / camera.zoom - layout.left(4)) * scale
                val pageY = ((screenY + camera.scrollY) / camera.zoom - layout.top(4)) * scale
                if (pageX < 0 || pageY < 0 || pageY >= layout.height(4) * scale) continue
                assertThat(regions.any { pageX >= it.left && pageX < it.right && pageY >= it.top && pageY < it.bottom }).isTrue()
            }
        }
    }

    @Test
    fun visibleTilesComeBeforeTilesAroundTheView() {
        val camera = Camera(3f, 900.0, layout.top(4) * 3.0 + 500).clamped(layout, viewport)
        val plan = RenderPlanner.plan(layout, RenderView(camera, viewport))
        val tiles = plan.images.filter { !it.key.isBase }
        val firstOutside = tiles.indexOfFirst { !it.isOnScreen(camera) }
        assertThat(firstOutside).isGreaterThan(0)
        assertThat(tiles.drop(firstOutside).none { it.isOnScreen(camera) }).isTrue()
        assertThat(plan.images.map { it.key }.toSet()).hasSize(plan.images.size)
    }

    @Test
    fun whileTheZoomChangesNoTilesArePlanned() {
        val camera = Camera(2.3f, 500.0, 3000.0).clamped(layout, viewport)
        val plan = RenderPlanner.plan(layout, RenderView(camera, viewport, settled = false))
        assertThat(plan.images).isNotEmpty()
        assertThat(plan.images.all { it.key.isBase }).isTrue()
    }

    @Test
    fun largePagesGetACappedBaseAndTilesEvenAtZoomOne() {
        val tablet = DocumentLayout(List(5) { a4 }, pageWidth = 2400, margin = 48, gap = 48)
        val screen = Viewport(width = 2496, height = 1500)
        val plan = RenderPlanner.plan(tablet, RenderView(Camera().clamped(tablet, screen), screen))

        val base = plan.required.first().request
        assertThat(base.region.pixelCount).isAtMost(RenderPlanner.BASE_MAX_PIXELS)
        assertThat(plan.images.any { !it.key.isBase && it.key.page == 0 }).isTrue()
    }

    @Test
    fun tilesNeverReachBeyondThePageAtAnyZoom() {
        val tall = DocumentLayout(listOf(PageSize(595f, 8_000f)), pageWidth = 1000, margin = 40, gap = 30)
        var zoom = 1.5f
        while (zoom < Camera.MAX_ZOOM) {
            val end = Camera(zoom, 0.0, Double.MAX_VALUE).clamped(tall, viewport)
            for (image in RenderPlanner.plan(tall, RenderView(end, viewport)).images) {
                assertWithMessage("${image.request} at $zoom").that(image.request.fitsInside(tall.size(0))).isTrue()
            }
            zoom *= 1.003f
        }
    }

    @Test
    fun skippedPagesGetNothing() {
        val plan = RenderPlanner.plan(layout, RenderView(Camera().clamped(layout, viewport), viewport), skip = { it == 1 })
        assertThat(plan.images.map { it.key.page }).doesNotContain(1)
        assertThat(plan.required.map { it.key.page }).containsExactly(0)
    }

    @Test
    fun emptyViewportNeedsNothing() {
        assertThat(RenderPlanner.plan(layout, RenderView(Camera(), Viewport(0, 0))).images).isEmpty()
    }

    private fun PlannedImage.isOnScreen(camera: Camera): Boolean {
        val scale = key.zoom / layout.fitZoom(key.page)
        val region = request.region
        val left = camera.screenX(layout.left(key.page) + region.left / scale.toDouble())
        val top = camera.screenY(layout.top(key.page) + region.top / scale.toDouble())
        val right = camera.screenX(layout.left(key.page) + region.right / scale.toDouble())
        val bottom = camera.screenY(layout.top(key.page) + region.bottom / scale.toDouble())
        return right > 0 && bottom > 0 && left < viewport.width && top < viewport.height
    }
}
