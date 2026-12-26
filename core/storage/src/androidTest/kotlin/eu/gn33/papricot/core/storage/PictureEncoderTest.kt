// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Pictures written row by row, read again by Android (docs/adr/0072-pdf-to-pictures.md). */
@RunWith(AndroidJUnit4::class)
class PictureEncoderTest {
    /** Encodes a picture of [size] whose pixel at x, y is [color], in strips of [rows] rows, with some bytes after each row. */
    private fun encoded(format: PictureFormat, size: Pair<Int, Int>, rows: Int = 7, color: (Int, Int) -> Int): ByteArray {
        val (width, height) = size
        val out = ByteArrayOutputStream()
        format.encoder(out, width, height, dpi = 300f).use { picture ->
            for (top in 0 until height step rows) {
                val count = minOf(rows, height - top)
                picture.add(strip(width, count) { x, y -> color(x, top + y) }, width * 4 + SPARE, count)
            }
            picture.finish()
        }
        return out.toByteArray()
    }

    private fun strip(width: Int, count: Int, color: (Int, Int) -> Int): ByteBuffer {
        val rowBytes = width * 4 + SPARE
        val strip = ByteBuffer.allocateDirect(rowBytes * count)
        for (pixel in 0 until width * count) {
            val (x, y) = pixel % width to pixel / width
            val argb = color(x, y)
            val channels = listOf(Color.red(argb), Color.green(argb), Color.blue(argb), 255)
            channels.forEachIndexed { at, value -> strip.put(y * rowBytes + x * 4 + at, value.toByte()) }
        }
        return strip.asReadOnlyBuffer()
    }

    private fun decoded(bytes: ByteArray): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))

    /** How far the colors of [bitmap] are from [color] at most. */
    private fun farthest(bitmap: Bitmap, color: (Int, Int) -> Int): Int {
        var most = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val (now, was) = bitmap.getPixel(x, y) to color(x, y)
                for (shift in listOf(0, 8, 16)) most = maxOf(most, abs((now shr shift and 255) - (was shr shift and 255)))
            }
        }
        return most
    }

    private val smooth = { x: Int, y: Int -> Color.rgb((x * 3).coerceAtMost(255), (y * 2).coerceAtMost(255), ((x + y)).coerceAtMost(255)) }
    private val noise = List(SIDE * SIDE) { Random(it).nextInt() }.let { all -> { x: Int, y: Int -> all[y % SIDE * SIDE + x % SIDE] } }

    @Test
    fun aPngHasEveryPixelAsItWas() {
        for ((width, height) in SIZES) {
            for (color in listOf(smooth, noise)) {
                val bitmap = decoded(encoded(PictureFormat.Png, width to height, color = color))
                assertThat(bitmap.width to bitmap.height).isEqualTo(width to height)
                assertWithMessage("$width by $height").that(farthest(bitmap, color)).isEqualTo(0)
            }
        }
    }

    @Test
    fun aJpegIsCloseToWhatWasThere() {
        for ((width, height) in SIZES) {
            val bitmap = decoded(encoded(PictureFormat.Jpeg, width to height, color = smooth))
            assertThat(bitmap.width to bitmap.height).isEqualTo(width to height)
            assertWithMessage("$width by $height").that(farthest(bitmap, smooth)).isAtMost(8)
        }
        // Colors without any order need the longest codes there are.
        val wild = decoded(encoded(PictureFormat.Jpeg, SIDE to SIDE, rows = 64, color = noise))
        assertThat(farthest(wild, noise)).isAtMost(60)
    }

    @Test
    fun emptyPaperStaysWhiteAndBlackStaysBlack() {
        val color = { x: Int, y: Int -> if (x in 100..199 && y >= 40) Color.BLACK else Color.WHITE }
        val bytes = encoded(PictureFormat.Jpeg, 1_000 to 1_000, rows = 300, color = color)
        val bitmap = decoded(bytes)
        assertThat(bitmap.getPixel(0, 0)).isEqualTo(Color.WHITE)
        assertThat(bitmap.getPixel(999, 999)).isEqualTo(Color.WHITE)
        assertThat(bitmap.getPixel(150, 500)).isEqualTo(Color.BLACK)
        // An empty block takes 14 bits.
        assertThat(bytes.size).isLessThan(BLOCKS * 2)
    }

    @Test
    fun theFilesSayHowLargeTheyAreOnPaper() {
        val jpeg = encoded(PictureFormat.Jpeg, 10 to 10, color = smooth)
        // JFIF: dots per inch, 300 both ways.
        assertThat(jpeg.slice(13..17).map { it.toInt() and 255 }).containsExactly(1, 1, 44, 1, 44).inOrder()
        val png = ByteBuffer.wrap(encoded(PictureFormat.Png, 10 to 10, color = smooth))
        val density = png.array().toString(Charsets.ISO_8859_1).indexOf("pHYs")
        assertThat(png.getInt(density + 4)).isEqualTo((300 / 0.0254).roundToInt())
        assertThat(png.get(density + 12)).isEqualTo(1)
    }

    @Test
    fun aPictureWithoutAllItsRowsIsNoPicture() {
        for (format in PictureFormat.entries) {
            format.encoder(ByteArrayOutputStream(), 8, 8, 72f).use { picture ->
                picture.add(ByteBuffer.allocate(8 * 4 * 7), 8 * 4, 7)
                assertThrows(IllegalStateException::class.java) { picture.finish() }
                assertThrows(IllegalStateException::class.java) { picture.add(ByteBuffer.allocate(8 * 4 * 2), 8 * 4, 2) }
            }
        }
    }

    private companion object {
        const val SIDE = 64
        const val SPARE = 12
        const val BLOCKS = 125 * 125
        val SIZES = listOf(1 to 1, 8 to 8, 7 to 9, 64 to 17, 85 to 127)
    }
}
