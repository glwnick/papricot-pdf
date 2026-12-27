// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.TextLayout
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * A mark for redaction (docs/adr/0080-redaction.md): the [corners] of its parts in the page's own space, four each, and the
 * [color] of what it leaves, 0xRRGGBB.
 */
internal class RedactionMark(val corners: List<Point>, val color: Int) {
    val parts: Int get() = corners.size / PART

    companion object {
        /** How many corners a part has. */
        const val PART = 4
        private const val BLACK = 0

        /** The marks on page [index], as its annotations say; one that says nowhere marks nothing. */
        fun on(document: PDFDocument, index: Int): List<RedactionMark> = buildList {
            document.forEachAnnotation(index) { _, annotation ->
                if (isMark(annotation)) cornersOf(annotation)?.let { add(RedactionMark(it, colorOf(annotation))) }
            }
        }

        fun isMark(annotation: PDFObject): Boolean = annotation.get("Subtype").using { it.isNamed("Redact") }

        /** Has [mark] leave a black area. */
        fun blacken(document: PDFDocument, mark: PDFObject) {
            document.newArray().using { color ->
                repeat(RGB) { color.push(0f) }
                mark.put("IC", color)
            }
        }

        private fun cornersOf(mark: PDFObject): List<Point>? {
            val quads = mark.get("QuadPoints").using { it.numbers() }.orEmpty()
            if (quads.isNotEmpty() && quads.size % (2 * PART) == 0) return quads.chunked(2) { (x, y) -> Point(x, y) }
            val (lower, upper) = mark.get("Rect").using { it.numbers(RECT_NUMBERS) }?.let(::pointsOf) ?: return null
            return listOf(Point(lower.x, upper.y), Point(upper.x, upper.y), Point(lower.x, lower.y), Point(upper.x, lower.y))
        }

        /** The color the mark's area is to be filled with (`/IC`). One without is black, so nobody misses that something was there. */
        private fun colorOf(mark: PDFObject): Int = mark.get("IC").using { it.numbers(RGB) }
            ?.fold(0) { color, part -> (color shl BITS) + Math.round(part.coerceIn(0f, 1f) * LEVELS) } ?: BLACK

        private const val RGB = 3
        private const val BITS = 8
        private const val LEVELS = 255
    }
}

/** What the marks on a page cover of its text. */
internal object MarkedText {
    /**
     * The words under each of [marks] on [page], pieces with something else between them apart. A letter is under a mark if its
     * middle is. Both the letters drawn and the words that stand for them (`/ActualText`) count.
     */
    fun under(marks: List<RedactionMark>, page: PDFPage): List<String> {
        val origin = FitzRect(0f, 0f, 0f, 0f)
        val layouts = listOf(true, false).map { asDrawn ->
            TextLayoutReader(structured = false, { false }, { it.toModel(origin) }, asDrawn).read(page)
        }
        val toPage = page.transform
        return marks.flatMap { mark ->
            val corners = mark.corners.map { corner ->
                with(toPage) { Point(corner.x * a + corner.y * c + e, corner.x * b + corner.y * d + f) }
            }
            layouts.flatMap { piecesIn(it, corners.chunked(RedactionMark.PART)) }.distinct()
        }
    }

    private fun piecesIn(layout: TextLayout, parts: List<List<Point>>): List<String> {
        val pieces = mutableListOf(StringBuilder())
        for (index in 0 until layout.length) {
            val char = layout.text[index]
            val quad = layout.quad(index)
            val middle = Point((quad.upperLeft.x + quad.lowerRight.x) / 2, (quad.upperLeft.y + quad.lowerRight.y) / 2)
            when {
                char.isWhitespace() -> pieces.last().append(' ')
                parts.any { holds(it, middle) } -> pieces.last().append(char)
                pieces.last().isNotBlank() -> pieces += StringBuilder()
            }
        }
        return pieces.map { it.trim().toString() }.filter { it.isNotEmpty() }
    }

    /** Whether [point] is between the four [corners], in whatever order they are: in the triangle of any three. */
    private fun holds(corners: List<Point>, point: Point): Boolean = corners.indices.any { left ->
        val (a, b, c) = corners.filterIndexed { index, _ -> index != left }
        val sides = listOf(side(a, b, point), side(b, c, point), side(c, a, point))
        side(a, b, c) != 0f && (sides.all { it >= 0f } || sides.all { it <= 0f })
    }

    private fun side(a: Point, b: Point, p: Point): Float = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
}
