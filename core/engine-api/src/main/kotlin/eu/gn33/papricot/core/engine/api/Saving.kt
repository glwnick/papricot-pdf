// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.PageIndex
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * How a session writes its document into a file (docs/adr/0036-saving.md).
 */
interface DocumentSaving {
    /**
     * Writes the document with its edits into [target], an empty private file, then opens what it wrote and checks it:
     * it parses, has the same pages, and every annotation on a page edited since the last save is there as this session
     * has it. Only then does the session read the document from [target] and own it, closing it once it no longer reads
     * from it (a later save took its place, or the session closed); undo and redo start again from there, and the
     * document has no unsaved changes.
     *
     * Throws [DocumentDamagedException] if writing fails or what was written does not pass the check, or
     * [IllegalStateException] if the document cannot be saved (it is not a PDF); the session then goes on as before and
     * the caller still owns [target]. Cancelling the call does not stop a save once it has begun.
     */
    suspend fun save(target: WritableDocumentFile): SaveReport

    /**
     * Writes [pages], in the order given, with their unsaved edits, into [target], an empty private file, as a PDF of their
     * own without a password (docs/adr/0067-copying-pages-between-documents.md): with their annotations, form fields, layers,
     * the links and outline entries between them, and nothing of the other pages. The document itself, and what can be undone
     * in it, stay as they are, and the caller keeps [target].
     *
     * Throws [IOException] if [target] cannot be written, [DocumentDamagedException] if the pages cannot be read or what
     * was written does not open again, [IllegalStateException] if the document is not a PDF, and [IllegalArgumentException]
     * for a page outside it or named twice. Cancelling stops it, and leaves in [target] whatever was written.
     */
    suspend fun extractPages(pages: List<PageIndex>, target: WritableDocumentFile)
}

/**
 * What a save wrote: only the changes after the original bytes ([incremental]), or the whole file again; [size] in bytes.
 * [settled] are the pages whose added text became part of the page (docs/adr/0079-text-on-pages.md).
 */
data class SaveReport(val incremental: Boolean, val size: Long, val settled: List<PageIndex> = emptyList()) {
    init {
        require(size > 0) { "A saved document has bytes: $size" }
    }
}

/**
 * A file an engine writes a document into and then reads it from: a [DocumentSource] whose [size] follows what is
 * written. Writes are positional, like reads.
 */
interface WritableDocumentFile : DocumentSource {
    /** Writes all [length] bytes of [buffer] from [offset] at [position]; throws [IOException] if it cannot. */
    fun write(position: Long, buffer: ByteArray, offset: Int, length: Int)

    /** Cuts the file to [size] bytes. */
    fun truncate(size: Long)

    /** Makes sure what was written is on storage. */
    fun sync()
}

/**
 * A [WritableDocumentFile] over a regular file's descriptor, open for reading and writing. An engine in another process
 * receives [fileDescriptor] itself. [owner] owns the descriptor and is closed by [close].
 */
class FileDescriptorFile(
    override val name: String,
    val fileDescriptor: FileDescriptor,
    private val owner: AutoCloseable,
) : WritableDocumentFile {
    // Streams built from a descriptor do not own it, so dropping them or their channels never closes it.
    private val reader: FileChannel = FileInputStream(fileDescriptor).channel
    private val writer: FileChannel = FileOutputStream(fileDescriptor).channel

    override val size: Long get() = writer.size()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0) { "Negative position: $position" }
        require(offset >= 0 && length >= 0 && length <= buffer.size - offset) { "Range outside the buffer" }
        if (length == 0) return 0
        val count = try {
            reader.read(ByteBuffer.wrap(buffer, offset, length), position)
        } catch (e: IOException) {
            throw IOException("Cannot read $name", e)
        }
        return if (count <= 0) -1 else count
    }

    override fun write(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        require(position >= 0) { "Negative position: $position" }
        require(offset >= 0 && length >= 0 && length <= buffer.size - offset) { "Range outside the buffer" }
        val bytes = ByteBuffer.wrap(buffer, offset, length)
        var at = position
        try {
            while (bytes.hasRemaining()) at += writer.write(bytes, at)
        } catch (e: IOException) {
            throw IOException("Cannot write $name", e)
        }
    }

    override fun truncate(size: Long) {
        require(size >= 0) { "Negative size: $size" }
        try {
            writer.truncate(size)
        } catch (e: IOException) {
            throw IOException("Cannot cut $name", e)
        }
    }

    override fun sync() {
        try {
            writer.force(true)
        } catch (e: IOException) {
            throw IOException("Cannot store $name", e)
        }
    }

    override fun close() = owner.close()

    override fun toString(): String = "FileDescriptorFile($name)"
}
