// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PageLabelsTest {
    /** A book: a cover, a preface in roman numerals, the text from 1, and appendices "A-1" on. */
    private val book = PageLabels.of(
        listOf(
            PageLabelRange(PageIndex(0), PageLabelStyle.None, prefix = "Cover"),
            PageLabelRange(PageIndex(1), PageLabelStyle.LowerRoman),
            PageLabelRange(PageIndex(5), PageLabelStyle.Decimal),
            PageLabelRange(PageIndex(15), PageLabelStyle.Decimal, prefix = "A-"),
        ),
        pageCount = 18,
    )

    private fun PageLabels.all(): List<String> = (0 until pageCount).map { label(PageIndex(it)) }

    @Test
    fun aDocumentWithoutLabelsIsLabeledWithPageNumbers() {
        val labels = PageLabels.numbers(3)
        assertThat(labels.all()).containsExactly("1", "2", "3").inOrder()
        assertThat(labels.arePageNumbers).isTrue()
    }

    @Test
    fun rangesLabelTheirPagesUpToTheNextRange() {
        assertThat(book.all()).containsExactly(
            "Cover", "i", "ii", "iii", "iv", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "A-1", "A-2", "A-3",
        ).inOrder()
        assertThat(book.arePageNumbers).isFalse()
    }

    @Test
    fun pagesBeforeTheFirstRangeHaveTheirNumbers() {
        val labels = PageLabels.of(listOf(PageLabelRange(PageIndex(2), PageLabelStyle.UpperRoman, start = 4)), pageCount = 4)
        assertThat(labels.all()).containsExactly("1", "2", "IV", "V").inOrder()
    }

    @Test
    fun formatsRomanNumeralsAndLettersAsMuPdfDoes() {
        fun labelsOf(style: PageLabelStyle, start: Int) = PageLabels.of(listOf(PageLabelRange(PageIndex(0), style, start = start)), 1)
        assertThat(labelsOf(PageLabelStyle.UpperRoman, 1994).label(PageIndex(0))).isEqualTo("MCMXCIV")
        assertThat(labelsOf(PageLabelStyle.LowerRoman, 4999).label(PageIndex(0))).isEqualTo("mmmmcmxcix")
        assertThat(labelsOf(PageLabelStyle.UpperLetters, 26).label(PageIndex(0))).isEqualTo("Z")
        assertThat(labelsOf(PageLabelStyle.UpperLetters, 27).label(PageIndex(0))).isEqualTo("AA")
        assertThat(labelsOf(PageLabelStyle.LowerLetters, 55).label(PageIndex(0))).isEqualTo("ccc")
    }

    @Test
    fun absurdValuesStayBounded() {
        val huge = PageLabels.of(
            listOf(
                PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman, start = Int.MAX_VALUE),
                PageLabelRange(PageIndex(2), PageLabelStyle.UpperLetters, start = Int.MAX_VALUE),
                PageLabelRange(PageIndex(3), PageLabelStyle.Decimal, prefix = "x".repeat(500), start = -5),
            ),
            pageCount = 4,
        )
        assertThat(huge.label(PageIndex(1))).isEqualTo("m".repeat(PageLabels.MAX_LENGTH))
        assertThat(huge.label(PageIndex(2))).hasLength(PageLabels.MAX_LENGTH)
        assertThat(huge.label(PageIndex(0))).hasLength(PageLabels.MAX_LENGTH)
        // The prefix fills the label; a start below 1 counts as 1, past the cut.
        assertThat(huge.label(PageIndex(3))).isEqualTo("x".repeat(PageLabels.MAX_LENGTH))
        assertThat(huge.ranges[2].start).isEqualTo(1)
    }

    @Test
    fun rangesAreSortedAndTheLaterOfTwoForOnePageCounts() {
        val labels = PageLabels.of(
            listOf(
                PageLabelRange(PageIndex(2), PageLabelStyle.Decimal, prefix = "B"),
                PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman),
                PageLabelRange(PageIndex(2), PageLabelStyle.Decimal, prefix = "C"),
                PageLabelRange(PageIndex(9), PageLabelStyle.Decimal, prefix = "outside"),
            ),
            pageCount = 3,
        )
        assertThat(labels.all()).containsExactly("i", "ii", "C1").inOrder()
        assertThat(labels.ranges).hasSize(2)
    }

    @Test
    fun findsThePageOfALabel() {
        assertThat(book.pageLabeled("Cover")).isEqualTo(PageIndex(0))
        assertThat(book.pageLabeled("iii")).isEqualTo(PageIndex(3))
        assertThat(book.pageLabeled("1")).isEqualTo(PageIndex(5))
        assertThat(book.pageLabeled("10")).isEqualTo(PageIndex(14))
        assertThat(book.pageLabeled("A-3")).isEqualTo(PageIndex(17))
    }

    @Test
    fun findsLabelsIgnoringCaseWhenNoneMatchesExactly() {
        assertThat(book.pageLabeled("IV")).isEqualTo(PageIndex(4))
        assertThat(book.pageLabeled("a-2")).isEqualTo(PageIndex(16))
        assertThat(book.pageLabeled("cover")).isEqualTo(PageIndex(0))
        val both = PageLabels.of(
            listOf(PageLabelRange(PageIndex(0), PageLabelStyle.LowerLetters), PageLabelRange(PageIndex(1), PageLabelStyle.UpperLetters)),
            pageCount = 2,
        )
        assertThat(both.pageLabeled("A")).isEqualTo(PageIndex(1))
        assertThat(both.pageLabeled("a")).isEqualTo(PageIndex(0))
    }

    @Test
    fun onlyLabelsThatExistAreFound() {
        // Past the end of their range, spellings MuPDF never writes, and numbers of other styles.
        assertThat(book.pageLabeled("v")).isNull()
        assertThat(book.pageLabeled("11")).isNull()
        assertThat(book.pageLabeled("A-4")).isNull()
        assertThat(book.pageLabeled("iiii")).isNull()
        assertThat(book.pageLabeled("01")).isNull()
        assertThat(book.pageLabeled("A-")).isNull()
        assertThat(book.pageLabeled("")).isNull()
        assertThat(book.pageLabeled("9".repeat(40))).isNull()
    }

    @Test
    fun theFirstPageWithARepeatedLabelIsFound() {
        val sections = PageLabels.of(
            listOf(PageLabelRange(PageIndex(0), PageLabelStyle.Decimal), PageLabelRange(PageIndex(3), PageLabelStyle.Decimal)),
            pageCount = 6,
        )
        assertThat(sections.all()).containsExactly("1", "2", "3", "1", "2", "3").inOrder()
        assertThat(sections.pageLabeled("2")).isEqualTo(PageIndex(1))
    }

    @Test
    fun labelsThatContinueThePageNumbersArePageNumbers() {
        val split = PageLabels.of(
            listOf(PageLabelRange(PageIndex(0), PageLabelStyle.Decimal), PageLabelRange(PageIndex(4), PageLabelStyle.Decimal, start = 5)),
            pageCount = 8,
        )
        assertThat(split.arePageNumbers).isTrue()
        assertThat(split).isNotEqualTo(PageLabels.numbers(8))
    }

    @Test
    fun rejectsPagesOutsideTheDocument() {
        assertThrows(IllegalArgumentException::class.java) { book.label(PageIndex(18)) }
        assertThrows(IllegalArgumentException::class.java) { PageLabels.numbers(0) }
    }
}
