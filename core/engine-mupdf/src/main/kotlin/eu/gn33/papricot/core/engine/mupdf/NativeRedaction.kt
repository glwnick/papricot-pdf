// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage

/**
 * The app's own native functions for taking out what lies under marks (redactions.c in :third_party:mupdf-android,
 * docs/adr/0080-redaction.md). They are called under the lock of the document they work on, and throw [RuntimeException] as
 * MuPDF's do. Marks are areas on the page in its own space: eight numbers each, two for every corner.
 */
internal object NativeRedaction {
    /** Begins redacting [document]; it is let go with [dropRedaction], before the document. */
    external fun newRedaction(document: PDFDocument): Long

    external fun dropRedaction(work: Long)

    /** Takes what [corners] mark out of what [page] draws, and paints each mark in its color of [colors], 0xRRGGBB. */
    external fun redactPage(work: Long, page: PDFPage, corners: FloatArray, colors: IntArray)

    /** Whether anything [annotation] of [page] draws lies under the marks. */
    external fun isMarked(work: Long, page: PDFPage, annotation: PDFObject, corners: FloatArray): Boolean

    /** The numbers of the pictures, forms and patterns drawn from marked places, which something else was put in place of there. */
    external fun replaced(work: Long): IntArray

    /** The numbers of the fonts drawn by content of their own that lost letters. */
    external fun drawnFonts(work: Long): IntArray

    /** Which letters the font at the place [at] of [drawnFonts] lost, a bit for each. */
    external fun lostLetters(work: Long, at: Int): ByteArray

    /** Which letters of such a [font] a [walk] of [NativeCompression.newWalk] came to, a bit for each. */
    external fun drawnLetters(walk: Long, font: Int): ByteArray

    /** Whether anything the [walk] came to draws the picture, form, pattern or gradient [number]. */
    external fun isDrawn(walk: Long, number: Int): Boolean
}
