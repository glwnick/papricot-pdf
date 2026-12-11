// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import java.nio.ByteBuffer

/**
 * Makes a GPU-resident (`HARDWARE`) bitmap from rendered pixels, on the calling background thread (ADR 0009).
 *
 * The pixels go into an `ARGB_8888` bitmap, whose memory layout matches the engine's RGBA output, and from there to
 * the GPU, after which the CPU copy is freed. A software bitmap would be uploaded by the render thread the first time
 * it is drawn, which for a phone-width page takes long enough to drop frames in the middle of a fling, and would keep
 * both copies in memory. Where a hardware bitmap cannot be made, the software bitmap is used.
 */
object BitmapPageImageFactory : ImageFactory<ImageBitmap> {
    override fun create(pixels: RenderedPixels): ImageBitmap {
        val bitmap = createBitmap(pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        check(bitmap.rowBytes == pixels.rowBytes) { "Row size ${pixels.rowBytes} does not match the bitmap's ${bitmap.rowBytes}" }
        bitmap.copyPixelsFromBuffer(readable(pixels.pixels))
        val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false)
        if (hardware == null) {
            bitmap.prepareToDraw()
            return bitmap.asImageBitmap()
        }
        // Never drawn, so nothing else holds it.
        bitmap.recycle()
        return hardware.asImageBitmap()
    }

    /**
     * Left to the garbage collector, dropped images pile up and are freed dozens at a time, which held the graphics
     * memory for 30 ms in the middle of a fling (ADR 0020). What the render thread still draws keeps its own reference
     * to the pixels.
     */
    override fun free(image: ImageBitmap) = image.asAndroidBitmap().recycle()

    /**
     * The engines hand out direct memory (shared memory from the engine process), which the bitmap reads in place.
     * The engine API does not promise it, and the bitmap's native code cannot read a read-only heap buffer at all,
     * so any other buffer is copied to direct memory first.
     */
    internal fun readable(buffer: ByteBuffer): ByteBuffer {
        if (buffer.isDirect || (buffer.hasArray() && !buffer.isReadOnly)) return buffer
        return ByteBuffer.allocateDirect(buffer.remaining()).put(buffer.duplicate()).also { (it as java.nio.Buffer).flip() }
    }
}
