// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * The text of a page and where each character of it is (docs/adr/0023-text-selection.md).
 *
 * [text] is in reading order, which within a line is the order people read and write the letters in, also from right to
 * left; every line but the last ends with a `\n`.
 *
 * [corners] holds [FLOATS_PER_CHAR] numbers for each `Char` of [text]: x and y of the upper left, upper right, lower left and
 * lower right corner of its area, in points from the page's top left. Left is where reading the character starts and right
 * where it ends: for a Hebrew letter left is on the right of the page, and for one in a vertical line it is at its top. Lower
 * is where lines beside the text go: below a line written across, and on the right of a vertical one. An area
 * without width belongs to a character without a shape of its own, such as a line's end or a part of a ligature.
 */
class TextLayout(val text: String, private val corners: FloatArray) {
    init {
        require(corners.size == text.length * FLOATS_PER_CHAR) { "${corners.size} numbers for ${text.length} characters" }
    }

    val length: Int get() = text.length

    /** Where the character at [index] is. */
    fun quad(index: Int): Quad = Quad(
        upperLeft = point(index, UPPER_LEFT),
        upperRight = point(index, UPPER_RIGHT),
        lowerLeft = point(index, LOWER_LEFT),
        lowerRight = point(index, LOWER_RIGHT),
    )

    private fun point(index: Int, corner: Int): Point = (index * FLOATS_PER_CHAR + corner).let { Point(corners[it], corners[it + 1]) }

    /** The numbers of the characters from [start] until [end], as [corners] has them. */
    fun corners(start: Int, end: Int): FloatArray = corners.copyOfRange(start * FLOATS_PER_CHAR, end * FLOATS_PER_CHAR)

    override fun toString(): String = "TextLayout($length characters)"

    /** Puts a layout together, character by character, up to [MAX_LENGTH]. */
    class Builder {
        private val text = StringBuilder()
        private var lastQuad: Quad? = null
        private var corners = FloatArray(INITIAL_LENGTH * FLOATS_PER_CHAR)

        val isFull: Boolean get() = text.length >= MAX_LENGTH

        /** The [code] point at [quad]. The second half of one that takes two `Char`s has an area without width, at its end. */
        fun append(code: Int, quad: Quad) {
            if (text.length + Character.charCount(code) > MAX_LENGTH) return
            put(text.length, quad)
            lastQuad = quad
            text.appendCodePoint(code)
            if (Character.charCount(code) > 1) put(text.length - 1, quad.end)
        }

        /** Ends the line, at the end of its last character. */
        fun endLine() {
            lastQuad?.let { append('\n'.code, it.end) }
        }

        fun build(): TextLayout {
            if (text.endsWith('\n')) text.setLength(text.length - 1)
            return TextLayout(text.toString(), corners.copyOf(text.length * FLOATS_PER_CHAR))
        }

        private fun put(index: Int, quad: Quad) {
            val at = index * FLOATS_PER_CHAR
            if (at == corners.size) corners = corners.copyOf(corners.size * 2)
            put(at + UPPER_LEFT, quad.upperLeft)
            put(at + UPPER_RIGHT, quad.upperRight)
            put(at + LOWER_LEFT, quad.lowerLeft)
            put(at + LOWER_RIGHT, quad.lowerRight)
        }

        private fun put(at: Int, point: Point) {
            corners[at] = point.x
            corners[at + 1] = point.y
        }
    }

    companion object {
        const val FLOATS_PER_CHAR: Int = 8

        /** Far more than a page of a book; the rest of a page with more is left out. */
        const val MAX_LENGTH: Int = 500_000

        val EMPTY: TextLayout = TextLayout("", FloatArray(0))

        private const val INITIAL_LENGTH = 4_096
        private const val UPPER_LEFT = 0
        private const val UPPER_RIGHT = 2
        private const val LOWER_LEFT = 4
        private const val LOWER_RIGHT = 6
    }
}
