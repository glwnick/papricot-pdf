// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.OutputStream
import java.nio.Buffer
import java.nio.ByteBuffer

/** The kinds of picture pages are saved as (docs/adr/0072-pdf-to-pictures.md). */
enum class PictureFormat(val extension: String, val mimeType: String) {
    Png(".png", "image/png"),
    Jpeg(".jpg", "image/jpeg"),
    ;

    /** Writes a picture of [width] by [height] pixels, [dpi] of them to an inch on paper, to [out]. */
    fun encoder(out: OutputStream, width: Int, height: Int, dpi: Float): PictureEncoder = when (this) {
        Png -> PngEncoder(out, width, height, dpi)
        Jpeg -> JpegEncoder(out, width, height, dpi)
    }

    companion object {
        /** The most pixels across or down that a JPEG can have; few apps show a PNG with more. */
        const val MAX_SIDE: Int = 65_535
    }
}

/**
 * Writes a picture as its rows come, from the top, so one of any size takes no more memory than the rows handed over at once.
 * Not thread-safe.
 */
interface PictureEncoder : AutoCloseable {
    /**
     * Adds [count] rows of opaque [pixels], 4 bytes each in the order R, G, B, A, with [rowBytes] from one row to the next.
     * Throws [java.io.IOException] if they cannot be written.
     */
    fun add(pixels: ByteBuffer, rowBytes: Int, count: Int)

    /** Writes the end of the file once all rows are there; does not close the stream. */
    fun finish()

    /** Releases what it holds, also if the picture did not come to its end. */
    override fun close()
}

/** Red, green, blue and alpha. */
internal const val PIXEL_BYTES: Int = 4

/** This, to be read from [position]. Through `Buffer`, as `ByteBuffer`'s own returns something else before API 34. */
internal fun ByteBuffer.at(position: Int): ByteBuffer = also { (it as Buffer).position(position) }
