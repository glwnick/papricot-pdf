// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredText
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.TextLayout
import kotlin.math.hypot

/** A character of a line, a code point, and where it is, in points from the page's top left. */
internal class LineChar(val code: Int, val quad: Quad)

/**
 * Reads a page's text with the place of each character (ADR 0023), until it is [aborted]. A tagged page is read in the order
 * of its structure tree if it is [structured] (ADR 0024), which its author gave it for screen readers; other pages column by
 * column, as for text blocks. [origin] is the page's top left, where MuPDF has it.
 */
internal class TextLayoutReader(
    private val structured: Boolean,
    private val aborted: () -> Boolean,
    private val origin: Point,
) : NativeLetters.Reader {
    private val layout = TextLayout.Builder()
    private val line = mutableListOf<LineChar>()
    private var isVertical = false
    private var direction = Point(1f, 0f)

    fun read(page: Page): TextLayout {
        val text = page.toStructuredText(optionsFor(structured, asDrawn = false))
        return try {
            read(text)
        } finally {
            text.destroy()
        }
    }

    /** The same of a [text] already taken from a page, with [optionsFor]. */
    fun read(text: StructuredText): TextLayout {
        NativeLetters.walk(text, TextLayout.MAX_LENGTH, this)
        writeLine()
        return layout.build()
    }

    override fun beginLine(mode: Int, direction: Point) {
        // MuPDF makes a line of every character of a vertical one, which are joined again here.
        if (!isVertical || mode != VERTICAL) writeLine()
        isVertical = mode == VERTICAL
        this.direction = direction
    }

    override fun letter(code: Int, places: FloatArray, at: Int) {
        // A file can put a character nowhere.
        if (layout.isFull || aborted() || !NativeLetters.isSomewhere(places, at)) return
        val shown = when {
            !Character.isValidCodePoint(code) || Character.getType(code) == Character.SURROGATE.toInt() -> UNKNOWN
            Character.isWhitespace(code) || Character.isISOControl(code) -> ' '.code
            else -> code
        }
        val quad = NativeLetters.quad(places, at, origin.x, origin.y).let { if (isVertical) it.inVerticalLine().lowerOnTheRight() else it }
        if (isVertical && line.isNotEmpty() && !quad.continues(line.last().quad)) writeLine()
        line += LineChar(shown, quad)
    }

    /** MuPDF takes the advance of most vertical fonts the wrong way round, which puts a character where the next one is. */
    private fun Quad.inVerticalLine(): Quad {
        val advance = (upperRight.x - upperLeft.x) * direction.x + (upperRight.y - upperLeft.y) * direction.y
        fun mirrored(start: Point, end: Point) = Point(2 * end.x - start.x, 2 * end.y - start.y)
        return if (advance < 0) copy(upperLeft = mirrored(upperLeft, upperRight), lowerLeft = mirrored(lowerLeft, lowerRight)) else this
    }

    /**
     * In vertical writing, lines beside the text, such as an underline, go on its right; MuPDF gives a character there the
     * corners of one turned a quarter clockwise, its lower edge on the left. Mirrored, its lower edge is on the right.
     */
    private fun Quad.lowerOnTheRight(): Quad {
        val alongX = upperRight.x - upperLeft.x
        val alongY = upperRight.y - upperLeft.y
        // Across the line, towards its right as it is read: (alongY, -alongX).
        val lowerSide = (lowerLeft.x - upperLeft.x) * alongY - (lowerLeft.y - upperLeft.y) * alongX
        if (lowerSide >= 0) return this
        return Quad(upperLeft = lowerLeft, upperRight = lowerRight, lowerLeft = upperLeft, lowerRight = upperRight)
    }

    /** Whether this comes right after [last] in a vertical line. */
    private fun Quad.continues(last: Quad): Boolean {
        val size = hypot(upperLeft.x - lowerLeft.x, upperLeft.y - lowerLeft.y)
        return hypot(upperLeft.x - last.upperRight.x, upperLeft.y - last.upperRight.y) < size * MAX_GAP
    }

    private fun writeLine() {
        if (line.isEmpty()) return
        val chars = if (isVertical) line else ReadingOrder.of(line, direction.x, direction.y)
        for (char in chars) layout.append(char.code, char.quad)
        layout.endLine()
        line.clear()
    }

    companion object {
        /** How MuPDF is asked for the text this reads. */
        fun optionsFor(structured: Boolean, asDrawn: Boolean): String =
            (if (structured) STRUCTURED else SEGMENTED) + if (asDrawn) AS_DRAWN else ""

        private const val SEGMENTED = "segment"
        private const val AS_DRAWN = ",ignore-actualtext"

        /** MuPDF segments only pages without structure. */
        private const val STRUCTURED = "structured,segment"
        private const val VERTICAL = 1

        /** Between the characters of a vertical line, as a share of their size. */
        private const val MAX_GAP = 0.5f

        /** What Unicode has for a character that is not known. */
        private const val UNKNOWN = 0xFFFD
    }
}
