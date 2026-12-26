// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.CompressingDocument
import eu.gn33.papricot.core.testing.engine.DocumentCompressingContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/** The compressing contract against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentCompressingTest : DocumentCompressingContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun compressingSource(): DocumentSource = context.assetSource(CompressingDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = context.assetSource(SmokeDocument.PROTECTED_ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @Test
    fun losslessPagesLookTheVerySame() = runTest {
        val session = document()
        val written = opened(write(compression(session), CompressionLevel.Lossless))
        for (page in 0 until CompressingDocument.PAGE_COUNT) {
            assertWithMessage("page $page").that(pixelsOf(written, page).contentEquals(pixelsOf(session, page))).isTrue()
        }
    }

    @Test
    fun theLettersOfFontsAreThoseUsed() = runTest {
        val before = context.assets.open(CompressingDocument.ASSET).use { it.readBytes() }
        val after = write(compression(document()), CompressionLevel.Lossless)
        read(after) { document ->
            val lengths = lengths(document, "FontFile")
            assertThat(lengths).hasSize(2)
            assertThat(lengths.max()).isLessThan(MOST_CUT_FONT_BYTES)
        }
        assertThat(after.length()).isLessThan(before.size * 2L / 3)
    }

    @Test
    fun aScanAndADrawingKeepEveryPixelAtTheSmallestLevel() = runTest {
        val session = document()
        val written = opened(write(compression(session), CompressionLevel.Smallest))
        assertThat(pixelsOf(written, CompressingDocument.SCAN).contentEquals(pixelsOf(session, CompressingDocument.SCAN))).isTrue()
        assertThat(pixelsOf(written, 1, CompressingDocument.DRAWING)).isEqualTo(pixelsOf(session, 1, CompressingDocument.DRAWING))
        assertThat(pixelsOf(written, 0).contentEquals(pixelsOf(session, 0))).isTrue()
    }

    @Test
    fun picturesStillLookAlikeAtTheSmallestLevel() = runTest {
        val session = document()
        for (level in listOf(CompressionLevel.Balanced, CompressionLevel.Smallest)) {
            val written = opened(write(compression(session), level))
            val (before, after) = listOf(session, written).map { pixelsOf(it, 1) }
            val apart = before.indices.sumOf { abs((before[it].toInt() and BYTE) - (after[it].toInt() and BYTE)).toLong() }
            assertWithMessage("the mean difference at $level").that(apart.toDouble() / before.size).isLessThan(MEAN_DIFFERENCE)
        }
    }

    @Test
    fun whatNothingUsesAndWhatIsThereTwiceIsGone() = runTest {
        val after = write(compression(document()), CompressionLevel.Lossless)
        read(after) { document ->
            val texts = (1 until document.countObjects()).map { number ->
                document.newIndirect(number, 0).using { it.resolve().using { found -> found.toString(true) } }
            }
            assertThat(texts.none { "Unused" in it }).isTrue()
            assertThat(texts.count { "/DCTDecode" in it }).isEqualTo(1)
        }
    }

    /** Readers go by the picture's own header, so what the dictionary says would shear it. */
    @Test
    fun aJpegThatIsNotWhatItsDictionarySaysStaysAsItIs() = runTest {
        val noise = Random(1)
        val pixels = IntArray(TRUE_WIDTH * TRUE_HEIGHT) { noise.nextInt() }
        val bitmap = Bitmap.createBitmap(pixels, TRUE_WIDTH, TRUE_HEIGHT, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val lies = listOf(
            "/Width $TRUE_HEIGHT /Height $TRUE_WIDTH /ColorSpace /DeviceRGB",
            "/Width $TRUE_WIDTH /Height $TRUE_HEIGHT /ColorSpace /DeviceGray",
        )
        val file = File.createTempFile("sheared", ".pdf", context.cacheDir)
        try {
            for (said in lies) {
                val content = "q 20 0 0 20 0 0 cm /X Do Q"
                val page = "/MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /XObject << /X 5 0 R >> >>"
                val picture = "/Type /XObject /Subtype /Image $said /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size}"
                val objects = listOf(
                    "<< /Type /Catalog /Pages 2 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R $page >>",
                    "<< /Length ${content.length} >>\nstream\n$content\nendstream",
                    "<< $picture >>\nstream\n${jpeg.toString(Charsets.ISO_8859_1)}\nendstream",
                )
                file.writeBytes(TestPdf.of(objects))
                val written = write(compression(opened(file)), CompressionLevel.Smallest).readBytes().toString(Charsets.ISO_8859_1)
                assertWithMessage("the picture that says $said").that(jpeg.toString(Charsets.ISO_8859_1) in written).isTrue()
            }
        } finally {
            check(file.delete())
        }
    }

    private fun read(file: File, check: (PDFDocument) -> Unit) {
        val document = PDFDocument.openDocument(file.path) as PDFDocument
        try {
            check(document)
        } finally {
            document.destroy()
        }
    }

    /** The lengths of the streams entries of fonts whose key starts with [key] refer to. */
    private fun lengths(document: PDFDocument, key: String): List<Int> = buildList {
        document.forEachReachable { number, text ->
            if ("/$key" !in text) return@forEachReachable
            document.newIndirect(number, 0).using { descriptor ->
                for (name in listOf("${key}2", "${key}3")) {
                    descriptor.get(name).using { file -> if (file.isStream) add(file.get("Length").using { it.asInteger() }) }
                }
            }
        }
    }

    private suspend fun pixelsOf(session: DocumentSession, page: Int, area: Rect? = null): ByteArray {
        val index = PageIndex(page)
        val whole = RenderRequest.wholePage(index, session.pageSize(index), ZOOM)
        val request = area?.let {
            val left = (it.left * ZOOM).toInt()
            val top = (it.top * ZOOM).toInt()
            RenderRequest(index, ZOOM, PixelRegion(left, top, (it.width * ZOOM).toInt(), (it.height * ZOOM).toInt()))
        }
        return session.render(request ?: whole).use { it.bytes() }
    }

    private companion object {
        const val TRUE_WIDTH = 240
        const val TRUE_HEIGHT = 160
        const val ZOOM = 2f
        const val BYTE = 0xFF

        /** The fonts of the document are about 20 KB, and use some twenty of their 190 letters. */
        const val MOST_CUT_FONT_BYTES = 6000
        const val MEAN_DIFFERENCE = 3.0
    }
}
