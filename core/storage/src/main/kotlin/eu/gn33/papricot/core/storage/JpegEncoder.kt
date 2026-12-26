// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Writes a baseline JPEG (ITU T.81), as Android's own encoder needs the whole picture in memory. Colors keep the full resolution,
 * as pages are mostly text, whose edges halved colors blur.
 */
internal class JpegEncoder(private val out: OutputStream, private val width: Int, private val height: Int, dpi: Float) : PictureEncoder {
    /** The width in whole blocks; those beyond the edge repeat its last pixel. */
    private val across = (width + BLOCK - 1) / BLOCK * BLOCK
    private val bits = JpegBits(out)
    private val light = Channel(LIGHT_QUANTA, JpegCode(LIGHT_DC), JpegCode(LIGHT_AC))
    private val blue = Channel(COLOR_QUANTA, JpegCode(COLOR_DC), JpegCode(COLOR_AC))
    private val red = Channel(COLOR_QUANTA, blue.dc, blue.ac)

    private val source = ByteArray(width * PIXEL_BYTES)
    private val block = FloatArray(BLOCK * BLOCK)
    private val transform = JpegTransform()

    /** How many rows wait for enough of them to fill a row of blocks. */
    private var waiting = 0
    private var rows = 0

    init {
        require(width in 1..PictureFormat.MAX_SIDE && height in 1..PictureFormat.MAX_SIDE) { "Not a JPEG's size: $width by $height" }
        writeHeader(dpi.roundToInt().coerceIn(1, PictureFormat.MAX_SIDE))
    }

    private fun writeHeader(dpi: Int) {
        out.write(START)
        segment(APP0, "JFIF".toByteArray(Charsets.US_ASCII) + bytes(0, 1, 1, 1) + short(dpi) + short(dpi) + bytes(0, 0))
        for ((index, channel) in listOf(light, blue).withIndex()) {
            segment(QUANTA, bytes(index) + ByteArray(BLOCK * BLOCK) { channel.quanta[ZIGZAG[it]].toByte() })
        }
        segment(FRAME, bytes(BITS) + short(height) + short(width) + FRAME_CHANNELS)
        for ((index, channel) in listOf(light, blue).withIndex()) {
            segment(CODES, bytes(index) + channel.dc.definition)
            segment(CODES, bytes(AC_CLASS or index) + channel.ac.definition)
        }
        segment(SCAN, SCAN_CHANNELS)
    }

    override fun add(pixels: ByteBuffer, rowBytes: Int, count: Int) {
        check(rows + count <= height) { "More rows than the picture has" }
        val view = pixels.duplicate()
        repeat(count) { index ->
            view.at(index * rowBytes).get(source)
            convert(waiting * across)
            if (++waiting == BLOCK) writeBlocks()
        }
        rows += count
    }

    /** Puts the row read into the channels, from [start] of each. */
    private fun convert(start: Int) {
        for (x in 0 until across) {
            val at = minOf(x, width - 1) * PIXEL_BYTES
            val r = (source[at].toInt() and BYTE).toFloat()
            val g = (source[at + 1].toInt() and BYTE).toFloat()
            val b = (source[at + 2].toInt() and BYTE).toFloat()
            val y = LIGHT_RED * r + LIGHT_GREEN * g + LIGHT_BLUE * b
            light.samples[start + x] = y - MIDDLE
            blue.samples[start + x] = (b - y) * BLUE_SCALE
            red.samples[start + x] = (r - y) * RED_SCALE
        }
    }

    /** Writes the rows waiting, the last of them repeated where the picture ends. */
    private fun writeBlocks() {
        for (channel in listOf(light, blue, red)) {
            val last = (waiting - 1) * across
            for (row in waiting until BLOCK) channel.samples.copyInto(channel.samples, row * across, last, last + across)
        }
        for (x in 0 until across step BLOCK) {
            light.write(x)
            blue.write(x)
            red.write(x)
        }
        waiting = 0
    }

    override fun finish() {
        check(rows == height) { "$rows of $height rows" }
        if (waiting > 0) writeBlocks()
        bits.flush()
        out.write(END)
    }

    override fun close() = Unit

    private fun segment(marker: Int, content: ByteArray) {
        out.write(MARK)
        out.write(marker)
        out.write(short(content.size + 2))
        out.write(content)
    }

    /** Light, or one of the two colors, with [table] of how finely its parts are kept, and the codes of its numbers. */
    private inner class Channel(table: String, val dc: JpegCode, val ac: JpegCode) {
        val samples = FloatArray(across * BLOCK)
        val quanta = table.split(' ').map { ((it.toInt() * QUALITY_PERCENT + PERCENT / 2) / PERCENT).coerceIn(1, BYTE) }.toIntArray()

        /** What the transform's results are multiplied with: it leaves each scaled, which costs nothing here. */
        private val scales = FloatArray(BLOCK * BLOCK) { 1f / (quanta[it] * SCALE[it / BLOCK] * SCALE[it % BLOCK] * BLOCK) }
        private val numbers = IntArray(BLOCK * BLOCK)
        private var before = 0

        /** Writes the block that begins at [x]. */
        fun write(x: Int) {
            for (row in 0 until BLOCK) {
                val from = row * across + x
                samples.copyInto(block, row * BLOCK, from, from + BLOCK)
            }
            // Most of a page is empty paper.
            if (block.all { it == block[0] }) {
                writeFirst((block[0] * BLOCK / quanta[0]).roundToInt())
                bits.write(ac, END_OF_BLOCK)
                return
            }
            transform.apply(block)
            for (at in numbers.indices) numbers[at] = (block[ZIGZAG[at]] * scales[ZIGZAG[at]]).roundToInt()
            writeFirst(numbers[0])
            writeOthers()
        }

        /** The mean of a block is written as its difference from the one before. */
        private fun writeFirst(mean: Int) {
            val difference = mean - before
            before = mean
            val size = sizeOf(difference)
            bits.write(dc, size)
            bits.write(difference, size)
        }

        private fun writeOthers() {
            var zeros = 0
            for (at in 1 until numbers.size) {
                val number = numbers[at]
                if (number == 0) {
                    zeros++
                    continue
                }
                while (zeros > MAX_ZEROS) {
                    bits.write(ac, SIXTEEN_ZEROS)
                    zeros -= MAX_ZEROS + 1
                }
                val size = sizeOf(number)
                bits.write(ac, (zeros shl HALF_BYTE) or size)
                bits.write(number, size)
                zeros = 0
            }
            if (zeros > 0) bits.write(ac, END_OF_BLOCK)
        }
    }

    private companion object {
        const val BLOCK = 8
        const val BITS = 8
        const val BYTE = 0xff
        const val HALF_BYTE = 4
        const val MIDDLE = 128f

        /** The tables below are those of quality 50; this makes them those of quality 92. */
        const val QUALITY_PERCENT = 16
        const val PERCENT = 100

        const val LIGHT_RED = 0.299f
        const val LIGHT_GREEN = 0.587f
        const val LIGHT_BLUE = 0.114f
        const val BLUE_SCALE = 0.564334f
        const val RED_SCALE = 0.713267f

        const val MARK = 0xff
        const val APP0 = 0xe0
        const val QUANTA = 0xdb
        const val FRAME = 0xc0
        const val CODES = 0xc4
        const val SCAN = 0xda
        const val AC_CLASS = 0x10
        val START = bytes(MARK, 0xd8)
        val END = bytes(MARK, 0xd9)

        /** The three channels: the number of each, one sample per pixel, and its table of quanta. */
        val FRAME_CHANNELS = bytes(3, 1, 0x11, 0, 2, 0x11, 1, 3, 0x11, 1)

        /** Each channel with its tables of codes; all numbers of a block come in one go. */
        val SCAN_CHANNELS = bytes(3, 1, 0, 2, 0x11, 3, 0x11, 0, BLOCK * BLOCK - 1, 0)

        const val END_OF_BLOCK = 0
        const val SIXTEEN_ZEROS = 0xf0
        const val MAX_ZEROS = 15

        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        fun short(value: Int) = bytes(value shr Byte.SIZE_BITS, value)

        /** How many bits [number] has without its sign. */
        fun sizeOf(number: Int): Int = Int.SIZE_BITS - kotlin.math.abs(number).countLeadingZeroBits()

        /** What the transform leaves the results of each row and column multiplied by. */
        val SCALE = floatArrayOf(1f, 1.3870399f, 1.306563f, 1.1758756f, 1f, 0.78569496f, 0.5411961f, 0.27589938f)

        /** The order in which a block's numbers are written: the finer, the later. */
        val ZIGZAG: IntArray = (0 until BLOCK * BLOCK).sortedWith(
            compareBy<Int> { it / BLOCK + it % BLOCK }.thenBy { if ((it / BLOCK + it % BLOCK) % 2 == 0) -(it / BLOCK) else it / BLOCK },
        ).toIntArray()

        // The tables of the standard's annex K, as nearly every encoder has them.
        const val LIGHT_QUANTA = "16 11 10 16 24 40 51 61 12 12 14 19 26 58 60 55 14 13 16 24 40 57 69 56 14 17 22 29 51 87 80 62 " +
            "18 22 37 56 68 109 103 77 24 35 55 64 81 104 113 92 49 64 78 87 103 121 120 101 72 92 95 98 112 100 103 99"
        const val COLOR_QUANTA = "17 18 24 47 99 99 99 99 18 21 26 66 99 99 99 99 24 26 56 99 99 99 99 99 47 66 99 99 99 99 99 99 " +
            "99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99"
        const val LIGHT_DC = "00010501010101010100000000000000000102030405060708090a0b"
        const val COLOR_DC = "00030101010101010101010000000000000102030405060708090a0b"
        const val LIGHT_AC = "0002010303020403050504040000017d" +
            "01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a34353637" +
            "38393a434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3" +
            "a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa"
        const val COLOR_AC = "00020102040403040705040400010277" +
            "000102031104052131061241510761711322328108144291a1b1c109233352f0156272d10a162434e125f11718191a262728292a3536" +
            "3738393a434445464748494a535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999a" +
            "a2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa"
    }
}
