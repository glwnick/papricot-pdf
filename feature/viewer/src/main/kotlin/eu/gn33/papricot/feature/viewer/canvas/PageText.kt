// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import java.text.BreakIterator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The text of a page for selecting it (ADR 0023): which place in it a point on the page means, and where a part of it is.
 * Places are offsets into [text], between its characters. Points are in points from the page's top left.
 */
class PageText(private val layout: TextLayout) {
    val text: String get() = layout.text

    private val lines: List<Line>
    private val blocks: List<Block>

    init {
        var start = 0
        lines = text.split(LINE_END).mapNotNull { line -> lineOf(start, start + line.length).also { start += line.length + 1 } }
        val joined = mutableListOf<Block>()
        for (line in lines) {
            val last = joined.lastOrNull()
            if (last != null && line.follows(last.lines.last())) last.lines += line else joined += Block(mutableListOf(line))
        }
        blocks = joined
    }

    /** Its blocks, such as paragraphs, in reading order, each to read as one piece (ADR 0024). */
    fun passages(): List<Passage> = blocks.map { block -> Passage.of(text, block.lines.map { it.start until it.end }, block.bounds) }

    /** The place nearest to [point]: in the lines nearest to it, the one at its height, and in that, the nearest end of a letter. */
    fun offsetAt(point: Point): Int {
        val line = lineAt(point) ?: return 0
        val along = line.along(point)
        val nearest = line.letters().minByOrNull { it.distance(along) } ?: return line.start
        val isBefore = abs(along - nearest.from) < abs(along - nearest.to)
        return wholeLetterAt(if (isBefore) nearest.index else line.endOfShape(nearest.index), isBefore)
    }

    /** The word at [point], or within [reach] of it; null if there is none. */
    fun wordAt(point: Point, reach: Float): IntRange? {
        val line = lineAt(point)?.takeIf { it.distance(point) <= reach } ?: return null
        val along = line.along(point)
        val letter = line.letters().filter { !text[it.index].isWhitespace() }.minByOrNull { it.distance(along) }
        return letter?.takeIf { it.distance(along) <= reach }?.let { wordAround(it.index) }
    }

    /** The word, the mark or the space that the character at [index] belongs to; by dictionaries in languages without spaces. */
    fun wordAround(index: Int): IntRange {
        if (text.isEmpty()) return IntRange.EMPTY
        val at = index.coerceIn(0, text.lastIndex)
        val words = BreakIterator.getWordInstance().also { it.setText(text) }
        val end = words.following(at)
        return words.previous() until end
    }

    /** The areas of the characters from [start] until [end], one for each piece of a line, all as high as their line. */
    fun areas(start: Int, end: Int): List<Quad> = lines.filter { it.start < end && it.end > start }.flatMap { line ->
        val pieces = mutableListOf<ClosedFloatingPointRange<Float>>()
        val selected = line.letters().filter { it.index in start until end }.map { min(it.from, it.to)..max(it.from, it.to) }
        for (letter in selected.sortedBy { it.start }) {
            val last = pieces.lastOrNull()
            if (last != null && letter.start - last.endInclusive < line.height * MAX_GAP) {
                pieces[pieces.lastIndex] = last.start..max(last.endInclusive, letter.endInclusive)
            } else {
                pieces += letter
            }
        }
        pieces.map(line::quad)
    }

    /**
     * The edge of a letter where a part of the text from or up to [offset] starts or, with [isEnd], ends, from its top to its
     * bottom; null on a page without text.
     */
    fun edgeAt(offset: Int, isEnd: Boolean): TextEdge? {
        val selected = if (isEnd) {
            lines.asReversed().asSequence().filter { it.start < offset }.firstNotNullOfOrNull { line ->
                line.letters().lastOrNull { it.index < offset }?.run { line.edge(to, from, isEnd = true) }
            }
        } else {
            lines.asSequence().filter { it.end > offset }.firstNotNullOfOrNull { line ->
                line.letters().firstOrNull { it.index >= offset }?.run { line.edge(from, to, isEnd = false) }
            }
        }
        // At the very start of the page nothing before it is selected, and at its end nothing after it.
        return selected ?: if (isEnd) {
            lines.firstOrNull()?.run { letters().first().let { edge(it.from, it.to, isEnd = true) } }
        } else {
            lines.lastOrNull()?.run { letters().last().let { edge(it.to, it.from, isEnd = false) } }
        }
    }

    /**
     * The place a [step] from [offset], [forward] or back, as the arrow keys move in text: past the next letter, to the end of
     * the next word or the start of the last one, or to the same place in the next or last line. Null past the page's end.
     */
    fun step(offset: Int, step: TextStep, forward: Boolean): Int? {
        val at = offset.coerceIn(0, text.length)
        val found = when (step) {
            TextStep.Letter -> {
                val letters = BreakIterator.getCharacterInstance().also { it.setText(text) }
                if (forward) letters.following(at) else letters.preceding(at)
            }
            TextStep.Word -> wordStep(at, forward)
            TextStep.Line -> lineStep(at, forward)
        }
        return found.takeIf { it != BreakIterator.DONE }
    }

    private fun wordStep(offset: Int, forward: Boolean): Int {
        val words = BreakIterator.getWordInstance().also { it.setText(text) }
        // Over the spaces and marks between words, to the end of the next word or the start of the last one.
        val isWordEdge = { at: Int -> (if (forward) text.getOrNull(at - 1) else text.getOrNull(at))?.isLetterOrDigit() == true }
        val isAtEnd = if (forward) offset == text.length else offset == 0
        var at = when {
            isAtEnd -> BreakIterator.DONE
            forward -> words.following(offset)
            else -> words.preceding(offset)
        }
        while (at != BreakIterator.DONE && !isWordEdge(at)) at = if (forward) words.next() else words.previous()
        return at
    }

    /**
     * The place a line [step] from [offset] on the page of [from] enters this one: in its first line, or its last one if not
     * [forward], the nearest to the place along the line that [offset] is at. Null on a page without letters.
     */
    fun lineEntry(forward: Boolean, from: PageText, offset: Int): Int? {
        val line = (if (forward) lines.firstOrNull() else lines.lastOrNull()) ?: return null
        return line.placeNear(from.lineIndexAt(offset)?.let { from.lines[it].alongAt(offset) })
    }

    private fun lineIndexAt(offset: Int): Int? {
        if (lines.isEmpty()) return null
        return lines.indexOfFirst { offset <= it.end }.takeIf { it >= 0 } ?: lines.lastIndex
    }

    private fun lineStep(offset: Int, forward: Boolean): Int {
        val index = lineIndexAt(offset) ?: return BreakIterator.DONE
        val target = lines.getOrNull(if (forward) index + 1 else index - 1) ?: return BreakIterator.DONE
        return target.placeNear(lines[index].alongAt(offset))
    }

    /** [offset], moved out of the middle of a letter: an accent, or a character that takes two places. */
    private fun wholeLetterAt(offset: Int, back: Boolean): Int {
        val letters = BreakIterator.getCharacterInstance().also { it.setText(text) }
        return when {
            offset <= 0 || offset >= text.length || letters.isBoundary(offset) -> offset
            back -> letters.preceding(offset)
            else -> letters.following(offset)
        }
    }

    private fun lineAt(point: Point): Line? {
        val block = blocks.minByOrNull { it.bounds.distance(point) } ?: return null
        return block.lines.minWithOrNull(compareBy({ it.distanceAcross(point) }, { abs(it.middle - it.across(point)) }))
    }

    /** Null for a line without any letter that can be seen. */
    private fun lineOf(start: Int, end: Int): Line? {
        val quads = (start until end).map(layout::quad)
        // All letters of a line go along the same axis; the widest one tells it best.
        val axis = quads.maxByOrNull { it.width }?.takeIf { it.width > 0 } ?: return null
        val directionX = (axis.upperRight.x - axis.upperLeft.x) / axis.width
        val directionY = (axis.upperRight.y - axis.upperLeft.y) / axis.width
        // Across the axis, the side the letters have their upper edges on: in a line from right to left, the one that
        // comes first across a line from left to right is their lower one.
        val upperFirst = (axis.lowerLeft.x - axis.upperLeft.x) * -directionY + (axis.lowerLeft.y - axis.upperLeft.y) * directionX > 0
        return Line(start, end, directionX, directionY, upperFirst, quads)
    }

    /** Some lines that follow each other, such as a paragraph. */
    private class Block(val lines: MutableList<Line>) {
        val bounds: Rect by lazy(LazyThreadSafetyMode.NONE) {
            lines.map { it.bounds }.reduce(::union)
        }
    }

    /** A letter with a width: where it starts and ends along its line. Its accents, and the rest of a ligature, have none. */
    private class Letter(val index: Int, val from: Float, val to: Float) {
        fun distance(along: Float): Float = max(0f, max(min(from, to) - along, along - max(from, to)))
    }

    /**
     * The characters from [start] until [end], along ([directionX], [directionY]), one unit long, whose upper edges are on
     * the side that comes first across the line if [upperFirst].
     */
    private inner class Line(
        val start: Int,
        val end: Int,
        private val directionX: Float,
        private val directionY: Float,
        private val upperFirst: Boolean,
        quads: List<Quad>,
    ) {
        private val acrossOfCorners = quads.flatMap { listOf(across(it.upperLeft), across(it.lowerLeft)) }
        private val top = acrossOfCorners.min()
        private val bottom = acrossOfCorners.max()
        private val alongOfCorners = quads.flatMap { listOf(along(it.lowerLeft), along(it.lowerRight)) }
        private val from = alongOfCorners.min()
        private val to = alongOfCorners.max()
        val height: Float get() = bottom - top
        val middle: Float get() = (top + bottom) / 2
        val bounds: Rect = quad(from..to).bounds

        fun along(point: Point): Float = point.x * directionX + point.y * directionY

        fun across(point: Point): Float = point.y * directionX - point.x * directionY

        private fun point(along: Float, across: Float) =
            Point(along * directionX - across * directionY, along * directionY + across * directionX)

        /** The area of [piece] of the line, with its edges where its letters have theirs. */
        fun quad(piece: ClosedFloatingPointRange<Float>): Quad {
            val (upper, lower) = if (upperFirst) top to bottom else bottom to top
            return Quad(
                upperLeft = point(piece.start, upper),
                upperRight = point(piece.endInclusive, upper),
                lowerLeft = point(piece.start, lower),
                lowerRight = point(piece.endInclusive, lower),
            )
        }

        /** The edge at [along] of a letter that has its other one at [other], as the one where the selection starts or ends. */
        fun edge(along: Float, other: Float, isEnd: Boolean): TextEdge {
            val ends = listOf(point(along, top), point(along, bottom))
            if (abs(directionX) >= abs(directionY)) {
                return TextEdge(ends.minBy { it.y }, ends.maxBy { it.y }, isOnRight = (along - other) * directionX > 0)
            }
            // Across a vertical line, the start has its handle at the right and the end at the left, so they are never in one place.
            val (left, right) = ends.sortedBy { it.x }
            return if (isEnd) TextEdge(right, left, isOnRight = false) else TextEdge(left, right, isOnRight = true)
        }

        fun letters(): List<Letter> = (start until end).mapNotNull { index ->
            val quad = layout.quad(index)
            Letter(index, along(quad.lowerLeft), along(quad.lowerRight)).takeIf { it.from != it.to }
        }

        /** Where along the line [offset] is: the end of the letter before it, or the start of the first. */
        fun alongAt(offset: Int): Float? = letters().let { all -> all.lastOrNull { it.index < offset }?.to ?: all.firstOrNull()?.from }

        /** The place nearest to [along]: the start or the end of a letter, or the line's start if [along] is null. */
        fun placeNear(along: Float?): Int {
            along ?: return start
            val letter = letters().minByOrNull { minOf(abs(it.from - along), abs(it.to - along)) } ?: return start
            return if (abs(letter.from - along) <= abs(letter.to - along)) letter.index else endOfShape(letter.index)
        }

        /** The end of the letter at [index] with what is in its shape: the other letters of a ligature, which have no width. */
        fun endOfShape(index: Int): Int = (index + 1 until end).firstOrNull { layout.quad(it).width > 0 } ?: end

        fun distanceAcross(point: Point): Float = across(point).let { max(0f, max(top - it, it - bottom)) }

        fun distance(point: Point): Float = hypot(distanceAcross(point), along(point).let { max(0f, max(from - it, it - to)) })

        /** Whether this is the next line after [last], close to it and above or below it. */
        fun follows(last: Line): Boolean {
            val isParallel = abs(directionX * last.directionX + directionY * last.directionY) > PARALLEL
            // Lines from right to left and from left to right go along the same axis, backwards.
            val gap = bounds.distance(last.bounds)
            val (overlapFrom, overlapTo) = if (abs(directionX) >= abs(directionY)) {
                max(bounds.left, last.bounds.left) to min(bounds.right, last.bounds.right)
            } else {
                max(bounds.top, last.bounds.top) to min(bounds.bottom, last.bounds.bottom)
            }
            return isParallel && gap < max(height, last.height) && overlapFrom < overlapTo
        }
    }

    private companion object {
        const val LINE_END = '\n'
        const val PARALLEL = 0.99f

        /** Between the letters of one piece of a line, as a share of its height. */
        const val MAX_GAP = 0.3f

        val Quad.width: Float get() = hypot(upperRight.x - upperLeft.x, upperRight.y - upperLeft.y)

        fun union(a: Rect, b: Rect) = Rect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))

        fun Rect.distance(point: Point): Float = distance(Rect(point.x, point.y, point.x, point.y))

        fun Rect.distance(other: Rect): Float =
            hypot(max(0f, max(left - other.right, other.left - right)), max(0f, max(top - other.bottom, other.top - bottom)))
    }
}

/** How far an arrow key moves in text. */
enum class TextStep { Letter, Word, Line }

/**
 * An edge of a selected letter, from its [top] to its [bottom] on the page, where its handle is, and whether that goes to the
 * right ([isOnRight]), which is away from the letter.
 */
data class TextEdge(val top: Point, val bottom: Point, val isOnRight: Boolean) {
    val middle: Point get() = Point((top.x + bottom.x) / 2, (top.y + bottom.y) / 2)

    val bounds: Rect get() = Rect(min(top.x, bottom.x), min(top.y, bottom.y), max(top.x, bottom.x), max(top.y, bottom.y))
}
