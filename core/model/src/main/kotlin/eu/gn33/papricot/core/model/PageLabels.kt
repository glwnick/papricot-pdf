// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import kotlin.math.max
import kotlin.math.min

/** How the number in a page label is written (ISO 32000-2, section 12.4.2). */
enum class PageLabelStyle {
    /** No number: every page of the range is labeled with the prefix alone. */
    None,

    /** 1, 2, 3 */
    Decimal,

    /** I, II, III */
    UpperRoman,

    /** i, ii, iii */
    LowerRoman,

    /** A to Z, then AA to ZZ, then AAA */
    UpperLetters,

    /** a to z, then aa to zz, then aaa */
    LowerLetters,
}

/**
 * The pages from [first] on, up to the next range, are labeled [prefix] followed by their number in [style]; the first
 * of them has the number [start].
 */
data class PageLabelRange(
    val first: PageIndex,
    val style: PageLabelStyle,
    val prefix: String = "",
    val start: Int = 1,
)

/**
 * The labels a document gives its pages, such as "iv" for a preface or "A-3" for an appendix; a document without them
 * labels each page with its number.
 *
 * Labels are formatted as MuPDF formats them (`pdf_page_label`), so the app and the engine agree: a start below 1 counts
 * as 1, pages before the first range are labeled with their numbers, and a label is cut after [MAX_LENGTH] characters,
 * as MuPDF's buffer cuts it, so an absurd start value cannot make one huge.
 */
class PageLabels private constructor(val pageCount: Int, val ranges: List<PageLabelRange>) {
    /** True when every page is labeled with its page number, as in most documents; the app then shows numbers only. */
    val arePageNumbers: Boolean = ranges.all { it.style == PageLabelStyle.Decimal && it.prefix.isEmpty() && it.start == it.first.number }

    /** The label of [page]; empty for a page whose range has neither a prefix nor a number. */
    fun label(page: PageIndex): String {
        require(page.value < pageCount) { "$page is outside the document ($pageCount pages)" }
        val range = ranges[rangeIndexOf(page.value)]
        val number = range.start.toLong() + (page.value - range.first.value)
        return (range.prefix + format(number, range.style)).take(MAX_LENGTH)
    }

    /**
     * The first page whose label is [text], compared exactly and then ignoring case ("IV" finds "iv"); null if no page
     * has that label.
     */
    fun pageLabeled(text: String): PageIndex? {
        if (text.isEmpty() || text.length > MAX_LENGTH) return null
        return find(text, ignoreCase = false) ?: find(text, ignoreCase = true)
    }

    private fun find(text: String, ignoreCase: Boolean): PageIndex? =
        ranges.indices.firstNotNullOfOrNull { index -> findIn(index, text, ignoreCase) }

    /** The page of range [index] labeled [text], if there is one. */
    private fun findIn(index: Int, text: String, ignoreCase: Boolean): PageIndex? {
        val range = ranges[index]
        val number = if (text.startsWith(range.prefix, ignoreCase)) parse(text.substring(range.prefix.length), range.style) else null
        val offset = (number ?: return null) - range.start
        val end = ranges.getOrNull(index + 1)?.first?.value ?: pageCount
        if (offset < 0 || offset >= end - range.first.value) return null
        val page = PageIndex(range.first.value + offset.toInt())
        // Parsing accepts more spellings than formatting writes ("iiii"); only the label itself counts.
        return page.takeIf { label(it).equals(text, ignoreCase) }
    }

    /** The range [page] is in: the last one starting at or before it (the first starts at page 0). */
    private fun rangeIndexOf(page: Int): Int {
        var low = 0
        var high = ranges.size - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (ranges[middle].first.value <= page) low = middle else high = middle - 1
        }
        return low
    }

    override fun equals(other: Any?): Boolean = other is PageLabels && other.pageCount == pageCount && other.ranges == ranges

    override fun hashCode(): Int = 31 * pageCount + ranges.hashCode()

    override fun toString(): String = "PageLabels($pageCount pages, $ranges)"

    companion object {
        /** Longest label, in characters: MuPDF formats labels into a buffer of 100 bytes. */
        const val MAX_LENGTH: Int = 99

        /** Labels that are the page numbers, for a document that defines none. */
        fun numbers(pageCount: Int): PageLabels = of(emptyList(), pageCount)

        /**
         * The labels of a document with [pageCount] pages from [ranges] as the file lists them: ranges starting outside
         * the document are left out, of two ranges starting at the same page the later one counts, and a start below 1
         * counts as 1.
         */
        fun of(ranges: List<PageLabelRange>, pageCount: Int): PageLabels {
            require(pageCount >= 1) { "A document has at least one page: $pageCount" }
            val byFirst = sortedMapOf<Int, PageLabelRange>()
            for (range in ranges) {
                if (range.first.value >= pageCount) continue
                byFirst[range.first.value] = range.copy(prefix = range.prefix.take(MAX_LENGTH), start = max(1, range.start))
            }
            if (0 !in byFirst) byFirst[0] = PageLabelRange(PageIndex(0), PageLabelStyle.Decimal)
            return PageLabels(pageCount, byFirst.values.toList())
        }

        private fun format(number: Long, style: PageLabelStyle): String = when (style) {
            PageLabelStyle.None -> ""
            PageLabelStyle.Decimal -> number.toString()
            PageLabelStyle.UpperRoman -> roman(number).uppercase()
            PageLabelStyle.LowerRoman -> roman(number)
            PageLabelStyle.UpperLetters -> letters(number).uppercase()
            PageLabelStyle.LowerLetters -> letters(number)
        }

        /** MuPDF's roman numerals: as many "m" as there are thousands, then the hundreds, tens and units. */
        private fun roman(number: Long): String = buildString {
            repeat(min(number / THOUSAND, MAX_LENGTH.toLong()).toInt()) { append('m') }
            append(HUNDREDS[(number / HUNDRED % TEN).toInt()])
            append(TENS[(number / TEN % TEN).toInt()])
            append(UNITS[(number % TEN).toInt()])
        }

        /** a to z, then the same letter twice (aa, bb), three times, and so on. */
        private fun letters(number: Long): String {
            val letter = 'a' + ((number - 1) % ALPHABET).toInt()
            val repeats = min((number - 1) / ALPHABET + 1, MAX_LENGTH.toLong()).toInt()
            return letter.toString().repeat(repeats)
        }

        /** The number written as [text] in [style], or null if it is not a number in that style. */
        private fun parse(text: String, style: PageLabelStyle): Long? = when (style) {
            PageLabelStyle.None -> if (text.isEmpty()) 1 else null
            PageLabelStyle.Decimal -> if (text.isNotEmpty() && text.all { it in '0'..'9' }) text.toLongOrNull() else null
            PageLabelStyle.UpperRoman, PageLabelStyle.LowerRoman -> parseRoman(text.lowercase())
            PageLabelStyle.UpperLetters, PageLabelStyle.LowerLetters -> parseLetters(text.lowercase())
        }

        private fun parseRoman(text: String): Long? {
            if (text.isEmpty()) return null
            var total = 0L
            for ((index, char) in text.withIndex()) {
                val value = ROMAN_VALUES[char] ?: return null
                val next = text.getOrNull(index + 1)?.let { ROMAN_VALUES[it] } ?: 0
                total += if (value < next) -value else value
            }
            return total.takeIf { it >= 1 }
        }

        private fun parseLetters(text: String): Long? {
            val letter = text.firstOrNull() ?: return null
            if (letter !in 'a'..'z' || text.any { it != letter }) return null
            return (text.length - 1L) * ALPHABET + (letter - 'a') + 1
        }

        private const val ALPHABET = 26
        private const val TEN = 10L
        private const val HUNDRED = 100L
        private const val THOUSAND = 1000L
        private val UNITS = listOf("", "i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix")
        private val TENS = listOf("", "x", "xx", "xxx", "xl", "l", "lx", "lxx", "lxxx", "xc")
        private val HUNDREDS = listOf("", "c", "cc", "ccc", "cd", "d", "dc", "dcc", "dccc", "cm")

        @Suppress("MagicNumber") // The values of the roman digits.
        private val ROMAN_VALUES = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100, 'd' to 500, 'm' to 1000)
    }
}
