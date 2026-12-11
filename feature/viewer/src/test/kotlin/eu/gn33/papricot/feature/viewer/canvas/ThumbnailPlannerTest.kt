// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

class ThumbnailPlannerTest {
    private val box = IntSize(240, 336)
    private val sizes = List(100) { PageSize(595f, 842f) }

    private fun pages(visible: IntRange, direction: Int) = ThumbnailPlanner.plan(visible, direction, sizes, box).images.map { it.key.page }

    @Test
    fun aThumbnailFillsItsBoxOneWayAndNeverLeavesIt() {
        val shapes = listOf(
            PageSize(595f, 842f),
            PageSize(842f, 595f),
            PageSize(333.33f, 777.77f),
            PageSize(1f, 1f),
            PageSize(14_400f, 14_400f),
            PageSize(14_400f, 3f),
        )
        for (size in shapes) {
            val image = ThumbnailPlanner.thumbnail(7, size, box)
            val region = image.request.region
            assertWithMessage("$size in $region").that(region.width <= box.width && region.height <= box.height).isTrue()
            assertWithMessage("$size fills one way, $region")
                .that(region.width >= box.width - 1 || region.height >= box.height - 1 || image.request.zoom >= 60f)
                .isTrue()
            assertThat(image.key.isThumbnail).isTrue()
            assertThat(image.key.isBase).isFalse()
        }
    }

    @Test
    fun thePagesOnScreenComeFirstThenThoseAheadThenThoseBehind() {
        assertThat(pages(30..35, direction = 1)).containsExactlyElementsIn((30..41) + listOf(29, 28, 27)).inOrder()
        assertThat(pages(30..35, direction = -1)).containsExactlyElementsIn((30..35) + (29 downTo 24) + (36..38)).inOrder()
    }

    @Test
    fun thePagesOnScreenAreTheRequiredOnes() {
        for (direction in listOf(1, -1)) {
            val plan = ThumbnailPlanner.plan(30..35, direction, sizes, box)
            assertThat(plan.required.map { it.key.page }).containsExactlyElementsIn(30..35).inOrder()
        }
    }

    @Test
    fun nothingBeyondTheDocumentIsPlanned() {
        assertThat(pages(0..5, direction = -1)).containsExactlyElementsIn(0..8).inOrder()
        assertThat(pages(96..99, direction = 1)).containsExactly(96, 97, 98, 99, 95, 94).inOrder()
        assertThat(pages(IntRange.EMPTY, direction = 1)).isEmpty()
        assertThat(ThumbnailPlanner.plan(0..5, 1, sizes, IntSize.Zero).images).isEmpty()
    }
}
