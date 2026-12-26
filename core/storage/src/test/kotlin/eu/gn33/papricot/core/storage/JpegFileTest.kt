// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class JpegFileTest {
    private val frame = segment(0xC0, byteArrayOf(8, 0, 20, 0, 30, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1))
    private val tables = segment(0xDB, ByteArray(65) { 1 })

    /** Drawn data, with a stuffed byte and a restart in it, as they are told from markers. */
    private val scan = segment(0xDA, byteArrayOf(3, 1, 0, 2, 0x11, 3, 0x11, 0, 63, 0)) + bytes(1, 2, 0xFF, 0, 3, 0xFF, 0xD3, 4)
    private val start = bytes(0xFF, 0xD8)
    private val end = bytes(0xFF, 0xD9)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun segment(kind: Int, data: ByteArray): ByteArray =
        bytes(0xFF, kind, data.size + 2 shr 8, data.size + 2 and 0xFF) + data

    /** EXIF data that says how the camera was held, and a place. */
    private fun exif(orientation: Int, little: Boolean): ByteArray {
        fun short(value: Int) = if (little) bytes(value and 0xFF, value shr 8) else bytes(value shr 8, value and 0xFF)
        fun long(value: Int) = if (little) short(value) + short(0) else short(0) + short(value)
        val header = (if (little) "II" else "MM").encodeToByteArray() + short(42) + long(8)
        val other = short(0x010E) + short(2) + long(4) + "GPS\u0000".encodeToByteArray()
        val turned = short(0x0112) + short(3) + long(1) + short(orientation) + short(0)
        return "Exif\u0000\u0000".encodeToByteArray() + header + short(2) + other + turned + long(0)
    }

    private fun String.isIn(bytes: ByteArray) = this in String(bytes, Charsets.ISO_8859_1)

    @Test
    fun onlyThePictureIsKept() {
        val file = start + segment(0xE0, "JFIF\u0000".encodeToByteArray() + bytes(1, 2, 0, 0, 1, 0, 1, 1, 1, 9, 9, 9)) +
            segment(0xE1, exif(1, little = true)) + segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000SECRET".encodeToByteArray()) +
            segment(0xED, "Photoshop SECRET".encodeToByteArray()) + segment(0xFE, "SECRET".encodeToByteArray()) +
            tables + frame + scan + tables + scan + end + "SECRET film".encodeToByteArray()
        val read = JpegFile.read(file)!!
        assertThat(listOf(read.width, read.height, read.colors.components)).containsExactly(30, 20, 3).inOrder()
        assertThat(read.turn).isEqualTo(PictureTurn.None)
        for (gone in listOf("SECRET", "GPS", "Exif", "\u0009\u0009\u0009")) assertWithMessage(gone).that(gone.isIn(read.data)).isFalse()
        val jfif = segment(0xE0, "JFIF\u0000".encodeToByteArray() + bytes(1, 1, 0, 0, 1, 0, 1, 0, 0))
        assertThat(read.data).isEqualTo(start + jfif + tables + frame + scan + tables + scan + end)
    }

    @Test
    fun howTheCameraWasHeldIsRead() {
        for (orientation in 1..8) {
            for (little in listOf(true, false)) {
                val file = start + segment(0xE1, exif(orientation, little)) + tables + frame + scan + end
                assertThat(JpegFile.read(file)!!.turn).isEqualTo(PictureTurn.entries[orientation - 1])
            }
        }
        for (odd in listOf(0, 9, 700)) {
            val file = start + segment(0xE1, exif(odd, little = false)) + tables + frame + scan + end
            assertThat(JpegFile.read(file)!!.turn).isEqualTo(PictureTurn.None)
        }
    }

    @Test
    fun aProfileInPartsIsPutTogether() {
        val profile = ByteArray(300) { it.toByte() }.also { "RGB ".encodeToByteArray().copyInto(it, 16) }
        fun part(number: Int, count: Int, from: Int, to: Int) =
            segment(0xE2, "ICC_PROFILE\u0000".encodeToByteArray() + bytes(number, count) + profile.copyOfRange(from, to))
        val rest = tables + frame + scan + end
        assertThat(JpegFile.read(start + part(2, 2, 200, 300) + part(1, 2, 0, 200) + rest)!!.colors.profile).isEqualTo(profile)
        assertThat(JpegFile.read(start + part(2, 2, 200, 300) + rest)!!.colors.profile).isNull()
        assertThat(JpegFile.read(start + rest)!!.colors.profile).isNull()
        val gray = segment(0xC0, byteArrayOf(8, 0, 20, 0, 30, 1, 1, 0x11, 0))
        // Of colors, for a picture without.
        val read = JpegFile.read(start + part(1, 1, 0, 300) + tables + gray + scan + end)!!
        assertThat(read.colors.profile).isNull()
        assertThat(read.colors.components).isEqualTo(1)
    }

    @Test
    fun whatAPdfCannotHoldIsLeftToTheDecoder() {
        val inks = segment(0xC0, byteArrayOf(8, 0, 20, 0, 30, 4) + ByteArray(12))
        val arithmetic = segment(0xC9, frame.copyOfRange(4, frame.size))
        val empty = segment(0xC0, byteArrayOf(8, 0, 0, 0, 30, 3) + ByteArray(9))
        val whole = start + tables + frame + scan + end
        val files = mapOf(
            "four inks" to start + tables + inks + scan + end,
            "another code" to start + tables + arithmetic + scan + end,
            "no height" to start + tables + empty + scan + end,
            "no frame" to start + tables + scan + end,
            "a PNG" to bytes(0x89, 0x50, 0x4E, 0x47),
            "nothing" to ByteArray(0),
        )
        for ((name, file) in files) assertWithMessage(name).that(JpegFile.read(file)).isNull()
        for (length in whole.indices) assertWithMessage("$length bytes").that(JpegFile.read(whole.copyOf(length))).isNull()
        assertThat(JpegFile.read(whole)).isNotNull()
    }
}
