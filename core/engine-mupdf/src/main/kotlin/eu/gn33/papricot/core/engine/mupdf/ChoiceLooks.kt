// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.model.ChoiceOption
import java.util.Locale
import kotlin.math.floor

/**
 * How combo and list boxes show what is chosen (docs/adr/0051-choices-and-dates.md), where MuPDF's appearances fall short:
 * a combo box shows the text of its choice, not the value it sets ([shownOf]), and a list box marks the rows chosen, in
 * Acrobat's color for them, behind MuPDF's text ([highlighted]). Rows are where MuPDF writes a list's options
 * (`pdf-appearance.c`: several lines from [ListRows.topIndex], `layout_variable_text`), each option on one line.
 */
internal object ChoiceLooks {
    /** The color Acrobat and pdf.js mark a chosen row of a list box with. */
    private const val HIGHLIGHT = "0.600006 0.756866 0.854904 rg"

    /** Where MuPDF's appearance of a field clips to the inside of its border; the rows are drawn there. */
    private const val CLIP = "W\nn\n"

    /** The operator drawing the area [mark] (x0, y0, x1, y1). */
    private fun rectangleOf(mark: FloatArray): String {
        val (x0, y0, x1) = mark
        val y1 = mark.last()
        return String.format(Locale.ROOT, "%.3f %.3f %.3f %.3f re\n", x0, y0, x1 - x0, y1 - y0)
    }

    /** The text [value] shows in a combo box with [options]: its option's text, or the value itself when typed in. */
    fun shownOf(options: List<ChoiceOption>, value: String): String = options.firstOrNull { it.value == value }?.shown ?: value

    /**
     * MuPDF's appearance [content] of a list box with [rows], with the rows of the options at [chosen] (indices into the
     * options) marked behind the text, inside the clip; [content] as it is when nothing chosen is shown.
     */
    fun highlighted(content: ByteArray, rows: ListRows, chosen: List<Int>): ByteArray {
        val marks = chosen.mapNotNull(rows::areaOf)
        if (marks.isEmpty()) return content
        val text = String(content, Charsets.ISO_8859_1)
        val clip = text.indexOf(CLIP)
        if (clip < 0) return content
        val at = clip + CLIP.length
        val drawn = buildString {
            append("q\n").append(HIGHLIGHT).append('\n')
            for (mark in marks) append(rectangleOf(mark))
            append("f\nQ\n")
        }
        return (text.substring(0, at) + drawn + text.substring(at)).toByteArray(Charsets.ISO_8859_1)
    }
}

/**
 * The rows of a list box whose appearance is [width] by [height] (its form's box, turned as its text is), inside a border
 * [border] wide, its options [fontSize] high (0 for MuPDF's 12), from the option [topIndex] at the top.
 */
internal class ListRows(
    private val width: Float,
    private val height: Float,
    private val border: Float,
    fontSize: Float,
    val topIndex: Int,
) {
    private val size = if (fontSize > 0f) fontSize else AUTO_SIZE
    private val padding = 2 * border
    private val inner = height - 2 * padding
    private val lineHeight = LEADING * size

    /** From the top of the room inside the padding to the first baseline, kept inside as MuPDF keeps it. */
    private val baseline = (LEADING * size).let { if (it + DESCENT * size > inner) inner - DESCENT * size else it }
    private val firstBaseline = padding + inner - baseline

    /** How many rows show whole enough to read: those whose descent stays above the padding; at least one. */
    val shown: Int = (floor((firstBaseline - DESCENT * size - padding) / lineHeight).toInt() + 1).coerceAtLeast(1)

    /**
     * The area of the row of option [index], as x0, y0, x1, y1 in the appearance's space (y up), across the room inside
     * the border and centered on its text; null for a row above the top or below the box.
     */
    fun areaOf(index: Int): FloatArray? {
        val row = index - topIndex
        if (row < 0) return null
        val center = firstBaseline - row * lineHeight + MIDDLE * size
        val bottom = center - lineHeight / 2
        if (bottom >= height - border || center + lineHeight / 2 <= border) return null
        return floatArrayOf(border, bottom, width - border, center + lineHeight / 2)
    }

    /** The top index that shows [index], the first option chosen: as it is if it shows it, else as near as fills the rows. */
    fun topShowing(index: Int, options: Int): Int = when {
        index < 0 || index in topIndex until topIndex + shown -> topIndex
        else -> index.coerceAtMost((options - shown).coerceAtLeast(0))
    }

    private companion object {
        /** MuPDF's size for a field's text as large as fits, on several lines, and its line height then, in sizes. */
        const val AUTO_SIZE = 12f
        const val LEADING = 1.116f

        /** How far below the baseline MuPDF keeps room for descenders, and the middle of a line's letters above it. */
        const val DESCENT = 0.2f
        const val MIDDLE = 0.3f
    }
}
