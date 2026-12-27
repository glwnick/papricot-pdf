// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Empties what [document] drew from marked places and draws nowhere now (docs/adr/0080-redaction.md). Something else was put in
 * its place there, but a list of resources, or anything else in the file, may still refer to it, and would have a save keep it.
 * What another place shows too stays as it is. Called under the document lock, inside a journal operation.
 */
internal class RedactionRemains(private val document: PDFDocument, private val pageCount: Int) {
    /** Empties what [work] replaced, and those of [contents], the streams the redacted pages were drawn from. */
    fun clear(work: Long, contents: Set<Int>) {
        val left = contents - (0 until pageCount).flatMapTo(HashSet(), document::contentsOf)
        val replaced = NativeRedaction.replaced(work)
        val fonts = NativeRedaction.drawnFonts(work)
        if (replaced.isEmpty() && fonts.isEmpty() && left.isEmpty()) return
        val shrunk = walking { walk ->
            (left + replaced.toList()).filterNot { NativeRedaction.isDrawn(walk, it) }.forEach(::empty)
            fonts.filterIndexed { at, font ->
                emptyLetters(font, NativeRedaction.lostLetters(work, at), NativeRedaction.drawnLetters(walk, font))
            }
        }
        // What only such a letter drew.
        val drawn = shrunk.flatMapTo(HashSet(), ::drawingsOf)
        if (drawn.isNotEmpty()) walking { walk -> drawn.filterNot { NativeRedaction.isDrawn(walk, it) }.forEach(::empty) }
    }

    private fun <T> walking(block: (Long) -> T): T {
        val walk = NativeCompression.newWalk(document)
        try {
            for (page in 0 until pageCount) attempt { NativeCompression.walkPage(walk, page) }
            return block(walk)
        } finally {
            NativeCompression.dropWalk(walk)
        }
    }

    /** What cannot be read is shown by nobody, so nothing drawn there is kept for it. */
    private inline fun attempt(step: () -> Unit) = try {
        step()
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        Unit
    }

    private fun empty(number: Int) = document.newIndirect(number, 0).using { drawing ->
        if (!drawing.isDictionary) return@using
        val isPicture = drawing.get("Subtype").using { it.isNamed("Image") }
        val kept = if (isPicture) NAMES else NAMES + SHAPE
        for (key in drawing.keyList()) key.using { if (FormValues.nameOf(it) !in kept) drawing.delete(it) }
        if (isPicture) {
            // The smallest there is, for whoever looks at everything in the file.
            for (key in listOf("Width", "Height", "BitsPerComponent")) drawing.put(key, 1)
            drawing.put("ImageMask", true)
        }
        if (drawing.isStream) write(drawing, if (isPicture) byteArrayOf(0) else byteArrayOf())
    }

    private fun write(stream: PDFObject, bytes: ByteArray) {
        val buffer = Buffer()
        try {
            buffer.writeBytes(bytes)
            stream.writeStream(buffer)
        } finally {
            buffer.destroy()
        }
    }

    /** Empties the letters of [font] that are [lost] and not [drawn] anywhere; returns whether there were any. */
    private fun emptyLetters(font: Int, lost: ByteArray, drawn: ByteArray): Boolean = document.newIndirect(font, 0).using { dictionary ->
        val names = namesOf(dictionary)
        fun namesIn(letters: ByteArray) = names.filterKeys { letters.has(it) }.values.toSet()
        val gone = namesIn(lost) - namesIn(drawn)
        dictionary.get("CharProcs").using { letters ->
            val shown = HashSet<Int>()
            val going = HashSet<Int>()
            letters.forEachEntry { name, letter ->
                // Two names may stand for one drawing.
                if (letter.isIndirect) (if (FormValues.nameOf(name) in gone) going else shown) += letter.asIndirect()
            }
            val left = going - shown
            for (number in left) document.newIndirect(number, 0).using { write(it, NOTHING_DRAWN) }
            left.isNotEmpty()
        }
    }

    /** The name of each letter of [font], by its code. */
    private fun namesOf(font: PDFObject): Map<Int, String> = font.get("Encoding").using { encoding ->
        encoding.get("Differences").using { list ->
            var code = 0
            buildMap {
                for (place in 0 until if (list.isArray) list.size() else 0) {
                    list.get(place).using { item ->
                        if (item.isNumber) code = item.asInteger() else FormValues.nameOf(item)?.let { put(code++, it) }
                    }
                }
            }
        }
    }

    private fun drawingsOf(font: Int): Set<Int> = document.newIndirect(font, 0).using { dictionary ->
        dictionary.get("Resources").using { resources ->
            resources.get("XObject").using { drawings ->
                buildSet { drawings.forEachEntry { _, drawing -> if (drawing.isIndirect) add(drawing.asIndirect()) } }
            }
        }
    }

    private fun ByteArray.has(letter: Int): Boolean =
        letter / Byte.SIZE_BITS in indices && this[letter / Byte.SIZE_BITS].toInt() shr letter % Byte.SIZE_BITS and 1 != 0

    private companion object {
        /** What a drawing keeps that says what it is. */
        val NAMES = setOf("Type", "Subtype")

        /** And a form, a pattern or a gradient that says only where it was and how its numbers are written. */
        val SHAPE = setOf(
            "BBox", "Matrix", "PatternType", "PaintType", "TilingType", "XStep", "YStep",
            "ShadingType", "ColorSpace", "BitsPerCoordinate", "BitsPerComponent", "BitsPerFlag", "Decode", "VerticesPerRow",
        )

        /** A letter that takes no room and draws nothing; its font says how wide it is. */
        val NOTHING_DRAWN = "0 0 d0".toByteArray()
    }
}

/** The numbers of the streams that page [index] is drawn from. */
internal fun PDFDocument.contentsOf(index: Int): Set<Int> = findPage(index).using { page ->
    page.get("Contents").using { contents ->
        buildSet {
            if (contents.isIndirect) add(contents.asIndirect())
            for (place in 0 until if (contents.isArray) contents.size() else 0) {
                contents.get(place).using { if (it.isIndirect) add(it.asIndirect()) }
            }
        }
    }
}
