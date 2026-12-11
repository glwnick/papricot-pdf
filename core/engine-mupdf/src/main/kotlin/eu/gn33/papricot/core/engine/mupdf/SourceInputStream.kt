// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.SeekableInputStream
import com.artifex.mupdf.fitz.SeekableStream
import eu.gn33.papricot.core.engine.api.DocumentSource
import java.io.IOException

/**
 * Presents a [DocumentSource] as the seekable stream MuPDF reads from.
 * Each open document gets its own instance, so each has its own position over the shared positional source.
 * MuPDF reports a failed read only as a generic error, so [readFailed] remembers that the source itself failed.
 */
internal class SourceInputStream(private val source: DocumentSource) : SeekableInputStream {
    private var position = 0L

    @Volatile
    var readFailed: Boolean = false
        private set

    override fun read(b: ByteArray): Int {
        if (b.isEmpty()) return 0
        val count = try {
            source.read(position, b, 0, b.size)
        } catch (e: IOException) {
            readFailed = true
            throw e
        }
        if (count > 0) position += count
        // MuPDF treats 0 as an error, so anything but a positive count means the end.
        return if (count > 0) count else -1
    }

    override fun seek(offset: Long, whence: Int): Long {
        val base = when (whence) {
            SeekableStream.SEEK_SET -> 0L
            SeekableStream.SEEK_CUR -> position
            SeekableStream.SEEK_END -> source.size
            else -> throw IOException("Unknown seek origin $whence")
        }
        val target = base + offset
        if (target < 0) throw IOException("Seek before the start of ${source.name}")
        position = target
        return position
    }

    override fun position(): Long = position
}
