// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredTextWalker
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.TextLayout
import kotlin.math.hypot
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Quad as FitzQuad
import com.artifex.mupdf.fitz.Rect as FitzRect

/** A character of a line, a code point, and where it is, in points from the page's top left. */
internal class LineChar(val code: Int, val quad: Quad)

/**
 * Reads a page's text with the place of each character (ADR 0023), until it is [aborted]. A tagged page is read in the order
 * of its structure tree if it is [structured] (ADR 0024), which its author gave it for screen readers; other pages column by
 * column, as for text blocks. [toModel] turns MuPDF's places into the page's.
 */
internal class TextLayoutReader(
    private val structured: Boolean,
    private val aborted: () -> Boolean,
    private val toModel: (FitzQuad) -> Quad,
    /** Whether to read the letters as drawn, rather than the words that stand for them. */
    private val asDrawn: Boolean = false,
) : StructuredTextWalker {
    private val layout = TextLayout.Builder()
    private val line = mutableListOf<LineChar>()
    private var isVertical = false
    private var direction = FitzPoint(1f, 0f)

    fun read(page: Page): TextLayout {
        val text = page.toStructuredText((if (structured) STRUCTURED else SEGMENTED) + if (asDrawn) AS_DRAWN else "")
        try {
            text.walk(this)
            writeLine()
        } finally {
            text.destroy()
        }
        return layout.build()
    }

    override fun beginLine(bbox: FitzRect?, wmode: Int, dir: FitzPoint) {
        // MuPDF makes a line of every character of a vertical one, which are joined again here.
        if (!isVertical || wmode != VERTICAL) writeLine()
        isVertical = wmode == VERTICAL
        direction = dir
    }

    override fun onChar(c: Int, origin: FitzPoint?, font: Font?, size: Float, q: FitzQuad, argb: Int, flags: Int, bidi: Int) {
        // A file can put a character nowhere.
        if (layout.isFull || aborted() || !q.isFinite()) return
        val code = when {
            !Character.isValidCodePoint(c) || Character.getType(c) == Character.SURROGATE.toInt() -> UNKNOWN
            Character.isWhitespace(c) || Character.isISOControl(c) -> ' '.code
            else -> c
        }
        val quad = toModel(q).let { if (isVertical) it.inVerticalLine().lowerOnTheRight() else it }
        if (isVertical && line.isNotEmpty() && !quad.continues(line.last().quad)) writeLine()
        line += LineChar(code, quad)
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

    override fun endLine() {
        if (!isVertical) writeLine()
    }

    private fun writeLine() {
        if (line.isEmpty()) return
        val chars = if (isVertical) line else ReadingOrder.of(line, direction.x, direction.y)
        for (char in chars) layout.append(char.code, char.quad)
        layout.endLine()
        line.clear()
    }

    private fun FitzQuad.isFinite() = listOf(ul_x, ul_y, ur_x, ur_y, ll_x, ll_y, lr_x, lr_y).all { it.isFinite() }

    override fun beginTextBlock(bbox: FitzRect?, flags: Int) = Unit

    override fun endTextBlock() = Unit

    override fun onImageBlock(bbox: FitzRect?, transform: Matrix?, image: Image?) = Unit

    override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit

    override fun endStruct() = Unit

    override fun onVector(bbox: FitzRect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit

    private companion object {
        const val SEGMENTED = "segment"
        const val AS_DRAWN = ",ignore-actualtext"

        /** MuPDF segments only pages without structure. */
        const val STRUCTURED = "structured,segment"
        const val VERTICAL = 1

        /** Between the characters of a vertical line, as a share of their size. */
        const val MAX_GAP = 0.5f

        /** What Unicode has for a character that is not known. */
        const val UNKNOWN = 0xFFFD
    }
}
