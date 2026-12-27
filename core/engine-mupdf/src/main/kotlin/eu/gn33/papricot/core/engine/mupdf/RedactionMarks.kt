// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.StructuredText
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import java.util.Date

/**
 * A mark for redaction (docs/adr/0080-redaction.md): the [corners] of its parts in the page's own space, four each, and the
 * [color] of what it leaves, 0xRRGGBB.
 */
internal class RedactionMark(val corners: List<Point>, val color: Int) {
    val parts: Int get() = corners.size / PART

    /**
     * This mark as it is applied to [page]: a part that covers all a reader sees of the page covers all that is drawn beside it
     * too, which other programs could still find.
     */
    fun reachingOver(page: PDFPage): RedactionMark {
        val seen = page.bounds
        val toPage = page.transform
        fun isPast(x: Float, y: Float) = (x <= seen.x0 + EDGE || x >= seen.x1 - EDGE) && (y <= seen.y0 + EDGE || y >= seen.y1 - EDGE)
        return RedactionMark(
            corners.chunked(PART).flatMap { part ->
                val shown = part.map { with(toPage) { Point(it.x * a + it.y * c + e, it.x * b + it.y * d + f) } }
                val isAround = shown.all { isPast(it.x, it.y) } &&
                    shown.maxOf { it.x } > shown.minOf { it.x } + EDGE && shown.maxOf { it.y } > shown.minOf { it.y } + EDGE
                if (isAround) EVERYWHERE else part
            },
            color,
        )
    }

    companion object {
        /** How many corners a part has. */
        const val PART = 4

        /** How near to the page's edge a mark counts as reaching it, in points. */
        private const val EDGE = 0.5f

        /** Farther than any page reaches. */
        private const val FAR = 100_000f
        private val EVERYWHERE = listOf(Point(-FAR, FAR), Point(FAR, FAR), Point(-FAR, -FAR), Point(FAR, -FAR))
        private const val BLACK = 0

        /** The marks on page [index], as its annotations say; one that says nowhere marks nothing. */
        fun on(document: PDFDocument, index: Int): List<RedactionMark> = buildList {
            document.forEachAnnotation(index) { _, annotation ->
                if (isMark(annotation)) cornersOf(annotation)?.let { add(RedactionMark(it, colorOf(annotation))) }
            }
        }

        /** Marks [areas], each with a mark of its own, on the pages [pageAt] loads, inside a journal operation. */
        fun mark(document: PDFDocument, areas: List<DocumentEdit.RedactionArea>, pageAt: (Int) -> PDFPage): List<PageChange> {
            val now = Date()
            return areas.groupBy { it.page }.map { (index, onPage) ->
                val page = pageAt(index.value)
                val annotations = PageAnnotations(page)
                val whole = page.bounds.run { Rect(0f, 0f, x1 - x0, y1 - y0) }
                PageChange(
                    index,
                    onPage.mapNotNull { area ->
                        val quads = area.quads.ifEmpty { listOf(quadOf(whole)) }
                        val content = AnnotationContent(AnnotationKind.Redact, boundsOf(quads), quads = quads)
                        annotations.add(document, content, now).second
                    },
                )
            }
        }

        private fun quadOf(area: Rect) =
            with(area) { Quad(Point(left, top), Point(right, top), Point(left, bottom), Point(right, bottom)) }

        private fun boundsOf(quads: List<Quad>): Rect = quads.map { it.bounds }.reduce { all, one ->
            Rect(minOf(all.left, one.left), minOf(all.top, one.top), maxOf(all.right, one.right), maxOf(all.bottom, one.bottom))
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
        val layouts = layoutsOf(page)
        val toPage = page.transform
        return marks.flatMap { mark ->
            val corners = mark.corners.map { corner ->
                with(toPage) { Point(corner.x * a + corner.y * c + e, corner.x * b + corner.y * d + f) }
            }
            layouts.flatMap { piecesIn(it, corners.chunked(RedactionMark.PART)) }.distinct()
        }
    }

    /** The page's letters as drawn, and as words stand for them if that is something else, which it is on few pages. */
    private fun layoutsOf(page: PDFPage): List<TextLayout> {
        val texts = mutableListOf<StructuredText>()
        try {
            for (asDrawn in listOf(true, false)) texts += page.toStructuredText(TextLayoutReader.optionsFor(structured = false, asDrawn))
            val (drawn, spoken) = texts
            return (if (drawn.asText() == spoken.asText()) listOf(drawn) else texts).map {
                TextLayoutReader(structured = false, { false }, Point(0f, 0f)).read(it)
            }
        } finally {
            texts.forEach { it.destroy() }
        }
    }

    private fun piecesIn(layout: TextLayout, corners: List<List<Point>>): List<String> {
        val parts = corners.map(::Part)
        val pieces = mutableListOf(StringBuilder())
        var hasLetters = false
        for (index in 0 until layout.length) {
            val char = layout.text[index]
            val quad = layout.quad(index)
            val middle = Point((quad.upperLeft.x + quad.lowerRight.x) / 2, (quad.upperLeft.y + quad.lowerRight.y) / 2)
            when {
                char.isWhitespace() -> pieces.last().append(' ')
                parts.any { middle in it } -> {
                    pieces.last().append(char)
                    hasLetters = true
                }
                hasLetters -> {
                    pieces += StringBuilder()
                    hasLetters = false
                }
            }
        }
        return pieces.map { it.trim().toString() }.filter { it.isNotEmpty() }
    }

    /** A part of a mark, between four [corners] in whatever order they are. */
    private class Part(private val corners: List<Point>) {
        private val across = corners.map { it.x }.let { it.min()..it.max() }
        private val down = corners.map { it.y }.let { it.min()..it.max() }

        /** Whether [point] is in it: in the triangle of any three corners. Most of a page's letters are nowhere near. */
        operator fun contains(point: Point): Boolean = point.x in across && point.y in down && corners.indices.any { left ->
            val (a, b, c) = corners.filterIndexed { index, _ -> index != left }
            val sides = listOf(side(a, b, point), side(b, c, point), side(c, a, point))
            side(a, b, c) != 0f && (sides.all { it >= 0f } || sides.all { it <= 0f })
        }
    }

    private fun side(a: Point, b: Point, p: Point): Float = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
}
