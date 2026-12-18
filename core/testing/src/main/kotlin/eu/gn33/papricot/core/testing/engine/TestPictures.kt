// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Pictures for tests, written byte by byte, as neither the JVM's nor Android's image classes run on both. */
object TestPictures {
    /** A PNG [width] by [height] pixels of one opaque [color] (`0xRRGGBB`). */
    fun png(width: Int, height: Int, color: Int): ByteArray {
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use { deflated ->
            repeat(height) {
                // Each row starts with its filter: none.
                deflated.write(0)
                repeat(width) {
                    deflated.write(color shr RED_SHIFT and BYTE)
                    deflated.write(color shr GREEN_SHIFT and BYTE)
                    deflated.write(color and BYTE)
                }
            }
        }
        val header = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(width)
                it.writeInt(height)
                it.writeByte(BIT_DEPTH)
                it.writeByte(TRUE_COLOR)
                // Deflate compression, adaptive filtering, no interlacing.
                it.writeByte(0)
                it.writeByte(0)
                it.writeByte(0)
            }
        }.toByteArray()
        return ByteArrayOutputStream().also { png ->
            png.write(SIGNATURE)
            DataOutputStream(png).use { out ->
                chunk(out, "IHDR", header)
                chunk(out, "IDAT", pixels.toByteArray())
                chunk(out, "IEND", ByteArray(0))
            }
        }.toByteArray()
    }

    private fun chunk(out: DataOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.encodeToByteArray()
        out.writeInt(data.size)
        out.write(typeBytes)
        out.write(data)
        out.writeInt(CRC32().apply { update(typeBytes) }.apply { update(data) }.value.toInt())
    }

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private const val BIT_DEPTH = 8
    private const val TRUE_COLOR = 2
    private const val BYTE = 0xFF
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
}
