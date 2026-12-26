// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

/** Where a dragged file goes, what a picture's page is like, and what a file is called in the outline. */
class MergePlacesTest {
    private val rows = listOf(RowPlace("about", 0f, 40), RowPlace(5, 40f, 80), RowPlace(7, 120f, 80), RowPlace(9, 200f, 160))

    @Test
    fun aRowGoesWhereItIsPastTheMiddleOfAnother() {
        assertThat(rowPassed(rows, dragged = 5, middle = 80f)).isNull()
        assertThat(rowPassed(rows, dragged = 5, middle = 159f)).isNull()
        assertThat(rowPassed(rows, dragged = 5, middle = 161f)).isEqualTo(7)
        assertThat(rowPassed(rows, dragged = 5, middle = 279f)).isEqualTo(7)
        assertThat(rowPassed(rows, dragged = 5, middle = 281f)).isEqualTo(9)
        assertThat(rowPassed(rows, dragged = 9, middle = 161f)).isNull()
        assertThat(rowPassed(rows, dragged = 9, middle = 159f)).isEqualTo(7)
        // A quick finger is past several, or beyond them all.
        assertThat(rowPassed(rows, dragged = 9, middle = 10f)).isEqualTo(5)
        assertThat(rowPassed(rows, dragged = 5, middle = 900f)).isEqualTo(9)
    }

    @Test
    fun aRowStaysOverWhatIsNoFileAndOnceItIsGone() {
        assertThat(rowPassed(rows, dragged = 5, middle = 10f)).isNull()
        assertThat(rowPassed(rows, dragged = 9, middle = 500f)).isNull()
        assertThat(rowPassed(rows, dragged = 4, middle = 160f)).isNull()
    }

    @Test
    fun aPictureGetsThePageBesideIt() {
        val small = PageSize(200f, 300f)
        val wide = PageSize(900f, 500f)
        val contents = listOf(
            MergeContent.Picture,
            MergeContent.Pdf(3, first = small, last = wide),
            MergeContent.Picture,
            MergeContent.Picture,
            MergeContent.Pdf(1, first = small, last = null),
            MergeContent.Picture,
        )
        assertThat(contents.indices.map { paperFor(contents, it) { A4 } }).containsExactly(small, small, wide, wide, wide, wide).inOrder()
        assertThat(paperFor(listOf(MergeContent.Picture, MergeContent.Picture), 1) { LETTER }).isEqualTo(LETTER)
        // Larger than a page can be made.
        val huge = MergeContent.Pdf(1, first = PageSize(50_000f, 0.5f), last = PageSize(50_000f, 0.5f))
        val paper = paperFor(listOf(huge, MergeContent.Picture), 1) { A4 }
        assertThat(paper.width).isLessThan(50_000f)
        assertThat(paper.height).isGreaterThan(0.5f)
    }

    @Test
    fun aFileIsCalledWithoutItsEnding() {
        assertThat(titleOf("Report.v2.PDF")).isEqualTo("Report.v2")
        assertThat(titleOf("scan")).isEqualTo("scan")
        assertThat(titleOf(".pdf")).isEqualTo(".pdf")
    }
}
