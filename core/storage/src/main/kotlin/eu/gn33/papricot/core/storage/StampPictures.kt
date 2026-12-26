// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** A picture made ready to be a stamp: [bytes] of a PNG or JPEG [width] by [height] pixels. */
class StampPicture(val bytes: ByteArray, val width: Int, val height: Int)

/**
 * Pictures the reader picks to stamp with (docs/adr/0046-outline-stamps-flattening.md): decoded as the system decodes them
 * (turned as the camera says), at most [MAX_SIDE] pixels across, and encoded again, so only their pixels go into the
 * document, with no place or camera details: as PNG if they have transparency, else as JPEG.
 */
object StampPictures {
    /** The most pixels a stamp picture has across or down: sharp when printed a few inches wide. */
    const val MAX_SIDE: Int = 2_000

    /**
     * The picture at [uri], read through [resolver], in at most [maxBytes]: made smaller until it fits. A picture that
     * cannot be read throws [IOException]; one the app may no longer read, [SecurityException]. Reads and decodes: call it
     * off the main thread.
     */
    fun read(resolver: ContentResolver, uri: Uri, maxBytes: Int): StampPicture {
        val bitmap = decoded(resolver, uri, MAX_SIDE)
        try {
            return encoded(bitmap, maxBytes)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The pixels of the picture at [uri], row by row, not premultiplied, with its width and height, at most [side] across
     * and down; fails as [read] does.
     */
    fun pixels(resolver: ContentResolver, uri: Uri, side: Int): Triple<IntArray, Int, Int> {
        val bitmap = decoded(resolver, uri, side)
        try {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return Triple(argb, bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    private fun decoded(resolver: ContentResolver, uri: Uri, side: Int): Bitmap = askProvider {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val (width, height) = fitted(info.size.width, info.size.height, side)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun encoded(bitmap: Bitmap, maxBytes: Int): StampPicture {
        var side = maxOf(bitmap.width, bitmap.height)
        while (side >= MIN_SIDE) {
            val (width, height) = fitted(bitmap.width, bitmap.height, side)
            val scaled = if (width == bitmap.width) bitmap else bitmap.scale(width, height)
            try {
                val bytes = compressed(scaled)
                if (bytes.size <= maxBytes) return StampPicture(bytes, width, height)
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
            side = (side * SHRINK).roundToInt()
        }
        throw IOException("The picture does not fit in $maxBytes bytes")
    }

    /** [bitmap] as a PNG if it has transparency, else as a JPEG. */
    private fun compressed(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { out ->
        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        if (!bitmap.compress(format, JPEG_QUALITY, out)) throw IOException("The picture could not be encoded")
        out.toByteArray()
    }

    /** [width] by [height] made at most [side] across and down, keeping its proportions, at least a pixel each. */
    private fun fitted(width: Int, height: Int, side: Int): Pair<Int, Int> {
        if (width <= side && height <= side) return width to height
        val scale = side.toFloat() / maxOf(width, height)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    private const val JPEG_QUALITY = 90
    private const val SHRINK = 0.75f
    private const val MIN_SIDE = 16
}
