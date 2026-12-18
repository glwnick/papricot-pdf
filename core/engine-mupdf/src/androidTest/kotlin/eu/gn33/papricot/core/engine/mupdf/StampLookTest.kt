// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TestPictures
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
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
        const val PICTURE_SIDE = 20
        const val MIN_SHARE = 0.05f
        const val FULL_SHARE = 0.9f
        const val CHANNELS = 4
        const val BITS = 8
        const val BYTE = 0xFF
        const val TOLERANCE = 40
    }
}
