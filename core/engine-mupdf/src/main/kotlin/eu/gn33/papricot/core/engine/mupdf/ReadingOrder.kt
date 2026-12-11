// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.model.Quad
import kotlin.math.abs

/**
 * Puts the characters of a line into the order people read them in, where some of it is read from right to left.
 *
 * Files place letters, in any order, and most place them from left to right whatever the language. MuPDF turns each piece from
 * right to left around, but leaves the pieces in the order of their places, so a Hebrew sentence with a number in it reads
 * from its middle. So the places alone decide here: the characters are sorted from left to right, and
 * [WrittenOrder] tells in which order they were written.
 */
internal object ReadingOrder {
    /** [line] in reading order, the areas of characters read from right to left reversed. [dirX] and [dirY] are where it goes. */
    fun of(line: List<LineChar>, dirX: Float, dirY: Float): List<LineChar> {
        if (line.none { it.isRightToLeft }) return line.toList()
        val visual = clusters(line, dirX, dirY).sortedBy { it.middle }
        val isMostlyRightToLeft = line.count { it.isRightToLeft } >= line.count { it.isLeftToRight }
        val logical = WrittenOrder(visual.map { it.base.code }).indices(isMostlyRightToLeft).map { visual[it] }
        val written = logical.flatMapIndexed { index, cluster ->
            val isReversed = when {
                cluster.base.isRightToLeft -> true
                cluster.base.isLeftToRight || cluster.base.isDigit -> false
                // Between letters, the way the reading goes there.
                index > 0 -> logical[index - 1].middle > cluster.middle
                else -> logical.size > 1 && logical[1].middle < cluster.middle
            }
            if (isReversed) cluster.chars.map { LineChar(it.code, it.quad.reversed()) } else cluster.chars
        }
        return bracketsAsWritten(written) { quad ->
            (quad.upperRight.x - quad.upperLeft.x) * dirX + (quad.upperRight.y - quad.upperLeft.y) * dirY < 0
        }
    }

    /**
     * Brackets from right to left have the other one's shape, and files tell either what was written or what is shown. Written
     * brackets open before they close, so [line] has what is shown if its first one closes and a later one opens.
     * [isReversed] tells from its area whether a character is read against the line.
     */
    private fun bracketsAsWritten(line: List<LineChar>, isReversed: (Quad) -> Boolean): List<LineChar> {
        val brackets = line.filter { isReversed(it.quad) && it.code in OTHER_BRACKET }
        val isShown = brackets.isNotEmpty() && brackets.first().code in CLOSING && brackets.any { it.code !in CLOSING }
        if (!isShown) return line
        return line.map { if (isReversed(it.quad)) LineChar(OTHER_BRACKET[it.code] ?: it.code, it.quad) else it }
    }

    /** A character with an area of its own, the ones that belong to it, and how far along the line its middle is. */
    private class Cluster(val base: LineChar, val middle: Float) {
        val chars = mutableListOf(base)
    }

    /** Accents, vowel points and the later letters of ligatures go with the character whose place they share. */
    private fun clusters(line: List<LineChar>, dirX: Float, dirY: Float): List<Cluster> {
        fun LineChar.start() = quad.lowerLeft.x * dirX + quad.lowerLeft.y * dirY
        fun LineChar.end() = quad.lowerRight.x * dirX + quad.lowerRight.y * dirY
        val (parts, bases) = line.withIndex().partition { (_, char) -> char.isMark || abs(char.end() - char.start()) < NO_WIDTH }
        if (bases.isEmpty()) return line.map { Cluster(it, it.start()) }
        val clusters = bases.map { (_, char) -> Cluster(char, (char.start() + char.end()) / 2) }
        for ((index, part) in parts) {
            val owner = if (part.isMark) {
                val middle = (part.start() + part.end()) / 2
                clusters.minBy { abs(it.middle - middle) }
            } else {
                // At the end of the glyph it is a part of, whose neighbor in the line that is.
                val place = part.start()
                clusters.withIndex().minBy { (at, cluster) ->
                    abs(cluster.base.end() - place) + abs(bases[at].index - index) * NEIGHBOR
                }.value
            }
            owner.chars += part
        }
        return clusters
    }

    private val LineChar.directionality: Byte get() = Character.getDirectionality(code)

    private val LineChar.isRightToLeft: Boolean
        get() = directionality == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            directionality == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC

    private val LineChar.isLeftToRight: Boolean get() = directionality == Character.DIRECTIONALITY_LEFT_TO_RIGHT

    private val LineChar.isDigit: Boolean
        get() = directionality == Character.DIRECTIONALITY_EUROPEAN_NUMBER || directionality == Character.DIRECTIONALITY_ARABIC_NUMBER

    private val LineChar.isMark: Boolean get() = directionality == Character.DIRECTIONALITY_NONSPACING_MARK

    private val BRACKETS = listOf("()", "[]", "{}", "<>", "«»", "‹›")
    private val CLOSING = BRACKETS.map { it[1].code }.toSet()
    private val OTHER_BRACKET = BRACKETS.flatMap { listOf(it[0].code to it[1].code, it[1].code to it[0].code) }.toMap()

    /** In points. */
    private const val NO_WIDTH = 0.01f

    /** Among glyphs that end at the same place, the one next to it in the line counts as nearer. */
    private const val NEIGHBOR = 0.001f
}
