// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import org.junit.Test

/** Where pages dragged in the organizer go, and which stay selected (docs/adr/0066-organizing-pages.md). */
class OrganizeDragTest {
    /** Seven pages, three in a row, 100 by 150 pixels with 10 between them. */
    private fun cells(rightToLeft: Boolean = false) = List(7) { page ->
        val column = if (rightToLeft) 2 - page % 3 else page % 3
        val left = column * 110
        val top = page / 3 * 160
        PageCell(page, IntRect(left, top, left + 100, top + 150))
    }

    private fun before(x: Float, y: Float, rightToLeft: Boolean = false) = dropPlace(Offset(x, y), cells(rightToLeft), rightToLeft)?.before

    @Test
    fun pagesGoToTheSideOfThePageTheFingerIsOn() {
        assertThat(before(20f, 80f)).isEqualTo(0)
        assertThat(before(80f, 80f)).isEqualTo(1)
        assertThat(before(130f, 80f)).isEqualTo(1)
        assertThat(before(130f, 200f)).isEqualTo(4)
        assertThat(dropPlace(Offset(80f, 80f), cells(), rightToLeft = false)).isEqualTo(DropPlace(before = 1, cell = 0, atEnd = true))
    }

    @Test
    fun fromRightToLeftTheSidesAreTheOtherWayRound() {
        assertThat(before(300f, 80f, rightToLeft = true)).isEqualTo(0)
        assertThat(before(240f, 80f, rightToLeft = true)).isEqualTo(1)
        assertThat(before(20f, 80f, rightToLeft = true)).isEqualTo(3)
    }

    @Test
    fun besideThePagesTheNearestRowCounts() {
        assertThat(before(300f, 400f)).isEqualTo(7)
        assertThat(before(300f, 900f)).isEqualTo(7)
        assertThat(before(-50f, -50f)).isEqualTo(0)
        assertThat(dropPlace(Offset.Zero, emptyList(), rightToLeft = false)).isNull()
    }

    @Test
    fun pagesSideBySideStayPutAtEitherEndAndAmongThemselves() {
        assertThat((0..6).filter { staysPut(listOf(2, 3), it) }).containsExactly(2, 3, 4)
        assertThat((0..6).filter { staysPut(listOf(2, 4), it) }).isEmpty()
        assertThat((0..6).filter { staysPut(listOf(5), it) }).containsExactly(5, 6)
    }

    @Test
    fun pagesScrollTheFasterTheNearerTheEdge() {
        assertThat(edgeSpeed(500f, 1_000, 100f)).isEqualTo(0f)
        assertThat(edgeSpeed(100f, 1_000, 100f)).isEqualTo(0f)
        assertThat(edgeSpeed(50f, 1_000, 100f)).isLessThan(0f)
        assertThat(edgeSpeed(950f, 1_000, 100f)).isEqualTo(-edgeSpeed(50f, 1_000, 100f))
        assertThat(edgeSpeed(1_000f, 1_000, 100f)).isGreaterThan(edgeSpeed(950f, 1_000, 100f))
        // A finger past the edge goes no faster than one at it, and a window with no height scrolls nowhere.
        assertThat(edgeSpeed(3_000f, 1_000, 100f)).isEqualTo(edgeSpeed(1_000f, 1_000, 100f))
        assertThat(edgeSpeed(0f, 0, 100f)).isEqualTo(0f)
    }

    @Test
    fun aPageStaysSelectedWhereverItGoesAndUntilItIsGone() {
        var ids by mutableStateOf(PageIds.opened(5))
        val selection = PageSelection({ ids }, mutableStateOf(emptySet()))
        selection.toggle(1)
        selection.toggle(3)
        selection.toggle(4)
        selection.toggle(4)
        assertThat(selection.pages).containsExactly(1, 3).inOrder()

        ids = ids.moved(PageOrder.of(intArrayOf(3, 0, 2, 4, 1), previousCount = 5))
        assertThat(selection.pages).containsExactly(0, 4).inOrder()
        assertThat(0 in selection).isTrue()
        assertThat(3 in selection).isFalse()

        ids = ids.moved(PageOrder.of(intArrayOf(1, 2, 3, 4), previousCount = 5))
        assertThat(selection.pages).containsExactly(3)

        selection.selectAll()
        assertThat(selection.pages).hasSize(4)
        selection.clear()
        assertThat(selection.isEmpty).isTrue()
    }
}
