// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import eu.gn33.papricot.core.model.PageSize
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A page of [size] with a picture of [width] by [height] points on it, [left] and [top] from its upper left corner. */
data class PicturePage(val size: PageSize, val left: Float, val top: Float, val width: Float, val height: Float) {
    companion object {
        /**
         * A page of [paper], turned if a picture of [width] by [height] lies the other way unless the paper [stays] as it
         * is, with the picture as large as it can be in its middle, [margin] away from the edges.
         */
        fun fitted(width: Int, height: Int, paper: PageSize, margin: Float = 0f, stays: Boolean = false): PicturePage {
            val isTurned = !stays && width != height && paper.width != paper.height && (width > height) != (paper.width > paper.height)
            val size = if (isTurned) PageSize(paper.height, paper.width) else paper
            // A page smaller than its margins has none.
            val inset = if (minOf(size.width, size.height) > margin * 2) margin else 0f
            val scale = minOf((size.width - inset * 2) / width, (size.height - inset * 2) / height)
            val (across, down) = width * scale to height * scale
            return PicturePage(size, (size.width - across) / 2, (size.height - down) / 2, across, down)
        }
    }
}

/**
 * Makes pages of pictures the reader picked (docs/adr/0068-inserting-pages.md), one after another, so many take no more
 * memory than one. A JPEG goes into the document as it is, with nothing but the picture ([JpegFile]); any other is decoded as
 * the system decodes it and written without loss, or as a JPEG if it lost something already, with at most [MAX_PIXELS], or fewer
 * on a device with little memory.
 */
object PicturePages {
    /** The most pixels a decoded picture keeps: an A4 page of them is printed at over 400 dots per inch. */
    const val MAX_PIXELS: Int = 16_000_000

    /** The largest JPEG taken as it is; one larger is decoded. */
    private const val MAX_JPEG_BYTES = 32 * 1024 * 1024

    /** How many times over a JPEG taken as it is may fit into the app's memory: three times are needed at once. */
    private const val HEAP_PER_JPEG_BYTE = 8

    /** The memory for each pixel written without loss: three colors, three times over while they are collected. */
    private const val HEAP_PER_PIXEL = 12
    private const val JPEG_QUALITY = 92
    private const val MARK_BYTES = 3

    /** Pictures that lost nothing when they were written. */
    private val EXACT = setOf("image/png", "image/gif", "image/bmp", "image/x-ms-bmp", "image/vnd.wap.wbmp")

    /**
     * Writes a PDF with a page for each of [pictures] into [target], read through [resolver]; [pageFor] says what the page of
     * one of so many pixels across and down is like. Throws [UnreadablePictureException] for one that is no picture or cannot
     * be read, [IOException] if [target] cannot be written, and [CancellationException] once [goesOn], told before each how many
     * are written, returns false. Not on the main thread.
     */
    fun write(
        resolver: ContentResolver,
        pictures: List<Uri>,
        target: File,
        goesOn: (done: Int) -> Boolean = { true },
        pageFor: (width: Int, height: Int) -> PicturePage,
    ) = BufferedOutputStream(FileOutputStream(target)).use { out ->
        val writer = ImagePdfWriter(out)
        pictures.forEachIndexed { index, picture ->
            if (!goesOn(index)) throw CancellationException("Stopped")
            val image = try {
                read(resolver, picture)
            } catch (e: IOException) {
                throw UnreadablePictureException(index, e)
            } catch (e: SecurityException) {
                throw UnreadablePictureException(index, e)
            }
            val isOnItsSide = image.turn.swapsSides
            val page = pageFor(if (isOnItsSide) image.height else image.width, if (isOnItsSide) image.width else image.height)
            writer.beginPage(page.size.width, page.size.height)
            writer.image(image, page.left, page.top, page.width, page.height)
            writer.endPage()
        }
        writer.finish()
    }

    /** Whether the start of what is at [uri], read through [resolver], is a picture's; throws as [write] does for one it cannot read. */
    fun isPicture(resolver: ContentResolver, uri: Uri): Boolean = askProvider {
        val stream = resolver.openInputStream(uri) ?: throw FileNotFoundException("No content for $uri")
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        stream.use { BitmapFactory.decodeStream(it, null, size) }
        size.outWidth > 0 && size.outHeight > 0
    }

    /** The picture at [uri] as it is seen, at most [side] pixels across and down; null if it cannot be read. */
    fun thumbnail(resolver: ContentResolver, uri: Uri, side: Int): Bitmap? = try {
        askProvider {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val scale = side.toDouble() / maxOf(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize(scaled(info.size.width, scale), scaled(info.size.height, scale))
            }
        }
    } catch (expected: IOException) {
        null
    } catch (expected: SecurityException) {
        null
    }

    /** The most pixels a picture decoded with [heapBytes] of memory for the app keeps. */
    internal fun maxPixels(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
        (heapBytes / HEAP_PER_PIXEL).coerceAtMost(MAX_PIXELS.toLong()).toInt()

    /** The largest JPEG taken as it is with [heapBytes] of memory for the app. */
    internal fun maxJpegBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
        (heapBytes / HEAP_PER_JPEG_BYTE).coerceAtMost(MAX_JPEG_BYTES.toLong()).toInt()

    /** The picture at [uri] as it goes into a PDF. */
    private fun read(resolver: ContentResolver, uri: Uri): PdfImage {
        val jpeg = jpegAt(resolver, uri)?.let(JpegFile::read)
        if (jpeg != null) return PdfImage(jpeg.data, jpeg.width, jpeg.height, PdfImage.Encoding.Jpeg, jpeg.colors, jpeg.turn)
        var isExact = false
        val bitmap = askProvider {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                isExact = info.mimeType in EXACT
                val scale = sqrt(maxPixels().toDouble() / (info.size.width.toDouble() * info.size.height))
                if (scale < 1) decoder.setTargetSize(scaled(info.size.width, scale), scaled(info.size.height, scale))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }
        try {
            return if (isExact || bitmap.hasAlpha()) exact(bitmap) else compressed(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun scaled(side: Int, scale: Double) = (side * scale).toInt().coerceAtLeast(1)

    /** The file at [uri] if it is a JPEG that is not too large; null for anything else. */
    private fun jpegAt(resolver: ContentResolver, uri: Uri): ByteArray? = askProvider {
        val stream = resolver.openInputStream(uri) ?: throw FileNotFoundException("No content for $uri")
        stream.use { input ->
            val mark = ByteArray(MARK_BYTES)
            var found = 0
            while (found < mark.size) found += input.read(mark, found, mark.size - found).takeIf { it > 0 } ?: break
            if (found < mark.size || !JpegFile.isOne(mark)) return@use null
            val bytes = ByteArrayOutputStream().apply { write(mark) }
            val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
            val most = maxJpegBytes()
            while (bytes.size() <= most) {
                val count = input.read(chunk)
                if (count < 0) return@use bytes.toByteArray()
                bytes.write(chunk, 0, count)
            }
            null
        }
    }

    private fun compressed(bitmap: Bitmap): PdfImage {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw IOException("The picture could not be encoded")
        return PdfImage(out.toByteArray(), bitmap.width, bitmap.height)
    }

    /** Every pixel of [bitmap], those one can see through on white, as the page is. */
    private fun exact(bitmap: Bitmap): PdfImage {
        val out = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            DeflaterOutputStream(out, deflater, DEFAULT_BUFFER_SIZE).use { deflated ->
                val pixels = IntArray(bitmap.width)
                val rows = FilteredRows(bitmap.width)
                for (y in 0 until bitmap.height) {
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, 1)
                    deflated.write(rows.next(pixels))
                }
            }
        } finally {
            deflater.end()
        }
        return PdfImage(out.toByteArray(), bitmap.width, bitmap.height, PdfImage.Encoding.Filtered)
    }
}

/** Picture [index] of those picked, from 0, is none, or cannot be read. */
class UnreadablePictureException(val index: Int, cause: Throwable? = null) : IOException("Picture $index cannot be read", cause)

/**
 * The rows of a picture [width] pixels wide as PNG writes them (ISO 15948, 9): as the difference from the pixel to the left
 * or from the one above, whichever is smaller, which makes them much smaller once compressed.
 */
internal class FilteredRows(private val width: Int) {
    private var above = ByteArray(width * COLORS)
    private var row = ByteArray(width * COLORS)
    private val byLeft = ByteArray(width * COLORS + 1).also { it[0] = BY_LEFT }
    private val byAbove = ByteArray(width * COLORS + 1).also { it[0] = BY_ABOVE }

    /** The row of [argb] pixels, not premultiplied, laid on white; good until the next one. */
    fun next(argb: IntArray): ByteArray {
        for (x in 0 until width) {
            val alpha = argb[x] ushr ALPHA_SHIFT
            for (color in 0 until COLORS) {
                val value = argb[x] shr (COLORS - 1 - color) * Byte.SIZE_BITS and OPAQUE
                row[x * COLORS + color] = if (alpha == OPAQUE) value.toByte() else onWhite(value, alpha)
            }
        }
        var leftSum = 0L
        var aboveSum = 0L
        for (index in row.indices) {
            val left = (row[index] - if (index < COLORS) 0 else row[index - COLORS].toInt()).toByte()
            val up = (row[index] - above[index]).toByte()
            byLeft[index + 1] = left
            byAbove[index + 1] = up
            leftSum += abs(left.toInt())
            aboveSum += abs(up.toInt())
        }
        above = row.also { row = above }
        return if (leftSum <= aboveSum) byLeft else byAbove
    }

    private fun onWhite(value: Int, alpha: Int): Byte =
        ((value * alpha + OPAQUE * (OPAQUE - alpha)) / OPAQUE.toFloat()).roundToInt().toByte()

    private companion object {
        const val COLORS = 3
        const val ALPHA_SHIFT = 24
        const val OPAQUE = 0xFF
        const val BY_LEFT: Byte = 1
        const val BY_ABOVE: Byte = 2
    }
}
