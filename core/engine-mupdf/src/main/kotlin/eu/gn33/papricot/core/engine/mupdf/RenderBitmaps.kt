// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.graphics.Bitmap
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import eu.gn33.papricot.core.engine.api.PixelRegion
import java.nio.Buffer
import java.nio.ByteBuffer
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Bitmaps that MuPDF draws into, kept for reuse so that rendering a tile allocates nothing.
 * Tiles come in few sizes, so bitmaps are reused only at their exact size; at most [maxBytes] are kept.
 */
internal class RenderBitmaps(private val maxBytes: Long) {
    private val free = ArrayDeque<Bitmap>()
    private var freeBytes = 0L

    /** A `width` by `height` RGBA bitmap; its pixels are undefined, and it must be handed back with [give]. */
    fun take(width: Int, height: Int): Bitmap = synchronized(this) {
        val index = free.indexOfFirst { it.width == width && it.height == height }
        if (index >= 0) free.removeAt(index).also { freeBytes -= it.allocationByteCount } else null
    } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    /**
     * Draws the [region] of [list] under [transform] through a reused bitmap, skipping everything outside it, and copies the
     * pixels to [target], from its start; [cookie] aborts it.
     */
    fun draw(list: DisplayList, transform: Matrix, region: PixelRegion, target: ByteBuffer, cookie: Cookie?) {
        val bitmap = take(region.width, region.height)
        try {
            val device = AndroidDrawDevice(bitmap, region.left, region.top, 0, 0, region.width, region.height, true)
            try {
                val tile = FitzRect(region.left.toFloat(), region.top.toFloat(), region.right.toFloat(), region.bottom.toFloat())
                list.run(device, transform, tile, cookie)
                device.close()
            } finally {
                device.destroy()
            }
            // The Buffer cast avoids ByteBuffer.clear(), which only exists from API 34.
            val view = target.duplicate()
            val viewAsBuffer: Buffer = view
            viewAsBuffer.clear()
            bitmap.copyPixelsToBuffer(view)
        } finally {
            give(bitmap)
        }
    }

    /** Frees the bitmaps kept for reuse; those taken stay their takers'. */
    fun clear() {
        val kept = synchronized(this) {
            val kept = free.toList()
            free.clear()
            freeBytes = 0
            kept
        }
        kept.forEach(Bitmap::recycle)
    }

    fun give(bitmap: Bitmap) {
        val keep = synchronized(this) {
            val bytes = bitmap.allocationByteCount.toLong()
            // Room is made by dropping the oldest bitmaps; one larger than the whole budget is not kept.
            while (freeBytes + bytes > maxBytes && free.isNotEmpty()) {
                free.removeFirst().also { freeBytes -= it.allocationByteCount }.recycle()
            }
            (bytes <= maxBytes).also { fits ->
                if (fits) {
                    free.addLast(bitmap)
                    freeBytes += bytes
                }
            }
        }
        if (!keep) bitmap.recycle()
    }
}
