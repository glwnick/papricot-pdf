// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

/**
 * The pictures of stamps in the file. MuPDF writes the pixels of a picture with a transparent background as they are, four
 * bytes each, so a signature of a few kilobytes would make the file megabytes larger: they are compressed here.
 */
internal class StampPictures(private val document: PDFDocument) {
    /** Compresses the pictures of [annotation]'s look that MuPDF left as they were. */
    fun compress(annotation: PDFObject) = annotation.get("AP").using { looks -> looks.get("N").using { compressIn(it, NESTING) } }

    /** Compresses the pictures [look] draws, and those of the groups in it, [nesting] deep. */
    private fun compressIn(look: PDFObject, nesting: Int) {
        val drawn = look.get("Resources").using { it.get("XObject") }
        drawn.using {
            for (name in it) {
                name.using(it::get).using { item ->
                    val isPicture = item.get("Subtype").using { kind -> kind.isNamed("Image") }
                    if (isPicture) {
                        compressStream(item)
                        item.get("SMask").using(::compressStream)
                    } else if (nesting > 0) {
                        compressIn(item, nesting - 1)
                    }
                }
            }
        }
    }

    private fun compressStream(picture: PDFObject) {
        if (!picture.isStream || !picture.get(FILTER).using { it.isNull }) return
        val bytes = ByteArrayOutputStream()
        DeflaterOutputStream(bytes).use { it.write(picture.readRawStream()) }
        val buffer = Buffer()
        try {
            buffer.writeBytes(bytes.toByteArray())
            picture.writeRawStream(buffer)
        } finally {
            buffer.destroy()
        }
        picture.forget("DecodeParms")
        document.newName("FlateDecode").using { picture.put(FILTER, it) }
    }

    private companion object {
        const val FILTER = "Filter"

        /** A look may draw its picture in a group, as other programs write it. */
        const val NESTING = 2
    }
}
