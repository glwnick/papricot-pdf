// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.SeekableInputOutputStream
import com.artifex.mupdf.fitz.SeekableStream
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Makes a document smaller in [work], where a session just wrote it (docs/adr/0076-compressing.md), on [dispatcher].
 * What gets smaller is appended to [work] now and then, so only a little of it is ever in memory.
 */
internal class MuPdfCompression(
    private var document: PDFDocument,
    private val work: WritableDocumentFile,
    private val password: DocumentPassword?,
    private val dispatcher: CoroutineDispatcher,
) : Compression {
    private val lock = Any()
    private var isOpen = true

    /** The pictures, once everything besides them is as small as it gets; numbers in [document] stay the same from then on. */
    private var pictures: List<Picture>? = null

    /** The size of the document with the pictures it has now. */
    private var sizeBefore = 0L
    private val estimates = HashMap<CompressionLevel, Long>()

    /** Whether pictures of [document] were replaced, so that it is good for no other level. */
    private var level: CompressionLevel? = null

    /** How many of [pictures] were. */
    private var encoded = 0
    private var written = false

    override suspend fun estimate(level: CompressionLevel): Long = step { proceed ->
        check(this.level == null && !written) { "The document is written, or begun to be" }
        val pictures = pictures ?: prepare(proceed)
        estimates.getOrPut(level) {
            val saved = CompressionEstimate(level) { picture ->
                proceed()
                picture.encode(document, level, replace = false)
            }.savedOn(pictures)
            sizeBefore - saved
        }
    }

    override suspend fun write(level: CompressionLevel, target: WritableDocumentFile): Long = step { proceed ->
        check(!written && (this.level == null || this.level == level)) { "The document is written, or begun at another level" }
        val pictures = pictures ?: prepare(proceed)
        this.level = level
        // Those a cancelled call has done are not encoded a second time.
        val _ = encode(pictures.drop(encoded), level, proceed) { encoded++ }
        proceed()
        // MuPDF gives the objects of what it writes new numbers, so the document is good for nothing else.
        written = true
        DocumentWriter.write(document, target, optionsFor(document))
        WrittenDocumentCheck.reopen(target, password, document, emptySet()).destroy()
        target.size
    }

    /** Encodes [pictures] for [level], telling [onDone] after each; returns whether some of them are still to be appended. */
    private fun encode(pictures: List<Picture>, level: CompressionLevel, proceed: () -> Unit, onDone: () -> Unit = {}): Boolean {
        var held = 0L
        for (picture in pictures) {
            proceed()
            held += picture.encode(document, level, replace = true) ?: 0
            onDone()
            if (held > MOST_HELD_BYTES) {
                append()
                held = 0
            }
        }
        return held > 0
    }

    /** Does all that is the same for every level: fonts without the letters nobody sees, and one of each equal stream. */
    private fun prepare(proceed: () -> Unit): List<Picture> {
        DanglingReferences(document).reserve()
        val use = ContentUse(document, proceed)
        val sizes = use.run()
        val broughtTogether = SameStreams(document, proceed).bringTogether()
        // MuPDF packs these when it writes, so the size before would not count them as they are.
        val packed = encode(DocumentPictures.read(document, sizes).filterNot { it.isPacked }, CompressionLevel.Lossless, proceed)
        if (use.fontsCut > 0 || broughtTogether || packed) append()
        val counter = ByteCounter()
        proceed()
        open().let { copy ->
            try {
                copy.save(counter, optionsFor(copy))
            } finally {
                copy.destroy()
            }
        }
        sizeBefore = counter.size
        return DocumentPictures.read(document, sizes).also { pictures = it }
    }

    /** Appends what changed to [work] and reads the document from there again. */
    private fun append() {
        val stream = WritableFileStream(work, kept = work.size)
        document.save(stream, "incremental")
        if (stream.writeFailed) throw IOException("Cannot write ${work.name}")
        val opened = open()
        document.destroy()
        document = opened
    }

    private fun open(): PDFDocument = WrittenDocumentCheck.reopen(work, password, document, emptySet())

    /**
     * MuPDF's options for the smallest file: no unused objects, small ones packed together, and everything compressed. PDF/A-1
     * knows no packed objects, and a document that says it is one is to stay one.
     */
    private fun optionsFor(document: PDFDocument): String {
        val packed = if (isArchive(document)) "no" else "yes"
        return "encrypt=keep,garbage=compact,objstms=$packed,compress=yes,compress-fonts=yes,compress-images=yes,compression-effort=100"
    }

    private fun isArchive(document: PDFDocument): Boolean = document.trailer.using { trailer ->
        trailer.get("Root").using { root ->
            root.get("Metadata").using { it.isStream && ARCHIVE.containsMatchIn(String(it.readStream(), Charsets.ISO_8859_1)) }
        }
    }

    /** Runs [block] alone, with what throws once the caller gave up. */
    private suspend fun <T> step(block: (proceed: () -> Unit) -> T): T = withContext(dispatcher) {
        synchronized(lock) {
            check(isOpen) { "The compression is closed" }
            writing { block { ensureActive() } }
        }
    }

    /** Waits for a call the caller has cancelled. */
    override fun close() = synchronized(lock) {
        if (isOpen) {
            isOpen = false
            document.destroy()
        }
    }

    private companion object {
        const val MOST_HELD_BYTES = 32L shl 20

        /** What the XMP of a PDF/A-1 file says, as an element or an attribute. */
        val ARCHIVE = Regex("pdfaid:part\\s*(=\\s*[\"']|>)\\s*1\\s*[\"'<]")
    }
}

/** Counts the bytes of a file nobody keeps. */
private class ByteCounter : SeekableInputOutputStream {
    var size = 0L
        private set
    private var position = 0L

    override fun write(b: ByteArray, off: Int, len: Int) {
        position += len
        size = maxOf(size, position)
    }

    override fun read(b: ByteArray): Int = -1

    override fun truncate() {
        size = position
    }

    override fun seek(offset: Long, whence: Int): Long {
        position = when (whence) {
            SeekableStream.SEEK_SET -> offset
            SeekableStream.SEEK_CUR -> position + offset
            else -> size + offset
        }
        return position
    }

    override fun position(): Long = position
}
