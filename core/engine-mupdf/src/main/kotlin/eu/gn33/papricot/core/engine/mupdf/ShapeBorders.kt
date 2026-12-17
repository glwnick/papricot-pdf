// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Gives a square or circle annotation a difference between its rectangle and its shape (`/RD`) of at least half its
 * [borderWidth] on each side, as MuPDF does when it draws one, before its rectangle is set from the shape: MuPDF sets the
 * rectangle around the shape by the difference it has then, and raising it later, when it draws, would move the shape
 * half a border inward (a file's square without `/RD`). Called under the document lock.
 */
internal fun PDFAnnotation.keepBorderInside(borderWidth: Float) {
    val half = borderWidth / 2
    getObject().using { dictionary ->
        val sides = dictionary.get(RECT_DIFF).using { it.numbers(RECT_NUMBERS) } ?: List(RECT_NUMBERS) { 0f }
        if (sides.any { !(it >= half) }) {
            val (left, top) = sides.map { if (it >= half) it else half }
            val (right, bottom) = sides.drop(2).map { if (it >= half) it else half }
            dictionary.put(RECT_DIFF, FitzRect(left, top, right, bottom))
        }
    }
}

private const val RECT_DIFF = "RD"
