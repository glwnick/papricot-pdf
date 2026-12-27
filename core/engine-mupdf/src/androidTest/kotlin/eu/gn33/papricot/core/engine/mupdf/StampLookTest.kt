// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TestPictures
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * How MuPDF draws the stamps the engine makes (docs/adr/0046-outline-stamps-flattening.md): words in their color inside
 * their frame, in any script, and a picture over the whole stamp.
 */
@RunWith(AndroidJUnit4::class)
class StampLookTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun wordsAreDrawnInTheirColorInsideTheStampInAnyScript() = runTest {
        for (title in listOf("APPROVED", "מאושר", "承認済み", "معتمد")) {
            MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
                session.edit(DocumentEdit.AddStamp(PAGE, BOX, Stamp.Words("SBApproved", title, "17 Dec 2026", PURPLE)))
                val bounds = session.annotations(PAGE).single().content.bounds
                val (inside, outside) = coloredPixels(session, bounds, PURPLE)
                // The frame and the letters: a good part of the stamp, and nothing outside it.
                assertWithMessage("$title: share of the stamp in its color").that(inside).isGreaterThan(MIN_SHARE)
                assertWithMessage("$title: pixels of its color outside it").that(outside).isEqualTo(0)
            }
        }
    }

    @Test
    fun eachLineReadsInItsOwnDirection() = runTest {
        MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
            // A Latin title over a Hebrew date: the date reads right to left, its day to the right of its year.
            session.edit(DocumentEdit.AddStamp(PAGE, BOX, Stamp.Words("SBApproved", "APPROVED", "17 בדצמ׳ 2026", PURPLE)))
            // Flattened, the stamp's letters are the page's text, with their places.
            session.edit(DocumentEdit.FlattenAllAnnotations)
            val layout = session.textLayout(PAGE)
            val day = layout.text.indexOf("17")
            val year = layout.text.indexOf("2026")
            assertWithMessage(layout.text).that(day).isAtLeast(0)
            assertWithMessage(layout.text).that(year).isAtLeast(0)
            assertWithMessage(layout.text).that(layout.quad(day).lowerLeft.x).isGreaterThan(layout.quad(year + 3).lowerRight.x)
            // The title still reads left to right.
            val title = layout.text.indexOf("APPROVED")
            assertThat(layout.quad(title).lowerLeft.x).isLessThan(layout.quad(title + 1).lowerLeft.x)
        }
    }

    @Test
    fun aPictureCoversTheWholeStamp() = runTest {
        MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
            session.edit(DocumentEdit.AddStamp(PAGE, BOX, Stamp.Picture(TestPictures.png(PICTURE_SIDE * 2, PICTURE_SIDE, PURPLE))))
            val bounds = session.annotations(PAGE).single().content.bounds
            val (inside, outside) = coloredPixels(session, bounds, PURPLE)
            assertThat(inside).isGreaterThan(FULL_SHARE)
            assertThat(outside).isEqualTo(0)
        }
    }

    @Test
    fun aSignatureIsDrawnWithItsDateBelowOrBesideIt() = runTest {
        val image = TestPictures.png(PICTURE_SIDE * SIGNATURE_RATIO, PICTURE_SIDE, PURPLE)
        for ((box, isBelow) in listOf(Rect(100f, 400f, 244f, 460f) to true, Rect(100f, 400f, 400f, 425f) to false)) {
            for (date in listOf("25 Dec 2026", "25 בדצמ׳ 2026", "2026年12月25日")) {
                MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
                    session.edit(DocumentEdit.AddStamp(PAGE, box, Stamp.Signature(image, "Signature", date, DATE_COLOR)))
                    val bounds = session.annotations(PAGE).single().content.bounds
                    val signature = boundsOf(session, PURPLE)
                    val written = boundsOf(session, DATE_COLOR)
                    val name = "$date in $box"
                    if (isBelow) {
                        assertWithMessage(name).that(written.top).isAtLeast(signature.bottom - 1)
                    } else {
                        assertWithMessage(name).that(written.left).isAtLeast(signature.right - 1)
                    }
                    // In its own proportions, and all of it within the stamp.
                    assertWithMessage(name).that(signature.width / signature.height).isWithin(SHAPE_TOLERANCE).of(SIGNATURE_RATIO.toFloat())
                    for (part in listOf(signature, written)) {
                        assertWithMessage(name).that(part.left).isAtLeast(bounds.left - 1)
                        assertWithMessage(name).that(part.top).isAtLeast(bounds.top - 1)
                        assertWithMessage(name).that(part.right).isAtMost(bounds.right + 1)
                        assertWithMessage(name).that(part.bottom).isAtMost(bounds.bottom + 1)
                    }

                    // MuPDF draws a stamp it takes for a picture alone again without the rest, once it changes.
                    val stamp = session.annotations(PAGE).single().id
                    val moved = Placement(bounds, bounds.copy(top = bounds.top + MOVED, bottom = bounds.bottom + MOVED))
                    session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(stamp), moved))
                    assertWithMessage("$name, moved").that(boundsOf(session, DATE_COLOR).top).isWithin(1f).of(written.top + MOVED)
                }
            }
        }
    }

    /** MuPDF writes the pixels of a picture with a transparent background as they are: a page of them for a line of ink. */
    @Test
    fun picturesAreCompressedInTheFile() = runTest {
        val image = TestPictures.png(LARGE_SIDE, LARGE_SIDE, PURPLE)
        for (stamp in listOf(
            Stamp.Picture(image),
            Stamp.Signature(image, "Signature"),
            Stamp.Signature(image, "Signature", "25 Dec 2026")
        )) {
            MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
                session.edit(DocumentEdit.AddStamp(PAGE, BOX, stamp))
                val file = File.createTempFile("stamped", ".pdf", context.cacheDir)
                try {
                    val before = context.assets.open(SmokeDocument.ASSET).use { it.readBytes().size }
                    val saved = RandomAccessFile(file, "rw").let { session.save(FileDescriptorFile(file.name, it.fd, it)) }
                    assertThat(saved.size - before).isLessThan(LARGEST_ADDED)
                } finally {
                    file.delete()
                }
            }
        }
    }

    /** The box around everything drawn in [color], in points: drawn large, as thin strokes have few pixels of their own color. */
    private suspend fun boundsOf(session: DocumentSession, color: Int): Rect =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = ZOOM)).use { rendered ->
            val bytes = rendered.bytes()
            val drawn = (0 until rendered.width * rendered.height).filter { isNear(bytes, it * CHANNELS, color) }
            assertThat(drawn).isNotEmpty()
            val xs = drawn.map { it % rendered.width }
            val ys = drawn.map { it / rendered.width }
            Rect(xs.min() / ZOOM, ys.min() / ZOOM, (xs.max() + 1) / ZOOM, (ys.max() + 1) / ZOOM)
        }

    /** The share of [bounds] (shrunk by a pixel against smoothing) drawn in [color], and how many pixels outside it are. */
    private suspend fun coloredPixels(session: DocumentSession, bounds: Rect, color: Int): Pair<Float, Int> =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { rendered ->
            val bytes = rendered.bytes()
            var inside = 0
            var insideAll = 0
            var outside = 0
            for (pixel in 0 until rendered.width * rendered.height) {
                val (x, y) = pixel % rendered.width to pixel / rendered.width
                val matches = isNear(bytes, pixel * CHANNELS, color)
                val within = bounds.covers(x, y, -1)
                if (within) insideAll++
                if (within && matches) inside++
                if (!bounds.covers(x, y, 1) && matches) outside++
            }
            inside.toFloat() / insideAll to outside
        }

    /** Whether the pixel at [index] of [bytes] is [color], give or take [TOLERANCE]. */
    private fun isNear(bytes: ByteArray, index: Int, color: Int): Boolean = (0 until 3).all { channel ->
        val expected = color shr ((2 - channel) * BITS) and BYTE
        abs((bytes[index + channel].toInt() and BYTE) - expected) <= TOLERANCE
    }

    /** Whether the pixel at [x], [y] lies within these bounds made [margin] pixels larger on every side. */
    private fun Rect.covers(x: Int, y: Int, margin: Int): Boolean =
        x + 1 + margin > left && x < right + margin && y + 1 + margin > top && y < bottom + margin

    private companion object {
        val PAGE = PageIndex(0)

        /** On white paper, below the page's own green rectangle. */
        val BOX = Rect(100f, 400f, 300f, 500f)
        const val PURPLE = 0x7B1FA2
        const val LARGE_SIDE = 1_000

        /** A picture of one color, its place in the file, and a font for the date. */
        const val LARGEST_ADDED = 100_000L
        const val ZOOM = 4f
        const val DATE_COLOR = 0xC62828
        const val PICTURE_SIDE = 20
        const val MOVED = 100f
        const val SIGNATURE_RATIO = 3
        const val SHAPE_TOLERANCE = 0.25f
        const val MIN_SHARE = 0.05f
        const val FULL_SHARE = 0.9f
        const val CHANNELS = 4
        const val BITS = 8
        const val BYTE = 0xFF
        const val TOLERANCE = 40
    }
}
