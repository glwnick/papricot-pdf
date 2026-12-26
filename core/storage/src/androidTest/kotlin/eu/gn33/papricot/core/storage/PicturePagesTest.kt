// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.random.Random

/** Pages made of pictures (docs/adr/0068-inserting-pages.md), drawn by Android's own PDF renderer. */
@RunWith(AndroidJUnit4::class)
class PicturePagesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "picture-pages").apply { mkdirs() }
    private val target = File(folder, "pages.pdf")

    @After
    fun tearDown() {
        val _ = folder.deleteRecursively()
    }

    /** Four colors, one in each quarter: red and green above, blue and yellow below. */
    private fun quarters(width: Int, height: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap {
        val pixels = IntArray(width * height) { index ->
            val isLeft = index % width < width / 2
            if (index / width < height / 2) if (isLeft) Color.RED else Color.GREEN else if (isLeft) Color.BLUE else Color.YELLOW
        }
        return Bitmap.createBitmap(pixels, width, height, config)
    }

    private fun written(name: String, bitmap: Bitmap, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): Uri {
        val file = File(folder, name)
        file.outputStream().use { check(bitmap.compress(format, 100, it)) }
        return Uri.fromFile(file)
    }

    /** A JPEG of [bitmap] that says the camera was held as [orientation]. */
    private fun photo(name: String, bitmap: Bitmap, orientation: Int): Uri {
        val uri = written(name, bitmap, Bitmap.CompressFormat.JPEG)
        val file = File(folder, name)
        val bytes = file.readBytes()
        val tiff = byteArrayOf(77, 77, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        val data = "Exif\u0000\u0000".encodeToByteArray() + tiff
        val exif = byteArrayOf(-1, 0xE1.toByte(), 0, (data.size + 2).toByte()) + data
        file.writeBytes(bytes.copyOf(2) + exif + bytes.copyOfRange(2, bytes.size))
        return uri
    }

    private fun write(vararg pictures: Uri) =
        PicturePages.write(context.contentResolver, pictures.toList(), target) { width, height -> PicturePage.fitted(width, height, PAPER) }

    /** Every page of [target], a point to a pixel, on white. */
    private fun drawn(): List<Bitmap> =
        PdfRenderer(ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
            List(renderer.pageCount) { index ->
                renderer.openPage(index).use { page ->
                    Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(Color.WHITE)
                        page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }

    /** The colors of the quarters of what is drawn in the middle of this page, whose shorter side a picture twice as long has half of. */
    private fun Bitmap.quarterColors(across: Int, down: Int): List<Int> = listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1).map { (x, y) ->
        getPixel(width / 2 + x * across / 4, height / 2 + y * down / 4)
    }

    private fun assertColors(message: String, found: List<Int>, vararg expected: Int) {
        found.zip(expected.toList()).forEach { (color, wanted) ->
            val difference = maxOf(
                abs(Color.red(color) - Color.red(wanted)),
                abs(Color.green(color) - Color.green(wanted)),
                abs(Color.blue(color) - Color.blue(wanted)),
            )
            assertWithMessage("$message: ${found.map(Integer::toHexString)}").that(difference).isAtMost(CLOSE)
        }
    }

    @Test
    fun eachPictureIsAPageOfItsOwnThatLiesAsItDoes() {
        write(
            written("wide.png", quarters(300, 150)),
            written("tall.jpg", quarters(150, 300), Bitmap.CompressFormat.JPEG),
            written("photo.jpg", quarters(300, 150), Bitmap.CompressFormat.JPEG),
        )
        val pages = drawn()
        assertThat(pages.map { it.width to it.height }).containsExactly(400 to 200, 200 to 400, 400 to 200).inOrder()
        assertColors("wide", pages[0].quarterColors(400, 200), Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        assertColors("tall", pages[1].quarterColors(200, 400), Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        assertColors("photo", pages[2].quarterColors(400, 200), Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
    }

    @Test
    fun aPhotoStandsAsTheCameraWasHeld() {
        val red = Color.RED
        val green = Color.GREEN
        val blue = Color.BLUE
        val yellow = Color.YELLOW
        val turned = mapOf(
            1 to intArrayOf(red, green, blue, yellow),
            2 to intArrayOf(green, red, yellow, blue),
            3 to intArrayOf(yellow, blue, green, red),
            4 to intArrayOf(blue, yellow, red, green),
            5 to intArrayOf(red, blue, green, yellow),
            6 to intArrayOf(blue, red, yellow, green),
            7 to intArrayOf(yellow, green, blue, red),
            8 to intArrayOf(green, yellow, red, blue),
        )
        write(*turned.keys.map { photo("photo$it.jpg", quarters(320, 160), it) }.toTypedArray())
        val pages = drawn()
        turned.values.forEachIndexed { index, colors ->
            val isOnItsSide = index >= 4
            val page = pages[index]
            assertThat(page.width > page.height).isEqualTo(!isOnItsSide)
            assertColors("orientation ${index + 1}", page.quarterColors(page.width, page.height), *colors)
        }
        // The place, the time and the camera stay with the photo.
        assertThat(target.readText(Charsets.ISO_8859_1)).doesNotContain("Exif")
    }

    @Test
    fun whatIsSeenThroughIsWhite() {
        val bitmap = Bitmap.createBitmap(200, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
        for (y in 200 until 400) for (x in 0 until 200) bitmap.setPixel(x, y, Color.argb(128, 0, 0, 0))
        write(written("glass.png", bitmap))
        val page = drawn().single()
        assertThat(page.getPixel(100, 100)).isEqualTo(Color.WHITE)
        assertThat(Color.red(page.getPixel(100, 300))).isIn(125..129)
    }

    @Test
    @Suppress("DEPRECATION")
    fun everyFormatOfPhonesIsReadAndNothingElseInItIsKept() {
        val heic = File(folder, "phone.heic")
        InstrumentationRegistry.getInstrumentation().context.assets.open("four-colors.heic").use { from ->
            heic.outputStream().use { from.copyTo(it) }
        }
        assertThat(heic.readText(Charsets.ISO_8859_1)).contains("44 26 N")
        val webp = written("picture.webp", quarters(256, 128), Bitmap.CompressFormat.WEBP)
        for (picture in listOf(Uri.fromFile(heic), webp)) {
            assertThat(PicturePages.isPicture(context.contentResolver, picture)).isTrue()
            write(picture)
            assertColors("$picture", drawn().single().quarterColors(400, 200), Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
            assertThat(target.readText(Charsets.ISO_8859_1)).doesNotContain("44 26 N")
        }
    }

    @Test
    fun aThumbnailIsSmallAndTurnedAsThePictureIs() {
        val resolver = context.contentResolver
        val photo = photo("turned.jpg", quarters(300, 150), orientation = 6)
        val small = checkNotNull(PicturePages.thumbnail(resolver, photo, 100))
        assertThat(small.width to small.height).isEqualTo(50 to 100)
        val tiny = checkNotNull(PicturePages.thumbnail(resolver, written("tiny.png", quarters(20, 10)), 100))
        assertThat(tiny.width).isEqualTo(20)
        assertThat(PicturePages.thumbnail(resolver, Uri.fromFile(File(folder, "gone.png")), 100)).isNull()
    }

    @Test
    fun aHugePictureIsMadeSmaller() {
        write(written("huge.png", Bitmap.createBitmap(6_000, 3_000, Bitmap.Config.RGB_565).apply { eraseColor(Color.BLUE) }))
        val (width, height) = Regex("/Width (\\d+) /Height (\\d+)").find(target.readText(Charsets.ISO_8859_1))!!.destructured
        assertThat(width.toInt() * height.toInt()).isIn(15_900_000..PicturePages.MAX_PIXELS)
        assertColors("huge", drawn().single().quarterColors(400, 200), Color.BLUE, Color.BLUE, Color.BLUE, Color.BLUE)
    }

    /** Noise cannot be made smaller, so these take as much memory as pictures ever do. */
    @Test
    fun theHeaviestPicturesFitIntoMemory() {
        val random = Random(1)
        val noise = Bitmap.createBitmap(4_000, 4_000, Bitmap.Config.ARGB_8888)
        val row = IntArray(noise.width)
        for (y in 0 until noise.height) {
            for (x in row.indices) row[x] = random.nextInt() or Color.BLACK
            noise.setPixels(row, 0, noise.width, 0, y, noise.width, 1)
        }
        val (png, jpeg) = written("noise.png", noise) to written("noise.jpg", noise, Bitmap.CompressFormat.JPEG)
        noise.recycle()
        write(png, jpeg)
        assertThat(drawn()).hasSize(2)
    }

    @Test
    fun aFileThatIsNoPictureIsNamed() {
        val good = written("good.png", quarters(20, 10))
        val text = File(folder, "text.png").apply { writeText("Not a picture at all") }
        // Begins as a JPEG, and ends in the middle of it.
        val cut = File(folder, "cut.jpg").apply { writeBytes(byteArrayOf(-1, 0xD8.toByte(), -1, 0xE0.toByte(), 0, 16)) }
        for (bad in listOf(text, cut, File(folder, "gone.png"))) {
            val thrown = assertThrows(UnreadablePictureException::class.java) { write(good, Uri.fromFile(bad)) }
            assertThat(thrown.index).isEqualTo(1)
        }
    }

    @Test
    fun aPictureIsToldFromOtherFilesByWhatIsInIt() {
        val resolver = context.contentResolver
        assertThat(PicturePages.isPicture(resolver, written("photo.pdf", quarters(20, 10), Bitmap.CompressFormat.JPEG))).isTrue()
        val pdf = File(folder, "scan.jpg").apply { writeText("%PDF-1.7") }
        val empty = File(folder, "empty.png").apply { writeBytes(ByteArray(0)) }
        for (other in listOf(pdf, empty)) assertThat(PicturePages.isPicture(resolver, Uri.fromFile(other))).isFalse()
        assertThrows(IOException::class.java) { PicturePages.isPicture(resolver, Uri.fromFile(File(folder, "gone.png"))) }
    }

    @Test
    fun itStopsWhenAsked() {
        val picture = written("good.png", quarters(20, 10))
        assertThrows(CancellationException::class.java) {
            PicturePages.write(context.contentResolver, listOf(picture), target, goesOn = { false }) { width, height ->
                PicturePage.fitted(width, height, PAPER)
            }
        }
    }

    private companion object {
        val PAPER = PageSize(200f, 400f)
        const val CLOSE = 12
    }
}
