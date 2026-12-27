// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.SeekableInputOutputStream
import com.artifex.mupdf.fitz.SeekableStream
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.PageIndex
import java.io.IOException

/**
 * Writes a PDF document into a [WritableDocumentFile] (docs/adr/0036-saving.md); [WrittenDocumentCheck] checks it.
 * Only used under the session's document lock.
 */
internal object DocumentWriter {
    /** How far into a file MuPDF looks for the PDF header (`pdf_load_version`). */
    private const val HEADER_SEARCH_BYTES = 1024

    /**
     * Whether [source] has bytes before its PDF header. MuPDF reads such a file, but writing to a stream it appends
     * offsets that do not allow for those bytes (`pdf_write_document` leaves the bias that `pdf_save_document` sets at
     * 0), so the file it writes needs repair: such a file is saved in full, as is one whose start cannot be read.
     */
    fun hasBytesBeforeHeader(source: DocumentSource): Boolean = try {
        headerOffset(source) != 0
    } catch (expected: IOException) {
        true
    }

    private fun headerOffset(source: DocumentSource): Int {
        val start = ByteArray(HEADER_SEARCH_BYTES)
        var length = 0
        while (length < start.size) {
            val read = source.read(length.toLong(), start, length, start.size - length)
            if (read <= 0) break
            length += read
        }
        return String(start, 0, length, Charsets.ISO_8859_1).indexOf("%PDF-")
    }

    /**
     * Writes [document] into [target]: incrementally where MuPDF allows it and the file can be [appended] to, else in
     * full, keeping its encryption. One with pages or hidden data taken out ([withoutRemains]) is always written in full. A file
     * written in full is without the objects nothing refers to any more, as of a comment deleted, which nobody would know to be
     * there; the others keep their numbers, which are what annotations and fields are known by. Throws
     * [IOException] or MuPDF's [RuntimeException] if it cannot.
     */
    fun write(document: PDFDocument, target: WritableDocumentFile, appended: Boolean, withoutRemains: Boolean): SaveReport {
        val incremental = appended && !withoutRemains && document.canBeSavedIncrementally()
        if (incremental) save(document, target, "incremental") else write(document, target, "encrypt=keep,garbage")
        return SaveReport(incremental, target.size)
    }

    /**
     * Writes [document] in full into [target] with MuPDF's own [options], which may hold a password. Throws as the other does, and
     * [IOException] if a page's object cannot be read: MuPDF would leave the page out, here and in the open document, though
     * other readers may find something in it.
     */
    fun write(document: PDFDocument, target: WritableDocumentFile, options: String) {
        if (document.hasUnreadablePages()) throw IOException("A page cannot be read, and would be lost")
        save(document, target, options)
    }

    private fun PDFDocument.hasUnreadablePages(): Boolean = try {
        PageTree(this).use { it.hasUnreadablePages }
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        // A tree only MuPDF finds its way through; what is written is still checked for its pages.
        false
    }

    private fun save(document: PDFDocument, target: WritableDocumentFile, options: String) {
        val stream = WritableFileStream(target)
        target.truncate(0)
        document.save(stream, options)
        if (stream.writeFailed) throw IOException("Cannot write ${target.name}")
        target.sync()
    }
}

/**
 * Writes the document of this journal with [write], and it stays as unsaved as it was: MuPDF takes a document written in
 * full for saved (`write_document.c` sees to one that is appended to).
 */
internal inline fun <T> DocumentJournal.writing(write: () -> T): T {
    val unsaved = state().hasUnsavedChanges
    unsavedThoughWritten = false
    try {
        return write()
    } finally {
        unsavedThoughWritten = unsaved && !state().hasUnsavedChanges
    }
}

/**
 * Writes [document], which has the edits [saves] knows of, into [target] and checks it there, opened with [password];
 * returns the document read from it. Text added to pages is part of them there ([settling], with the pages of [pageAt]). Throws
 * as [DocumentWriter.write] and [WrittenDocumentCheck.reopen] do.
 */
internal fun DocumentJournal.writeChecked(
    document: PDFDocument,
    target: WritableDocumentFile,
    password: DocumentPassword?,
    saves: SessionSaves,
    pageAt: (Int) -> PDFPage,
): Pair<PDFDocument, SaveReport> {
    // Asked before, as MuPDF counts no steps while it writes.
    val withoutRemains = savesWithoutRemains
    val written = writing {
        settling(document, saves.editedPages, pageAt) { settled ->
            val report = DocumentWriter.write(document, target, appendable, withoutRemains)
            val opened = WrittenDocumentCheck.reopen(target, password, document, saves.editedPages, saves.pagesChanged)
            opened to report.copy(settled = settled.map(::PageIndex))
        }
    }
    if (!written.second.incremental) writtenInFull()
    return written
}

/**
 * Presents a [WritableDocumentFile] as the stream MuPDF writes into and reads back from. MuPDF reports a failed write
 * only as a generic error, so [writeFailed] remembers that the file itself failed.
 *
 * The first [kept] bytes of the file stay as they are: MuPDF copies a document before what it appends to it, and here that
 * is the same file, so what it writes over them is what they are, and is left out.
 */
internal class WritableFileStream(private val file: WritableDocumentFile, private val kept: Long = 0) : SeekableInputOutputStream {
    private var position = 0L

    var writeFailed: Boolean = false
        private set

    override fun read(b: ByteArray): Int {
        if (b.isEmpty()) return 0
        val count = file.read(position, b, 0, b.size)
        if (count > 0) position += count
        // MuPDF treats 0 as an error, so anything but a positive count means the end.
        return if (count > 0) count else -1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        try {
            val skipped = (kept - position).coerceIn(0L, len.toLong()).toInt()
            file.write(position + skipped, b, off + skipped, len - skipped)
        } catch (e: IOException) {
            writeFailed = true
            throw e
        }
        position += len
    }

    override fun truncate() {
        try {
            file.truncate(maxOf(position, kept))
        } catch (e: IOException) {
            writeFailed = true
            throw e
        }
    }

    override fun seek(offset: Long, whence: Int): Long {
        val base = when (whence) {
            SeekableStream.SEEK_SET -> 0L
            SeekableStream.SEEK_CUR -> position
            SeekableStream.SEEK_END -> file.size
            else -> throw IOException("Unknown seek origin $whence")
        }
        val target = base + offset
        if (target < 0) throw IOException("Seek before the start of ${file.name}")
        position = target
        return position
    }

    override fun position(): Long = position
}
