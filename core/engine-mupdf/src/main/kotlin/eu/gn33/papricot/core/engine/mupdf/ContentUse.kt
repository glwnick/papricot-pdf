// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * Goes through all content of a document once: takes the letters nothing uses out of its fonts, and finds out how large
 * each picture is shown (docs/adr/0076-compressing.md). [step] is called again and again, and throws to stop it.
 */
internal class ContentUse(private val document: PDFDocument, private val step: () -> Unit) {
    /** How many fonts got smaller. */
    var fontsCut: Int = 0
        private set

    /** Returns the size of every picture shown, by its number. */
    fun run(): Map<Int, ShownSize> {
        val walk = NativeCompression.newWalk(document)
        try {
            for (page in 0 until document.countPages()) {
                step()
                attempt { NativeCompression.walkPage(walk, page) }
            }
            for (number in othersWithContent()) {
                step()
                attempt { NativeCompression.walkObject(walk, number) }
            }
            step()
            fontsCut = NativeCompression.cutFonts(walk)
            return sizesOf(walk)
        } finally {
            NativeCompression.dropWalk(walk)
        }
    }

    private fun othersWithContent(): List<Int> = buildList {
        document.forEachReachable { number, text -> if (WITH_CONTENT.any(text::contains)) add(number) }
    }

    private fun sizesOf(walk: Long): Map<Int, ShownSize> {
        val numbers = IntArray(NativeCompression.countPictures(walk))
        val sizes = FloatArray(2 * numbers.size)
        NativeCompression.pictureSizes(walk, numbers, sizes)
        return numbers.indices.associate { numbers[it] to ShownSize(sizes[2 * it], sizes[2 * it + 1]) }
    }

    /** What cannot be read makes the walk unsure, which then changes less; the document may still be fine for readers. */
    private inline fun attempt(read: () -> Unit) = try {
        read()
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        // The walk knows.
    }

    private companion object {
        /** What has content of its own, in MuPDF's compact form: forms, patterns and the letters of Type 3 fonts. */
        val WITH_CONTENT = listOf("/Subtype/Form", "/PatternType 1", "/Subtype/Type3")
    }
}

/** How large a picture is shown at most, in points; infinite if nobody can tell. */
internal data class ShownSize(val width: Float, val height: Float) {
    fun orLarger(other: ShownSize): ShownSize = ShownSize(maxOf(width, other.width), maxOf(height, other.height))

    companion object {
        val Unknown = ShownSize(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    }
}
