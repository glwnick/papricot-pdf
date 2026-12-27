// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Archive
import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.TreeArchive
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import java.io.IOException

/** The file of a font that comes with the app, in the letters asked for. */
typealias BundledFontFiles = (font: BundledFont, bold: Boolean, italic: Boolean) -> ByteArray

/**
 * The fonts text is written on the pages of one document in (docs/adr/0079-text-on-pages.md): those that come with the app
 * ([bundled], null where there are none, as in some tests), and those the reader added that the document was told of. Used under
 * the document lock.
 */
internal class PageFonts(private val bundled: BundledFontFiles? = null) : AutoCloseable {
    private val added = HashMap<String, ByteArray>()

    /** The font last asked for, which the next text is mostly written in too, and what it was asked for as. */
    private var last: Pair<Any, Archive>? = null

    fun add(id: String, file: DocumentSource) {
        val size = file.size
        if (size !in 1..Int.MAX_VALUE) throw IOException("A font of $size bytes")
        val bytes = ByteArray(size.toInt())
        var at = 0
        while (at < bytes.size) {
            val read = file.read(at.toLong(), bytes, at, bytes.size - at)
            if (read <= 0) throw IOException("The font ends early")
            at += read
        }
        added[id] = bytes
        forgetLast()
    }

    /** What to lay text in [style] out with, holding its font as [FILE]; null if it is written in MuPDF's own fonts. */
    fun archiveOf(style: PageTextStyle): Archive? {
        val known = (style.font as? PageFont.Added)?.id?.let { id -> added[id]?.let { id to it } }
        val font = (style.font as? PageFont.Bundled)?.font ?: BundledFont.Sans
        val wanted: Any = known?.first ?: Triple(font, style.bold, style.italic)
        last?.let { (key, archive) -> if (key == wanted) return archive }
        val bytes = known?.second ?: bundled?.invoke(font, style.bold, style.italic) ?: return null
        val buffer = Buffer()
        try {
            buffer.writeBytes(bytes)
            val archive = TreeArchive()
            archive.add(FILE, buffer)
            forgetLast()
            last = wanted to archive
            return archive
        } finally {
            buffer.destroy()
        }
    }

    override fun close() {
        added.clear()
        forgetLast()
    }

    /** A font of an Asian script has 24 MB, too much to leave to the garbage collector, which does not see it. */
    private fun forgetLast() {
        last?.second?.destroy()
        last = null
    }

    companion object {
        const val FILE = "font"
    }
}
