// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * The app's own native functions (compressing.c in :third_party:mupdf-android, docs/adr/0076-compressing.md). They are called
 * under the lock of the document they work on, and throw [RuntimeException] as MuPDF's do.
 */
internal object NativeCompression {
    /** Begins to find out what the content of [document] uses; the walk is let go with [dropWalk], before the document. */
    external fun newWalk(document: PDFDocument): Long

    external fun dropWalk(walk: Long)

    external fun walkPage(walk: Long, page: Int)

    /** Goes through a form, pattern or Type 3 font no page came to. */
    external fun walkObject(walk: Long, number: Int)

    /** Leaves only the letters used in fonts that are in the document whole, and returns how many got smaller. */
    external fun cutFonts(walk: Long): Int

    external fun countPictures(walk: Long): Int

    /** Fills in the number of each picture shown, and its largest width and height in points, infinite if nobody knows. */
    external fun pictureSizes(walk: Long, numbers: IntArray, sizes: FloatArray)

    /**
     * Encodes picture [number] anew: the very same if [quality] is 0, else as a JPEG of at most [width] times [height] pixels
     * where that is worth it. Returns its new length, 0 if it stays as it is.
     */
    external fun encodePicture(document: PDFDocument, number: Int, width: Int, height: Int, quality: Int): Long

    /** What [encodePicture] would return, with nothing changed. */
    external fun measurePicture(document: PDFDocument, number: Int, width: Int, height: Int, quality: Int): Long
}
