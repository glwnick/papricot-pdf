// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageLabels
import org.junit.Test

class GoToPageTest {
    private val numbered = PageLabels.numbers(1000)

    /** Ten preface pages "i" to "x", then the text numbered from 1. */
    private val book = PageLabels.of(
        listOf(PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman), PageLabelRange(PageIndex(10), PageLabelStyle.Decimal)),
        pageCount = 300,
    )

    @Test
    fun aPageNumberNamesThatPage() {
        assertThat(pageNamedBy("900", numbered)).isEqualTo(PageIndex(899))
        assertThat(pageNamedBy(" 1 ", numbered)).isEqualTo(PageIndex(0))
        assertThat(pageNamedBy("1000", numbered)).isEqualTo(PageIndex(999))
    }

    @Test
    fun numbersOutsideTheDocumentAndOtherTextNameNoPage() {
        assertThat(pageNamedBy("0", numbered)).isNull()
        assertThat(pageNamedBy("1001", numbered)).isNull()
        assertThat(pageNamedBy("-3", numbered)).isNull()
        assertThat(pageNamedBy("abc", numbered)).isNull()
        assertThat(pageNamedBy("  ", numbered)).isNull()
        assertThat(pageNamedBy("99999999999", numbered)).isNull()
    }

    @Test
    fun labelsWinOverPageNumbers() {
        // Label "5" is the fifth page of the text, the fifteenth of the file.
        assertThat(pageNamedBy("5", book)).isEqualTo(PageIndex(14))
        assertThat(pageNamedBy("iv", book)).isEqualTo(PageIndex(3))
        assertThat(pageNamedBy("IV", book)).isEqualTo(PageIndex(3))
    }

    @Test
    fun aNumberNoLabelHasStillNamesThatPage() {
        // The text goes up to label 290, so 295 is only a page number.
        assertThat(pageNamedBy("295", book)).isEqualTo(PageIndex(294))
        assertThat(pageNamedBy("301", book)).isNull()
    }

    @Test
    fun aPageIsNamedAsItIsFound() {
        for (page in listOf(0, 3, 14, 294, 299).map(::PageIndex)) assertThat(pageNamedBy(nameOf(page, book), book)).isEqualTo(page)
        assertThat(nameOf(PageIndex(14), book)).isEqualTo("5")
        // Both its label and its number are those of pages before it.
        val twice = starting(1, 2, 2)
        assertThat(nameOf(PageIndex(1), twice)).isEqualTo("2")
        assertThat(nameOf(PageIndex(2), twice)).isEqualTo("3")
        assertThat(nameOf(PageIndex(1), starting(2, 2))).isEmpty()
    }

    /** A document whose pages are labeled with [numbers]. */
    private fun starting(vararg numbers: Int) = PageLabels.of(
        numbers.mapIndexed { page, number -> PageLabelRange(PageIndex(page), PageLabelStyle.Decimal, start = number) },
        pageCount = numbers.size,
    )
}
