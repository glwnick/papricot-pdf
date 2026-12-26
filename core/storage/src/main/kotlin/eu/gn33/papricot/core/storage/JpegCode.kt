// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.OutputStream

/**
 * Codes of different lengths, as a JPEG defines them in [hex]: how many there are of each length from 1 to 16 bits, and then what
 * they stand for, the shortest first.
 */
internal class JpegCode(hex: String) {
    val definition: ByteArray = hex.chunked(2) { it.toString().toInt(HEX).toByte() }.toByteArray()
    private val codes = IntArray(VALUES)
    private val lengths = IntArray(VALUES)

    init {
        var code = 0
        var next = LENGTHS
        for (length in 1..LENGTHS) {
            repeat(definition[length - 1].toInt()) {
                val value = definition[next++].toInt() and (VALUES - 1)
                codes[value] = code++
                lengths[value] = length
            }
            code = code shl 1
        }
    }

    fun codeOf(value: Int): Int = codes[value]

    fun lengthOf(value: Int): Int = lengths[value]

    private companion object {
        const val HEX = 16
        const val LENGTHS = 16
        const val VALUES = 256
    }
}

/** Writes bits one after another to [out], the highest first. */
internal class JpegBits(private val out: OutputStream) {
    private var held = 0L
    private var count = 0

    /** Writes the code of [value] in [code]. */
    fun write(code: JpegCode, value: Int) = put(code.codeOf(value), code.lengthOf(value))

    /** Writes [number], which has [size] bits; one below zero is written as one less, whose highest bit is 0 then. */
    fun write(number: Int, size: Int) = put(if (number < 0) number - 1 else number, size)

    private fun put(value: Int, size: Int) {
        held = (held shl size) or (value.toLong() and ((1L shl size) - 1))
        count += size
        while (count >= Byte.SIZE_BITS) {
            count -= Byte.SIZE_BITS
            val byte = (held shr count).toInt() and BYTE
            out.write(byte)
            // A byte that looks like the start of a marker is told apart by a 0 after it.
            if (byte == BYTE) out.write(0)
        }
    }

    /** Fills the last byte with ones. */
    fun flush() {
        if (count > 0) put(-1, Byte.SIZE_BITS - count)
    }

    private companion object {
        const val BYTE = 0xff
    }
}

/** The cosine transform of blocks of 8 by 8, by the method of Arai, Agui and Nakajima, which leaves its results scaled. */
internal class JpegTransform {
    private val sums = FloatArray(HALF)
    private val rests = FloatArray(HALF)

    fun apply(block: FloatArray) {
        for (row in 0 until SIDE) line(block, row * SIDE, 1)
        for (column in 0 until SIDE) line(block, column, SIDE)
    }

    /** Transforms the 8 values from [start], [step] apart. */
    private fun line(values: FloatArray, start: Int, step: Int) {
        for (at in 0 until HALF) {
            val one = values[start + at * step]
            val other = values[start + (SIDE - 1 - at) * step]
            sums[at] = one + other
            rests[at] = one - other
        }
        evens()
        odds()
        for (at in 0 until HALF) {
            values[start + at * 2 * step] = sums[at]
            values[start + (at * 2 + 1) * step] = rests[at]
        }
    }

    /** Turns the [sums] into the results 0, 2, 4 and 6. */
    private fun evens() {
        val (sum0, sum1, sum2) = sums
        val sum3 = sums[LAST]
        val inner = sum1 + sum2
        val outer = sum0 - sum3
        val turned = (sum1 - sum2 + outer) * HALF_TURN
        sums[0] = sum0 + sum3 + inner
        sums[1] = outer + turned
        sums[2] = sum0 + sum3 - inner
        sums[LAST] = outer - turned
    }

    /** Turns the [rests] into the results 1, 3, 5 and 7. */
    private fun odds() {
        val (rest0, rest1, rest2) = rests
        val rest3 = rests[LAST]
        val low = rest3 + rest2
        val high = rest1 + rest0
        val shared = (low - high) * FIRST_TURN
        val lower = SECOND_TURN * low + shared
        val higher = THIRD_TURN * high + shared
        val middle = (rest2 + rest1) * HALF_TURN
        val above = rest0 + middle
        val below = rest0 - middle
        rests[0] = above + higher
        rests[1] = below - lower
        rests[2] = below + lower
        rests[LAST] = above - higher
    }

    private companion object {
        const val SIDE = 8
        const val HALF = 4
        const val LAST = HALF - 1
        const val HALF_TURN = 0.70710677f
        const val FIRST_TURN = 0.38268343f
        const val SECOND_TURN = 0.5411961f
        const val THIRD_TURN = 1.306563f
    }
}
