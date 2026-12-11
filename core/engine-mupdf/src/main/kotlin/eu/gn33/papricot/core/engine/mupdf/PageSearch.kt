// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.icu.text.BreakIterator
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.StructuredTextWalker
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Quad as FitzQuad
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Finds [query] on pages (ADR 0022). MuPDF does the matching, which knows ligatures, accents written as characters of their
 * own, and words hyphenated over two lines. It reports only where a match is, so on the pages that have one, the characters
 * are gone through once more for the words around it.
 */
internal class PageSearch(private val query: SearchQuery) {
    private val style =
        if (query.matchCase) StructuredText.SEARCH_EXACT else StructuredText.SEARCH_IGNORE_CASE or StructuredText.SEARCH_IGNORE_DIACRITICS

    /** The matches on [page], at most [SearchHit.MAX_ON_PAGE]; none if it is [aborted]. */
    fun hitsOn(page: Page, aborted: () -> Boolean): List<Pair<List<FitzQuad>, SearchExcerpt>> {
        // Not StructuredText.search, which would do with one extraction of the text: its binding crashes the process.
        val hits = page.search(query.text, style).orEmpty().filter { it.isNotEmpty() }
        if (hits.isEmpty() || aborted()) return emptyList()
        val text = page.toStructuredText(OPTIONS)
        try {
            val words = PageWords().also(text::walk)
            var from = 0
            val found = hits.asSequence().takeWhile { !aborted() }.mapNotNull { quads ->
                val match = words.find(quads.first(), quads.last(), from)
                if (match != null) from = match.nextChar
                when {
                    // Never seen; the match is there all the same.
                    match == null -> joined(quads) to SearchExcerpt(query.text, 0, query.text.length)
                    query.wholeWords && !words.isWhole(match) -> null
                    else -> joined(quads) to words.excerpt(match)
                }
            }
            return found.take(SearchHit.MAX_ON_PAGE).toList()
        } finally {
            text.destroy()
        }
    }

    /** MuPDF joins the areas of letters that follow each other to the right; these follow each other to the left. */
    private fun joined(quads: Array<FitzQuad>): List<FitzQuad> {
        val joined = mutableListOf<FitzQuad>()
        for (quad in quads) {
            val last = joined.lastOrNull()
            if (last != null && quad.endsAtStartOf(last)) {
                joined[joined.lastIndex] =
                    FitzQuad(quad.ul_x, quad.ul_y, last.ur_x, last.ur_y, quad.ll_x, quad.ll_y, last.lr_x, last.lr_y)
            } else {
                joined += quad
            }
        }
        return joined
    }

    private fun FitzQuad.endsAtStartOf(next: FitzQuad): Boolean {
        val gap = max(hypot(ur_x - next.ul_x, ur_y - next.ul_y), hypot(lr_x - next.ll_x, lr_y - next.ll_y))
        val height = hypot(next.ul_x - next.ll_x, next.ul_y - next.ll_y)
        // Nearer by its right end than by its left one, so it is not a narrow letter after it.
        return gap < height * MAX_GAP && gap < hypot(ul_x - next.ul_x, ul_y - next.ul_y)
    }

    private companion object {
        /** Between letters of a line, as a share of its height. */
        const val MAX_GAP = 0.3f

        /** As MuPDF's own page search extracts text. */
        const val OPTIONS = "dehyphenate"
    }
}

/** The text of a page as one string, a paragraph on each line, and where in it each of the page's characters is. */
private class PageWords : StructuredTextWalker {
    /** Part of [text] from [start] until [end], up to the page's character before [nextChar]. */
    class Match(val start: Int, val end: Int, val nextChar: Int)

    private val text = StringBuilder()

    /** For each character of the page: where it is in [text], and its upper left and upper right corners. */
    private var offsets = IntArray(INITIAL_CHARS)
    private var corners = FloatArray(INITIAL_CHARS * CORNERS)
    private var count = 0
    private var hyphenAtLineEnd = false

    private val wordBreaks: BreakIterator by lazy(LazyThreadSafetyMode.NONE) {
        BreakIterator.getWordInstance().also { it.setText(text.toString()) }
    }

    /** The match from the character at [first]'s start to the one at [last]'s end, looking at characters [from] on. */
    fun find(first: FitzQuad, last: FitzQuad, from: Int): Match? {
        val start = (from until count).firstOrNull { it.isAt(UPPER_LEFT, first.ul_x, first.ul_y) }
        val end = start?.let { (it until count).firstOrNull { char -> char.isAt(UPPER_RIGHT, last.ur_x, last.ur_y) } }
        if (start == null || end == null) return null
        val textEnd = if (end + 1 < count) offsets[end + 1] else text.length
        val trimmed = (offsets[start] until textEnd).lastOrNull { !text[it].isWhitespace() } ?: return null
        return Match(offsets[start], trimmed + 1, end + 1)
    }

    private fun Int.isAt(corner: Int, x: Float, y: Float): Boolean {
        val at = this * CORNERS + corner
        return corners[at] == x && corners[at + 1] == y
    }

    private fun setCorner(corner: Int, x: Float, y: Float) {
        val at = count * CORNERS + corner
        corners[at] = x
        corners[at + 1] = y
    }

    /** Whether words begin and end where [match] does; by dictionaries in languages that write no spaces. */
    fun isWhole(match: Match): Boolean = wordBreaks.isBoundary(match.start) && wordBreaks.isBoundary(match.end)

    fun excerpt(match: Match): SearchExcerpt {
        // Not the whole paragraph, which may be as long as the page, for each of its matches.
        val first = max(0, match.start - SearchExcerpt.CONTEXT)
        val last = min(text.length, match.end + SearchExcerpt.CONTEXT)
        val from = (match.start - 1 downTo first).firstOrNull { text[it] == PARAGRAPH_CHAR }?.plus(1) ?: first
        val to = (match.end until last).firstOrNull { text[it] == PARAGRAPH_CHAR } ?: last
        val paragraph = text.substring(from, to).replace(PARAGRAPH, " ").trimEnd()
        return SearchExcerpt.of(paragraph, match.start - from, match.end - from)
    }

    override fun onChar(c: Int, origin: FitzPoint?, font: Font?, size: Float, q: FitzQuad, argb: Int, flags: Int, bidi: Int) {
        if (hyphenAtLineEnd) {
            // The word goes on, as MuPDF's matching has it.
            hyphenAtLineEnd = false
            text.setLength(text.length - 1)
        }
        if (count == offsets.size) {
            offsets = offsets.copyOf(count * 2)
            corners = corners.copyOf(count * 2 * CORNERS)
        }
        offsets[count] = text.length
        setCorner(UPPER_LEFT, q.ul_x, q.ul_y)
        setCorner(UPPER_RIGHT, q.ur_x, q.ur_y)
        count++
        when {
            Character.isWhitespace(c) || Character.isSpaceChar(c) -> space()
            Character.isValidCodePoint(c) && !Character.isISOControl(c) -> text.appendCodePoint(c)
        }
    }

    override fun endLine() {
        hyphenAtLineEnd = text.length > 1 && text.last() in HYPHENS && text[text.length - 2].isLetter()
        if (!hyphenAtLineEnd) space()
    }

    override fun endTextBlock() {
        hyphenAtLineEnd = false
        if (text.endsWith(' ')) text.setLength(text.length - 1)
        if (text.isNotEmpty() && text.last() != PARAGRAPH_CHAR) text.append(PARAGRAPH)
    }

    private fun space() {
        if (text.isNotEmpty() && !text.last().isWhitespace()) text.append(' ')
    }

    override fun beginTextBlock(bbox: FitzRect?, flags: Int) = Unit

    override fun onImageBlock(bbox: FitzRect?, transform: Matrix?, image: Image?) = Unit

    override fun beginLine(bbox: FitzRect?, wmode: Int, dir: FitzPoint?) = Unit

    override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit

    override fun endStruct() = Unit

    override fun onVector(bbox: FitzRect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit

    private companion object {
        const val INITIAL_CHARS = 2_048

        /** Numbers kept in [corners] for a character, and where in them each corner's x and y are. */
        const val CORNERS = 4
        const val UPPER_LEFT = 0
        const val UPPER_RIGHT = 2
        const val PARAGRAPH_CHAR = '\n'
        const val PARAGRAPH = "\n"
        const val HYPHENS = "-\u00AD\u2010"
    }
}
