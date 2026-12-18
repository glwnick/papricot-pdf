// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Pictures read to stamp with (docs/adr/0046-outline-stamps-flattening.md). */
@RunWith(AndroidJUnit4::class)
class StampPicturesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aLargePhotoIsMadeSmallerAndAJpeg() {
        val uri = written("photo.png", Bitmap.createBitmap(3_000, 1_500, Bitmap.Config.RGB_565).apply { eraseColor(Color.BLUE) })

        val picture = StampPictures.read(context.contentResolver, uri, MAX_BYTES)

        assertThat(picture.width to picture.height).isEqualTo(StampPictures.MAX_SIDE to StampPictures.MAX_SIDE / 2)
        assertThat(picture.bytes.take(JPEG.size)).isEqualTo(JPEG)
        val decoded = BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size)
        assertThat(decoded.width to decoded.height).isEqualTo(picture.width to picture.height)
    }

    @Test
    fun aPictureWithTransparencyStaysAPngAsLargeAsItWas() {
        val bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
        bitmap.setPixel(10, 10, Color.RED)
        val uri = written("signature.png", bitmap)

        val picture = StampPictures.read(context.contentResolver, uri, MAX_BYTES)

        assertThat(picture.width to picture.height).isEqualTo(300 to 200)
        assertThat(picture.bytes.take(PNG.size)).isEqualTo(PNG)
    }

    @Test
    fun aPictureIsMadeSmallerUntilItFits() {
        // Noise compresses badly: at full size it is far larger than the limit.
        val noise = Bitmap.createBitmap(1_000, 1_000, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(1)
        for (y in 0 until noise.height) for (x in 0 until noise.width) noise.setPixel(x, y, random.nextInt() or Color.BLACK)
        val uri = written("noise.png", noise)

        val picture = StampPictures.read(context.contentResolver, uri, SMALL_LIMIT)

        assertThat(picture.bytes.size).isAtMost(SMALL_LIMIT)
        assertThat(picture.width).isLessThan(1_000)
    }

    @Test
    fun aFileThatIsNoPictureThrows() {
        val file = File(context.cacheDir, "not-a-picture.png").apply { writeText("Not a picture at all") }
        assertThrows(IOException::class.java) { StampPictures.read(context.contentResolver, Uri.fromFile(file), MAX_BYTES) }
    }

    private fun written(name: String, bitmap: Bitmap): Uri {
        val file = File(context.cacheDir, name)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return Uri.fromFile(file)
    }

    private companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        const val SMALL_LIMIT = 200_000
        val JPEG = listOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val PNG = listOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
    }
}
