// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignedBytes
import java.io.IOException
import java.security.MessageDigest

/**
 * Reads the signatures in the PDF file [source] with documents of its own (docs/adr/0062-signature-validation.md), so the
 * session's stays free to draw pages meanwhile, and its unsaved edits stay out of it. [stop] is asked between steps.
 */
internal class SignatureReader(
    private val source: DocumentSource,
    private val password: DocumentPassword?,
    private val stop: () -> Boolean,
) {
    /** The signatures, the one covering most of the file last; fewer once [stop] says so. */
    fun read(): List<DocumentSignature> = opened(source).using { now ->
        val found = SignatureFields.signed(now)
        // Several may claim the same part of the file, which is then compared once.
        val versions = HashMap<Long, SignedVersion>()
        found.takeWhile { !stop() }
            .map { field -> signatureOf(field, now, versions) }
            .sortedBy { it.covered?.end ?: 0L }
    }

    private fun signatureOf(field: SignedField, now: PDFDocument, versions: MutableMap<Long, SignedVersion>): DocumentSignature {
        val claimed = field.covered?.takeIf { holdsOnly(it, field.contents) }
        val later = when {
            claimed == null -> LaterChanges.Unknown
            claimed.end == source.size -> LaterChanges.None
            else -> versions.getOrPut(claimed.end) { SignedVersion(now, claimed.end) }.changesAfter(field)
        }
        val fits = field.contents.size <= DocumentSignature.MAX_CONTENTS
        return DocumentSignature(
            fieldName = field.name,
            format = field.format,
            contents = if (fits) field.contents else ByteArray(0),
            covered = claimed,
            later = later,
            claims = field.claims,
        )
    }

    /** Whether what [covered] leaves out is [contents] in hexadecimal between < and >, and nothing else, so nothing hides there. */
    private fun holdsOnly(covered: SignedBytes, contents: ByteArray): Boolean {
        if (covered.end > source.size || covered.secondStart - covered.firstEnd != 2L * contents.size + 2) return false
        val hole = ByteArray(2 * contents.size + 2)
        if (source.readFully(covered.firstEnd, hole) < hole.size) return false
        return hole.first() == '<'.code.toByte() && hole.last() == '>'.code.toByte() &&
            contents.indices.all { i -> digit(hole[2 * i + 1]) * HEXADECIMAL + digit(hole[2 * i + 2]) == contents[i].toInt() and BYTE }
    }

    /** What a hexadecimal digit stands for; far from any if it is none. */
    private fun digit(byte: Byte): Int = Character.digit(byte.toInt().toChar(), HEXADECIMAL).let { if (it < 0) NO_DIGIT else it }

    /** The version of the file that ends at [end], compared with [now]. */
    private inner class SignedVersion(private val now: PDFDocument, private val end: Long) {
        private val part = PartOfSource(source, end)

        fun changesAfter(field: SignedField): LaterChanges = try {
            opened(part).using { signed ->
                // A signature the signed version does not have was put into it later on, whatever it covers.
                val isThere = !signed.wasRepaired() && SignatureFields.signed(signed).any { it.contents.contentEquals(field.contents) }
                if (isThere) VersionComparison(signed, now, field.locks, stop).compare() else LaterChanges.Unknown
            }
        } catch (expected: IOException) {
            LaterChanges.Unknown
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            LaterChanges.Unknown
        }
    }

    private fun opened(file: DocumentSource): PDFDocument {
        val document = Document.openDocument(SourceInputStream(file), PDF_MAGIC)
        val pdf = document as? PDFDocument
        if (pdf == null || !pdf.isUnlocked()) {
            document.destroy()
            throw IOException("The file does not open again")
        }
        return pdf
    }

    private fun PDFDocument.isUnlocked(): Boolean = !needsPassword() || (password != null && authenticatePassword(password.value))

    private inline fun <T> PDFDocument.using(block: (PDFDocument) -> T): T = try {
        block(this)
    } finally {
        destroy()
    }

    /** The first [size] bytes of [whole]. */
    private class PartOfSource(private val whole: DocumentSource, override val size: Long) : DocumentSource {
        override val name: String get() = whole.name

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
            if (position >= size) -1 else whole.read(position, buffer, offset, minOf(length.toLong(), size - position).toInt())

        /** The whole is someone else's to close. */
        override fun close() = Unit
    }

    companion object {
        private const val HEXADECIMAL = 16
        private const val BYTE = 0xFF
        private const val NO_DIGIT = 1 shl 16
        private const val BUFFER_BYTES = 256 * 1024

        /** The digest by [algorithm] of the bytes [covered] of [source]; null once [stop] says so. */
        fun digest(source: DocumentSource, covered: SignedBytes, algorithm: DigestAlgorithm, stop: () -> Boolean): ByteArray? {
            require(covered.end <= source.size) { "The file has ${source.size} bytes, fewer than $covered" }
            val digest = MessageDigest.getInstance(algorithm.javaName)
            val buffer = ByteArray(BUFFER_BYTES)
            for ((start, end) in listOf(0L to covered.firstEnd, covered.secondStart to covered.end)) {
                var position = start
                while (position < end) {
                    if (stop()) return null
                    val count = source.read(position, buffer, 0, minOf(buffer.size.toLong(), end - position).toInt())
                    if (count <= 0) throw IOException("The file ended at $position")
                    digest.update(buffer, 0, count)
                    position += count
                }
            }
            return digest.digest()
        }

        /** Fills [target] from [position] on; returns how many bytes there were. */
        private fun DocumentSource.readFully(position: Long, target: ByteArray): Int {
            var filled = 0
            while (filled < target.size) {
                val count = read(position + filled, target, filled, target.size - filled)
                if (count <= 0) break
                filled += count
            }
            return filled
        }
    }
}
