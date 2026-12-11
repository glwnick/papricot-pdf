// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect

/**
 * What to look for (ADR 0022). Any white space stands for any other, so a phrase is found where it goes on in the next line.
 * Case and accents do not matter, unless [matchCase] asks for the letters exactly as they are in [text]. With [wholeWords],
 * a match that is only part of a word does not count.
 */
data class SearchQuery(val text: String, val matchCase: Boolean = false, val wholeWords: Boolean = false) {
    init {
        require(text.isNotBlank()) { "Search query must not be blank" }
        require(text.length <= MAX_LENGTH) { "Search query is longer than $MAX_LENGTH characters" }
    }

    companion object {
        const val MAX_LENGTH: Int = 500
    }
}

/** One search match. A match that wraps onto the next line has one quad per line; [excerpt] is the text it is in. */
data class SearchHit(val quads: List<Quad>, val excerpt: SearchExcerpt) {
    init {
        require(quads.isNotEmpty()) { "A search hit has at least one quad" }
    }

    /** Smallest rectangle containing the whole match. */
    val bounds: Rect by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val all = quads.map { it.bounds }
        Rect(all.minOf { it.left }, all.minOf { it.top }, all.maxOf { it.right }, all.maxOf { it.bottom })
    }

    companion object {
        /** Nobody goes through that many, and a page made to have millions would take the memory for them. */
        const val MAX_ON_PAGE: Int = 10_000
    }
}

/** The text around a match, on one line, with the match from [start] until [end]. */
data class SearchExcerpt(val text: String, val start: Int, val end: Int) {
    init {
        require(start in 0 until end && end <= text.length) { "No match at $start to $end of ${text.length}" }
    }

    companion object {
        private const val MAX_BEFORE = 40
        private const val MAX_AFTER = 100
        private const val MAX_MATCH = SearchQuery.MAX_LENGTH * 2
        private const val ELLIPSIS = "…"

        /** With this many characters of the paragraph on either side of a match, the rest makes no difference to [of]. */
        const val CONTEXT: Int = MAX_AFTER + 2

        /** The match from [start] until [end] of [paragraph] with a few words around it, an ellipsis where words are missing. */
        fun of(paragraph: String, start: Int, end: Int): SearchExcerpt {
            val matchEnd = minOf(end, start + MAX_MATCH)
            val from = if (start <= MAX_BEFORE) 0 else wordStart(paragraph, start - MAX_BEFORE, start)
            val to = if (paragraph.length - matchEnd <= MAX_AFTER) paragraph.length else wordEnd(paragraph, matchEnd, matchEnd + MAX_AFTER)
            val before = if (from > 0) ELLIPSIS else ""
            val after = if (to < paragraph.length) ELLIPSIS else ""
            val shift = before.length - from
            return SearchExcerpt(before + paragraph.substring(from, to) + after, start + shift, matchEnd + shift)
        }

        /** Where the first word at or after [from] starts, before [limit]; [from] itself in a text without spaces. */
        private fun wordStart(text: String, from: Int, limit: Int): Int {
            val space = text.indexOf(' ', from)
            return when {
                space in from until limit -> space + 1
                text[from].isLowSurrogate() -> from + 1
                else -> from
            }
        }

        private fun wordEnd(text: String, limit: Int, to: Int): Int {
            val space = text.lastIndexOf(' ', to)
            return when {
                space > limit -> space
                text[to].isLowSurrogate() -> to - 1
                else -> to
            }
        }
    }
}
