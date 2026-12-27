// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.StructuredText
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad

/**
 * The app's own native function for the letters of a page (page_letters.c in :third_party:mupdf-android,
 * docs/adr/0082-tool-performance.md): all at once, where MuPDF's binding calls back for each.
 */
internal object NativeLetters {
    private const val LINE = -1
    private const val DIRECTION = 2
    private const val PLACE = 8

    /** Reads the first [most] letters of [text], line by line. */
    fun walk(text: StructuredText, most: Int, reader: Reader) {
        val (codes, places) = checkNotNull(read(text, most)) { "No memory for a page's letters" }
        if (codes !is IntArray || places !is FloatArray) return
        var at = 0
        for (code in codes) {
            if (code <= LINE) {
                reader.beginLine(LINE - code, Point(places[at], places[at + 1]))
                at += DIRECTION
            } else {
                reader.letter(code, places, at)
                at += PLACE
            }
        }
    }

    /** What is told of a page's letters. */
    interface Reader {
        /** A line starts, written as [mode] says (1 is from top to bottom), going [direction]. */
        fun beginLine(mode: Int, direction: Point)

        /** The code point [code] is next, with its corners in [places] from [at]. */
        fun letter(code: Int, places: FloatArray, at: Int)
    }

    /** Whether the place in [places] from [at] is one: a file can put a letter nowhere. */
    fun isSomewhere(places: FloatArray, at: Int): Boolean = (at until at + PLACE).all { places[it].isFinite() }

    /** The corners in [places] from [at], [left] and [top] taken off. */
    fun quad(places: FloatArray, at: Int, left: Float, top: Float): Quad {
        fun corner(index: Int) = Point(places[at + 2 * index] - left, places[at + 2 * index + 1] - top)
        return Quad(corner(0), corner(1), corner(2), corner(2 + 1))
    }

    private external fun read(text: StructuredText, most: Int): Array<Any?>?
}
