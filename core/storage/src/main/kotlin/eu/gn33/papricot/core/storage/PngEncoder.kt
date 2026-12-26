// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.roundToInt

/** Writes a PNG (W3C's "Portable Network Graphics Specification") of three bytes per pixel. */
internal class PngEncoder(private val out: OutputStream, private val width: Int, private val height: Int, dpi: Float) : PictureEncoder {
    private val deflater = Deflater()
    private val packed = ByteArray(CHUNK_BYTES)
    private val source = ByteArray(width * PIXEL_BYTES)
    private var row = ByteArray(width * COLORS)
    private var above = ByteArray(width * COLORS)

    /** The row as each filter leaves it, with the filter's number in front. */
    private val filtered = Array(FILTERS) { filter -> ByteArray(width * COLORS + 1).also { it[0] = filter.toByte() } }
    private var rows = 0

    init {
        require(width > 0 && height > 0) { "No picture: $width by $height" }
        out.write(SIGNATURE)
        val header = ByteBuffer.allocate(HEADER_BYTES).putInt(width).putInt(height).put(BITS).put(TRUE_COLOR)
        chunk("IHDR", header.array())
        // The colors are those of screens, drawn as they are seen.
        chunk("sRGB", byteArrayOf(0))
        val perMeter = (dpi / METERS_PER_INCH).roundToInt()
        chunk("pHYs", ByteBuffer.allocate(DENSITY_BYTES).putInt(perMeter).putInt(perMeter).put(1).array())
    }

    override fun add(pixels: ByteBuffer, rowBytes: Int, count: Int) {
        check(rows + count <= height) { "More rows than the picture has" }
        val view = pixels.duplicate()
        repeat(count) { index ->
            view.at(index * rowBytes).get(source)
            for (pixel in 0 until width) {
                for (color in 0 until COLORS) row[pixel * COLORS + color] = source[pixel * PIXEL_BYTES + color]
            }
            deflate(bestFiltered())
            row = above.also { above = row }
        }
        rows += count
    }

    override fun finish() {
        check(rows == height) { "$rows of $height rows" }
        deflater.finish()
        while (!deflater.finished()) writePacked()
        chunk("IEND", ByteArray(0))
    }

    override fun close() = deflater.end()

    /** The row with the filter that leaves the smallest numbers, which pack best as a rule. */
    private fun bestFiltered(): ByteArray {
        val sums = IntArray(FILTERS)
        for (at in row.indices) {
            val value = row[at].toInt()
            val left = if (at < COLORS) 0 else row[at - COLORS].toInt()
            sums[NONE] += put(NONE, at, value)
            sums[SUB] += put(SUB, at, value - left)
            sums[UP] += put(UP, at, value - above[at])
        }
        return filtered[sums.indices.minBy { sums[it] }]
    }

    private fun put(filter: Int, at: Int, value: Int): Int {
        val byte = value.toByte()
        filtered[filter][at + 1] = byte
        return abs(byte.toInt())
    }

    private fun deflate(bytes: ByteArray) {
        deflater.setInput(bytes)
        while (!deflater.needsInput()) writePacked()
    }

    private fun writePacked() {
        val size = deflater.deflate(packed)
        if (size > 0) chunk("IDAT", packed, size)
    }

    private fun chunk(name: String, data: ByteArray, size: Int = data.size) {
        val type = name.toByteArray(Charsets.US_ASCII)
        val sum = CRC32().apply {
            update(type)
            update(data, 0, size)
        }
        out.write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(size).array())
        out.write(type)
        out.write(data, 0, size)
        out.write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(sum.value.toInt()).array())
    }

    private companion object {
        val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        const val HEADER_BYTES = 13
        const val DENSITY_BYTES = 9
        const val CHUNK_BYTES = 64 * 1024
        const val BITS: Byte = 8
        const val TRUE_COLOR: Byte = 2
        const val COLORS = 3
        const val METERS_PER_INCH = 0.0254f

        const val NONE = 0
        const val SUB = 1
        const val UP = 2
        const val FILTERS = 3
    }
}
