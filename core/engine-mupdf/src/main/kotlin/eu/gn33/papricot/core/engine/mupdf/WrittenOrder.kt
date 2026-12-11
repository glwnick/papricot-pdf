// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

/**
 * The order in which the characters of a line were written, from the order in which they are shown, from left to right: the
 * Unicode bidirectional algorithm backwards. Where several orders are shown the same, it is the one that reads most naturally.
 * Android has this in ICU only since Android 10.
 */
internal class WrittenOrder(private val shown: List<Int>) {
    private val classes = shown.map(Character::getDirectionality)
    private val kinds = shown.indices.map(::kindAt)

    private enum class Kind { RightToLeft, LeftToRight, Digit, Neutral }

    /** The index in what is shown of each character as written, in a paragraph that is [rightToLeft] or not. */
    fun indices(rightToLeft: Boolean): List<Int> = if (rightToLeft) inRightToLeft() else inLeftToRight()

    /** From the right, except for words and numbers that go to the right. */
    private fun inRightToLeft(): List<Int> {
        val parts = mutableListOf<List<Int>>()
        var at = 0
        while (at < shown.size) {
            val end = if (kinds[at] == Kind.Neutral || kinds[at] == Kind.RightToLeft) at else endOfSpan(at, Kind.RightToLeft)
            val span = (at..end).toList()
            if (span.any { kinds[it] == Kind.LeftToRight }) parts += span else parts += numbersApart(span)
            at = end + 1
        }
        return parts.asReversed().flatten()
    }

    /** From the left, except for passages that go to the left. */
    private fun inLeftToRight(): List<Int> {
        val written = mutableListOf<Int>()
        var at = 0
        while (at < shown.size) {
            if (kinds[at] == Kind.RightToLeft) {
                val end = (at..endOfSpan(at, Kind.LeftToRight)).last { kinds[it] == Kind.RightToLeft }
                written += numbersApart((at..end).toList()).asReversed().flatten()
                at = end + 1
            } else {
                written += at++
            }
        }
        return written
    }

    /** The last character from [start] on before one of [other] kind, less what is neutral at the end. */
    private fun endOfSpan(start: Int, other: Kind): Int {
        val end = (start until shown.size).firstOrNull { kinds[it] == other } ?: shown.size
        return (start until end).last { kinds[it] != Kind.Neutral }
    }

    /** [span] in pieces that each go to the right: the numbers in it, with what is written in and around them, and the rest. */
    private fun numbersApart(span: List<Int>): List<List<Int>> {
        val pieces = mutableListOf<MutableList<Int>>()
        for (index in span) {
            val last = pieces.lastOrNull()
            if (last != null && isOneNumber(last.last(), index)) last += index else pieces += mutableListOf(index)
        }
        return pieces
    }

    private fun isOneNumber(before: Int, after: Int): Boolean = isInNumber(before) && isInNumber(after)

    private fun isInNumber(index: Int): Boolean = kinds[index] == Kind.Digit || isSeparator(index)

    /** A point, a comma, or except after Arabic, a dash, between digits. */
    private fun isSeparator(index: Int): Boolean {
        val joins = classes[index] == Character.DIRECTIONALITY_COMMON_NUMBER_SEPARATOR ||
            classes[index] == Character.DIRECTIONALITY_EUROPEAN_NUMBER_SEPARATOR && !isAfterArabic(index)
        return joins && classes.getOrNull(index - 1) in DIGITS && classes.getOrNull(index + 1) in DIGITS
    }

    /** Whether the letter before [index] as written, which numbers have on their right, is Arabic. */
    private fun isAfterArabic(index: Int): Boolean =
        (index until shown.size).firstOrNull {
            classes[it] in LETTERS
        }?.let { classes[it] == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } == true

    private fun kindAt(index: Int): Kind = when (classes[index]) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> Kind.RightToLeft
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> Kind.LeftToRight
        in DIGITS -> Kind.Digit
        SIGN -> if (isBesideNumber(index)) Kind.Digit else Kind.Neutral
        else -> Kind.Neutral
    }

    /** Whether the percent or currency sign at [index] goes with a number, as it does except after Arabic. */
    private fun isBesideNumber(index: Int): Boolean {
        val before = (index downTo 0).firstOrNull { classes[it] != SIGN }
        val after = (index until shown.size).firstOrNull { classes[it] != SIGN }
        return !isAfterArabic(index) && listOfNotNull(before, after).any { classes[it] in DIGITS }
    }

    private companion object {
        const val SIGN = Character.DIRECTIONALITY_EUROPEAN_NUMBER_TERMINATOR
        val LETTERS = setOf(
            Character.DIRECTIONALITY_LEFT_TO_RIGHT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
        )
        val DIGITS = setOf(Character.DIRECTIONALITY_EUROPEAN_NUMBER, Character.DIRECTIONALITY_ARABIC_NUMBER)
    }
}
