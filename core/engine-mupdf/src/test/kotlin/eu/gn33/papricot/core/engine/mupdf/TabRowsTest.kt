// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

/** The order of fields by the rows or columns they stand in (docs/adr/0052-field-navigation.md). */
class TabRowsTest {
    @Test
    fun rowsGoDownThePageAndEachFromTheSideReadingStarts() {
        val fields = listOf(field(200, 50), field(10, 50), field(10, 10), field(200, 10))
        assertThat(TabRows.byRows(fields, rightToLeft = false)).containsExactly(2, 3, 1, 0).inOrder()
        assertThat(TabRows.byRows(fields, rightToLeft = true)).containsExactly(3, 2, 0, 1).inOrder()
    }

    @Test
    fun fieldsALittleHigherOrLowerThanTheirNeighborsAreInTheirRow() {
        val fields = listOf(field(10, 14), field(80, 10), field(150, 12, width = 10, height = 10))
        assertThat(TabRows.byRows(fields, rightToLeft = false)).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun aTallFieldIsInTheRowOfItsTopAndTheOnesBesideItKeepTheirOwnRows() {
        // Notes on the left, as high as the three lines beside it.
        val fields = listOf(field(200, 90), field(200, 50), field(200, 10), field(10, 10, height = 100))
        assertThat(TabRows.byRows(fields, rightToLeft = false)).containsExactly(3, 2, 1, 0).inOrder()
    }

    @Test
    fun aStaircaseOfFieldsIsNotOneRow() {
        // Each overlaps the next by half of its height, so a row that grew with its fields would hold them all.
        val fields = (0 until 6).map { field(500 - 90 * it, 10 + 10 * it) }
        val order = TabRows.byRows(fields, rightToLeft = false)
        assertThat(order.indexOf(0)).isLessThan(order.indexOf(5))
    }

    @Test
    fun columnsGoAcrossThePageFromTheSideReadingStartsAndEachDown() {
        val fields = listOf(field(200, 50), field(10, 50), field(10, 10), field(200, 10))
        assertThat(TabRows.byColumns(fields, rightToLeft = false)).containsExactly(2, 1, 3, 0).inOrder()
        assertThat(TabRows.byColumns(fields, rightToLeft = true)).containsExactly(3, 0, 2, 1).inOrder()
    }

    @Test
    fun aPageOfManyFieldsKeepsEachOnce() {
        val fields = (0 until 5_000).map { field((it * 37) % 500, (it * 91) % 800) }
        assertThat(TabRows.byRows(fields, rightToLeft = false).sorted()).isEqualTo(fields.indices.toList())
    }

    private fun field(left: Int, top: Int, width: Int = 60, height: Int = 20) =
        Rect(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())
}
