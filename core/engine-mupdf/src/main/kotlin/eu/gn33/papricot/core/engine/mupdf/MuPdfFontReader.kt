// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.FontDetails
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

/** [FontReader] in the calling process: in the app only the isolated engine's (docs/adr/0078-fonts-for-added-text.md). */
class MuPdfFontReader(private val dispatcher: CoroutineDispatcher = Dispatchers.IO) : FontReader {
    override suspend fun readFont(source: DocumentSource, target: WritableDocumentFile): FontReading = withContext(dispatcher) {
        MuPdfDocumentEngine.loadNativeLibrary()
        val file = Buffer()
        val font = Buffer()
        try {
            // Any file can be picked, such as a film, so the start of it must say it is a font before the rest is read.
            val isFont = try {
                startsAsFont(source).also { if (it) readInto(file, source) { ensureActive() } }
            } catch (expected: IOException) {
                return@withContext FontReading.ReadError
            }
            val rights = if (isFont) NativeFonts.traits(file) else 0
            when {
                !isFont -> FontReading.NoFont
                rights and NativeFonts.NOT_TO_BE_EMBEDDED != 0 -> FontReading.NotAllowed
                !NativeFonts.clean(file, font) -> FontReading.NoFont
                else -> {
                    writeFrom(font, target) { ensureActive() }
                    FontReading.Usable(detailsOf(file))
                }
            }
        } finally {
            file.destroy()
            font.destroy()
        }
    }

    private fun startsAsFont(source: DocumentSource): Boolean {
        val start = ByteArray(Int.SIZE_BYTES)
        var read = 0
        while (read < start.size) {
            val count = source.read(read.toLong(), start, read, start.size - read)
            if (count <= 0) return false
            read += count
        }
        return ByteBuffer.wrap(start).getInt() in FONT_STARTS
    }

    /** Reads all of [source] into [buffer]. */
    private fun readInto(buffer: Buffer, source: DocumentSource, betweenChunks: () -> Unit) {
        val chunk = ByteArray(CHUNK_BYTES)
        var position = 0L
        // MuPDF counts the bytes of a buffer in an Int, and no font has as many.
        while (position < MAX_BYTES) {
            betweenChunks()
            val count = source.read(position, chunk, 0, chunk.size)
            if (count <= 0) break
            buffer.writeBytesFrom(chunk, 0, count)
            position += count
        }
    }

    private fun writeFrom(buffer: Buffer, target: WritableDocumentFile, betweenChunks: () -> Unit) {
        val chunk = ByteArray(CHUNK_BYTES)
        val length = buffer.length
        var position = 0
        while (position < length) {
            betweenChunks()
            val count = minOf(chunk.size, length - position)
            val read = buffer.readBytesInto(position, chunk, 0, count)
            if (read <= 0) throw IOException("The font read ended early")
            target.write(position.toLong(), chunk, 0, read)
            position += read
        }
        target.sync()
    }

    private fun detailsOf(font: Buffer): FontDetails {
        val traits = NativeFonts.traits(font)
        val names = NativeFonts.names(font).orEmpty()
        return FontDetails(
            family = names.getOrElse(0) { "" },
            style = names.getOrElse(1) { "" },
            bold = traits and NativeFonts.BOLD != 0,
            italic = traits and NativeFonts.ITALIC != 0,
        )
    }

    private companion object {
        /** How a TrueType font starts, one of Apple's, an OpenType font with CFF outlines ("OTTO") and a collection ("ttcf"). */
        val FONT_STARTS = setOf(0x00010000, 0x74727565, 0x4F54544F, 0x74746366)

        const val CHUNK_BYTES = 64 * 1024
        const val MAX_BYTES = Int.MAX_VALUE.toLong() - CHUNK_BYTES
    }
}
