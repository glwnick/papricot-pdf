// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.Rect

/** Text boxes as the fake engine lays them out: every character as wide, as a real engine fits them otherwise. */
internal object FakeTextBoxes {
    /**
     * A text box's box fitted to its text as a real engine fits it, with every character [CHARACTER_EMS] of the size
     * wide: as high as its lines from the top, as wide as its longest line but at most as its bounds, inside a
     * border and as much again of padding, on the side its text starts.
     */
    fun fitted(content: AnnotationContent): Rect {
        val size = content.fontSize
        val inset = 2 * content.borderWidth
        val widest = (content.bounds.width - 3 * inset).coerceAtLeast(size)
        val lines = linesOf(content.text, size, widest)
        val width = widthOf(lines, size).coerceIn(size, widest) + 3 * inset
        val height = lines.size * size * LINE_EMS + 2 * inset
        val left = if (startsRightToLeft(content.text)) content.bounds.right - width else content.bounds.left
        return Rect(left, content.bounds.top, left + width, content.bounds.top + height)
    }

    /** [text], [size] points high, broken into lines at most [widest] points wide. */
    fun linesOf(text: String, size: Float, widest: Float): List<String> {
        val perLine = (widest / (size * CHARACTER_EMS)).toInt().coerceAtLeast(1)
        return text.split('\n').flatMap { line -> wrapped(line, perLine) }
    }

    /** How wide the longest of [lines] is, and a little more. */
    fun widthOf(lines: List<String>, size: Float): Float = (lines.maxOfOrNull { it.length } ?: 0) * size * CHARACTER_EMS + size / 4

    /** [line] broken at spaces into lines of at most [perLine] characters, and within words longer than that. */
    private fun wrapped(line: String, perLine: Int): List<String> {
        val lines = mutableListOf<String>()
        var current = ""
        for (word in line.split(' ')) {
            val joined = if (current.isEmpty()) word else "$current $word"
            if (joined.length <= perLine) {
                current = joined
            } else {
                if (current.isNotEmpty()) lines += current
                current = word
                while (current.length > perLine) {
                    lines += current.take(perLine)
                    current = current.drop(perLine)
                }
            }
        }
        lines += current
        return lines
    }

    fun startsRightToLeft(text: String): Boolean = text.firstNotNullOfOrNull { c ->
        when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> false
            else -> null
        }
    } ?: false

    /** How wide the fake takes a character, and how high a line, in ems of the text's size. */
    private const val CHARACTER_EMS = 0.5f
    private const val LINE_EMS = 1.2f
}
