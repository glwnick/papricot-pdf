// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import java.security.SecureRandom

/** Where [ForeignObjects] puts the objects it copies (docs/adr/0067-copying-pages-between-documents.md). Used under the document lock. */
internal interface ObjectSink {
    /** Makes the values written here. */
    val values: PDFDocument

    /** Whether what is written can still change in place, so nothing two annotations are drawn with may be one object. */
    val isEdited: Boolean

    /** The number of a new object, which must be written before the end. */
    fun reserve(): Int

    /** Writes [value], with the bytes of [stream] as they are in the file if it is one, as the object with [number]. */
    fun write(number: Int, value: PDFObject, stream: Buffer? = null)
}

internal inline fun <T> ObjectSink.reference(number: Int, block: (PDFObject) -> T): T = values.newIndirect(number, 0).using(block)

/** Adds [value] as a new object and returns its number. */
internal fun ObjectSink.add(value: PDFObject): Int = reserve().also { write(it, value) }

/** Puts references to the objects [numbers] in [dictionary] as a list. */
internal fun ObjectSink.putList(dictionary: PDFObject, key: String, numbers: List<Int>) = values.newArray().using { list ->
    for (number in numbers) reference(number, list::append)
    dictionary.put(key, list)
}

internal fun ObjectSink.putName(dictionary: PDFObject, key: String, name: String) =
    values.newName(name).using { dictionary.put(key, it) }

/** The open [values], inside an operation of its journal. */
internal class DocumentSink(override val values: PDFDocument) : ObjectSink {
    override val isEdited: Boolean get() = true

    override fun reserve(): Int = values.createObject().using { it.asIndirect() }

    override fun write(number: Int, value: PDFObject, stream: Buffer?) = reference(number) { place ->
        place.writeObject(value)
        if (stream != null) place.writeRawStream(stream)
    }
}

/**
 * Writes a PDF into [target] object by object, so no more than one stream is ever in memory. [finish] ends it; a file left
 * without is not a PDF. Throws [java.io.IOException] if the file cannot be written.
 */
internal class PdfFileSink(private val target: WritableDocumentFile) : ObjectSink, AutoCloseable {
    override val values: PDFDocument = PDFDocument()
    override val isEdited: Boolean get() = false

    /** Where each object is, by number; 0 for one not written. */
    private val offsets = mutableListOf(0L)
    private val chunk = ByteArray(CHUNK_BYTES)
    private var filled = 0
    private var written = 0L

    init {
        target.truncate(0)
        // Four bytes above 127 tell programs that move files that this one is not text.
        put("%PDF-1.7\n%")
        put(BINARY)
        put("\n")
        // At once, so a file that cannot be written is known before anything is read for it.
        flush()
    }

    override fun reserve(): Int {
        offsets += 0L
        return offsets.size - 1
    }

    override fun write(number: Int, value: PDFObject, stream: Buffer?) {
        offsets[number] = written + filled
        put("$number 0 obj\n")
        if (stream != null) value.put("Length", stream.length)
        put(value.text())
        if (stream != null) {
            put("\nstream\n")
            put(stream)
            put("\nendstream")
        }
        put("\nendobj\n")
    }

    /** Ends the file, whose catalog is the object [catalog]. */
    fun finish(catalog: Int) {
        val table = written + filled
        put("xref\n0 ${offsets.size}\n")
        put(entry(0, FREE_GENERATION, 'f'))
        for (offset in offsets.drop(1)) put(if (offset == 0L) entry(0, 0, 'f') else entry(offset, 0, 'n'))
        val id = ByteArray(ID_BYTES).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        put("trailer\n<</Size ${offsets.size}/Root $catalog 0 R/ID[<$id><$id>]>>\nstartxref\n$table\n%%EOF\n")
        flush()
        target.sync()
    }

    private fun entry(offset: Long, generation: Int, kind: Char): String =
        offset.toString().padStart(OFFSET_DIGITS, '0') + " " + generation.toString().padStart(GENERATION_DIGITS, '0') + " $kind \n"

    private fun put(text: String) = put(text.toByteArray(Charsets.ISO_8859_1))

    private fun put(bytes: ByteArray) {
        var from = 0
        while (from < bytes.size) {
            val count = minOf(bytes.size - from, room())
            bytes.copyInto(chunk, filled, from, from + count)
            filled += count
            from += count
        }
    }

    private fun put(stream: Buffer) {
        var from = 0
        val length = stream.length
        while (from < length) {
            // Before the place to read to, which it moves to the start when there is no room.
            val room = room()
            val count = stream.readBytesInto(from, chunk, filled, minOf(length - from, room))
            check(count > 0) { "A stream ended before its end" }
            filled += count
            from += count
        }
    }

    private fun room(): Int {
        if (filled == chunk.size) flush()
        return chunk.size - filled
    }

    private fun flush() {
        target.write(written, chunk, 0, filled)
        written += filled
        filled = 0
    }

    override fun close() = values.destroy()

    private companion object {
        const val CHUNK_BYTES = 256 * 1024
        const val ID_BYTES = 16
        const val OFFSET_DIGITS = 10
        const val GENERATION_DIGITS = 5
        const val FREE_GENERATION = 65_535
        val BINARY = byteArrayOf(-30, -29, -49, -45)
    }
}
