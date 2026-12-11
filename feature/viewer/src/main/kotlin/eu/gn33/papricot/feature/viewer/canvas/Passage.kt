// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Rect

/**
 * Some lines of a page's text that belong together, such as a paragraph, as one piece to read (ADR 0024): its [text] goes
 * on from line to line as the sentences do, without the line ends, the hyphens that only divided a word between lines and
 * the characters nobody could read. [bounds] is where it is on the page, in points from its top left.
 */
class Passage private constructor(val text: String, val bounds: Rect, private val offsets: IntArray) {
    /** Where it starts in the page's text. */
    val start: Int get() = offsets.first()

    /** Where it ends in the page's text. */
    val end: Int get() = offsets.last()

    /** The place in the page's text of the place [index] in [text]. */
    fun pageOffset(index: Int): Int = offsets[index.coerceIn(0, text.length)]

    /** The place in [text] of the place [pageOffset] in the page's text, or of the next one it has. */
    fun indexOf(pageOffset: Int): Int = offsets.binarySearch(pageOffset).let { if (it >= 0) it else -(it + 1) }.coerceAtMost(text.length)

    override fun toString(): String = "Passage($text)"

    companion object {
        private const val SOFT_HYPHEN = '­'
        private const val UNKNOWN = '�'
        private val HYPHENS = setOf('-', '‐')

        /** The [lines] of [pageText], each as a range of it, which together are at [bounds]. */
        fun of(pageText: String, lines: List<IntRange>, bounds: Rect): Passage {
            val text = StringBuilder()
            val offsets = ArrayList<Int>()
            var joinsWord = false
            for (line in lines) {
                val last = text.lastOrNull()
                val first = line.firstOrNull { !pageText[it].isWhitespace() }?.let(pageText::get)
                when {
                    last == null || last.isWhitespace() || joinsWord -> Unit
                    // A word divided between lines, as typesetting does with the same hyphen far more often than it breaks a
                    // compound such as "self-evident" at its own; that one is read without it, as MuPDF's dehyphenation does.
                    last in HYPHENS && first?.isLowerCase() == true -> {
                        text.setLength(text.length - 1)
                        offsets.removeAt(offsets.lastIndex)
                    }
                    else -> {
                        text.append(' ')
                        offsets += line.first - 1
                    }
                }
                for (index in line) {
                    val char = pageText[index]
                    if (char != SOFT_HYPHEN && char != UNKNOWN) {
                        text.append(char)
                        offsets += index
                    }
                }
                joinsWord = line.lastOrNull { !pageText[it].isWhitespace() }?.let(pageText::get) == SOFT_HYPHEN
            }
            offsets += lines.lastOrNull()?.let { it.last + 1 } ?: 0
            return Passage(text.toString(), bounds, offsets.toIntArray())
        }
    }
}
