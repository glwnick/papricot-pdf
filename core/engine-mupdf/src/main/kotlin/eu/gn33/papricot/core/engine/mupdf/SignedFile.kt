// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import java.io.IOException

/**
 * Checks what [SignatureWriter] wrote into [target], opened again as any file. Every failure is an [IOException].
 */
internal class SignedFile(private val target: WritableDocumentFile) {
    /**
     * Checks that widget [id] on page [page] of [document] holds [signature], that it covers the whole file but itself, and that what it
     * covers is what was signed: its SHA-256 digest is [digest].
     */
    fun check(document: PDFDocument, page: Int, id: Int, digest: ByteArray, signature: ByteArray) {
        val problem = try {
            problemOf(document, page, id, digest, signature)
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw IOException("The signed document cannot be read", e)
        }
        if (problem != null) throw IOException(problem)
    }

    private fun problemOf(document: PDFDocument, page: Int, id: Int, digest: ByteArray, signature: ByteArray): String? {
        var problem: String? = "The signed document lost its signature on page ${page + 1}"
        document.forEachWidget(page) { widget ->
            if (widget.asIndirect() == id) {
                problem = widget.get(SignatureWriter.VALUE).using { value -> problemWith(value, digest, signature) }
            }
        }
        return problem
    }

    private fun problemWith(value: PDFObject, digest: ByteArray, signature: ByteArray): String? {
        val contents = value.get("Contents").using { it.asByteString() } ?: ByteArray(0)
        val covered = Covered.of(value)
        val holdsSignature = contents.size >= signature.size && contents.copyOf(signature.size).contentEquals(signature)
        return when {
            !holdsSignature -> "The file holds another signature"
            covered == null || !covered.isAllBut(contents.size) -> "The signature does not cover the whole file"
            !digestOf(covered).contentEquals(digest) -> "The signature covers other bytes than were signed"
            else -> null
        }
    }

    /** The parts of the file a signature covers: up to [firstEnd], and from [secondStart] to [end]. */
    private class Covered(val firstEnd: Long, val secondStart: Long, val end: Long) {
        companion object {
            /** What `/ByteRange` of [value] says, if it is one range from the start of the file and one after it. */
            fun of(value: PDFObject): Covered? {
                val numbers = value.get("ByteRange").using { array ->
                    if (array.isArray) (0 until array.size()).map { i -> array.get(i).using { it.asInteger().toLong() } } else emptyList()
                }
                if (numbers.size != RANGE_NUMBERS || numbers.first() != 0L) return null
                return Covered(numbers[1], numbers[2], numbers[2] + numbers.last())
            }
        }
    }

    /** Whether nothing is left out of the file but [size] bytes of a signature, written in hexadecimal between < and >. */
    private fun Covered.isAllBut(size: Int): Boolean = secondStart - firstEnd == 2L * size + 2 && end == target.size

    private fun digestOf(covered: Covered): ByteArray {
        var position = 0L
        return SignatureWriter.digestOf { buffer ->
            if (position == covered.firstEnd) position = covered.secondStart
            val partEnd = if (position < covered.firstEnd) covered.firstEnd else covered.end
            val wanted = minOf(buffer.size.toLong(), partEnd - position).toInt()
            val count = if (wanted > 0) target.read(position, buffer, 0, wanted) else 0
            if (count > 0) position += count
            count
        }
    }

    private companion object {
        /** The start and length of each of two parts. */
        const val RANGE_NUMBERS = 4
    }
}
