// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.DocumentLayout
import eu.gn33.papricot.feature.viewer.canvas.Flow
import eu.gn33.papricot.feature.viewer.canvas.LayoutFrame
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import eu.gn33.papricot.feature.viewer.canvas.Viewport
import org.junit.Test

class WayBackTest {
    private val viewport = Viewport(width = 1080, height = 2000, topPadding = 300, bottomPadding = 60)
    private val canvas = DocumentCanvasState(CameraAnchor.START).also { it.setLayout(layout(LayoutMode()), viewport) }
    private val way = WayBack()
    private val asked = mutableStateOf<String?>(null)
    private val links = LinkFollower(way, asked, canvas, canvas::goTo)

    private fun layout(mode: LayoutMode): DocumentLayout {
        val frame = LayoutFrame(readingWidth = 1000, margin = 40, gap = 30, slotWidth = if (mode.flow == Flow.Paged) 1080 else 0)
        return DocumentLayout.arrange(List(100) { PageSize(595f, 842f) }, mode, frame)
    }

    private fun goBack() {
        val place = checkNotNull(way.last)
        way.arrive()
        canvas.goTo(place.page, place.view)
    }

    @Test
    fun goingBackRetracesEveryLinkToExactlyWhereItWas() {
        canvas.scrollBy(0f, 4_321f)
        val first = canvas.camera
        val firstPage = canvas.currentPage
        links.follow(LinkTarget.Page(PageIndex(50), Point(10f, 400f)), keepPlace = true)
        canvas.scrollBy(0f, 777f)
        val second = canvas.camera
        links.follow(LinkTarget.Page(PageIndex(9)), keepPlace = true)
        assertThat(canvas.currentPage).isEqualTo(9)

        goBack()
        assertThat(canvas.camera.scrollY).isWithin(0.01).of(second.scrollY)
        goBack()
        assertThat(canvas.camera.scrollY).isWithin(0.01).of(first.scrollY)
        assertThat(canvas.currentPage).isEqualTo(firstPage)
        assertThat(way.last).isNull()
    }

    @Test
    fun placesGoWithTheirPagesAndThoseOfPagesThatAreGoneAreForgotten() {
        links.follow(LinkTarget.Page(PageIndex(50)), keepPlace = true)
        links.follow(LinkTarget.Page(PageIndex(9)), keepPlace = true)
        val opened = PageIds.opened(100)
        // Page 51 goes, and the first page behind the second: the view kept of page 51 started on page 50, which stays.
        val origins = (listOf(1, 0) + (2..49) + (51..99)).toIntArray()
        way.pagesMoved(MovedPages(opened, opened.moved(PageOrder.of(origins, 100))))
        assertThat(way.last?.page).isEqualTo(1)
        way.arrive()
        assertThat(way.last).isNull()
    }

    @Test
    fun inAnotherLayoutGoingBackShowsThePageFromItsTop() {
        canvas.scrollBy(0f, 5_000f)
        val page = canvas.currentPage
        links.follow(LinkTarget.Page(PageIndex(50)), keepPlace = true)
        canvas.setLayout(layout(LayoutMode(Flow.Paged)), viewport)
        goBack()
        val back = canvas.camera
        assertThat(canvas.currentPage).isEqualTo(page)
        canvas.goTo(page)
        assertThat(back).isEqualTo(canvas.camera)
    }

    @Test
    fun theTableOfContentsLeavesNoWayBack() {
        links.follow(LinkTarget.Page(PageIndex(9)), keepPlace = false)
        assertThat(canvas.currentPage).isEqualTo(9)
        assertThat(way.last).isNull()
    }

    @Test
    fun addressesAreOnlyAskedAbout() {
        val before = canvas.camera
        links.follow(LinkTarget.External("https://example.org"), keepPlace = true)
        assertThat(links.address).isEqualTo("https://example.org")
        assertThat(canvas.camera).isEqualTo(before)
        assertThat(way.last).isNull()
        links.forgetAddress()
        assertThat(asked.value).isNull()
    }

    @Test
    fun onlyTheLatestPlacesAreKept() {
        repeat(WayBack.MAX_PLACES + 5) { links.follow(LinkTarget.Page(PageIndex(it + 1)), keepPlace = true) }
        repeat(WayBack.MAX_PLACES) { goBack() }
        assertThat(way.last).isNull()
        assertThat(canvas.currentPage).isEqualTo(5)
    }

    @Test
    fun placesSurviveRecreation() {
        canvas.scrollBy(0f, 4_321f)
        links.follow(LinkTarget.Page(PageIndex(50)), keepPlace = true)
        links.follow(LinkTarget.Page(PageIndex(60)), keepPlace = true)
        val saved = checkNotNull(with(WayBack.Saver) { SaverScope { true }.save(way) })
        val restored = checkNotNull(WayBack.Saver.restore(saved))
        repeat(2) {
            assertThat(restored.last).isEqualTo(way.last)
            restored.arrive()
            way.arrive()
        }
        assertThat(restored.last).isNull()
    }
}
