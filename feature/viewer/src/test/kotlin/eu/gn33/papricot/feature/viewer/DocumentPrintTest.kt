// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PdfVersion
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeBox
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class DocumentPrintTest {
    private val engine = FakeDocumentEngine()
    private lateinit var session: DocumentSession

    @After
    fun closeAndCheck() {
        if (::session.isInitialized) session.close()
        engine.assertNoLeaks()
    }

    @Test
    fun onlyAPlainPdfThatNeededNoRepairGoesAsItIs() {
        val plain = DocumentInfo(pageCount = 1, version = PdfVersion(1, 7))
        assertThat(PrintPlan.sendsOriginal(plain)).isTrue()
        val encrypted = plain.copy(security = DocumentSecurity(encryption = Encryption(EncryptionMethod.Aes, keyBits = 256)))
        assertThat(PrintPlan.sendsOriginal(encrypted)).isFalse()
        assertThat(PrintPlan.sendsOriginal(plain.copy(repaired = true))).isFalse()
        // A format other than PDF, or a file whose header the engine could not read.
        assertThat(PrintPlan.sendsOriginal(plain.copy(version = null))).isFalse()
    }

    @Test
    fun theJobIsNamedAsAPdf() {
        assertThat(PrintPlan.jobName("Report.pdf")).isEqualTo("Report.pdf")
        assertThat(PrintPlan.jobName("SCAN.PDF")).isEqualTo("SCAN.PDF")
        assertThat(PrintPlan.jobName("316")).isEqualTo("316.pdf")
    }

    @Test
    fun rangesBecomeEachPageOnceInOrder() {
        assertThat(PrintPlan.pages(listOf(PrintPlan.ALL_PAGES), pageCount = 4)).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(PrintPlan.pages(listOf(5..6, 0..1, 1..2), pageCount = 6)).containsExactly(0, 1, 2, 5).inOrder()
        assertThat(PrintPlan.ranges(listOf(0, 1, 2, 5, 7, 8))).containsExactly(0..2, 5..5, 7..8).inOrder()
        assertThat(PrintPlan.ranges(emptyList())).isEmpty()
    }

    @Test
    fun aPageRendersAtThePrintersResolutionForItsSizeOnPaper() {
        val letter = PageSize(612f, 792f)
        val letterPaper = PrintPaper(8_500, 11_000)
        assertThat(PrintPlan.zoom(letter, letterPaper, dpi = 300)).isWithin(1e-4f).of(300 / 72f)
        // At most 300 dpi, and 300 dpi when the printer does not say.
        assertThat(PrintPlan.zoom(letter, letterPaper, dpi = 600)).isWithin(1e-4f).of(300 / 72f)
        assertThat(PrintPlan.zoom(letter, letterPaper, dpi = null)).isWithin(1e-4f).of(300 / 72f)
        assertThat(PrintPlan.zoom(letter, letterPaper, dpi = 150)).isWithin(1e-4f).of(150 / 72f)
        assertThat(PrintPlan.zoom(letter, paper = null, dpi = 300)).isWithin(1e-4f).of(300 / 72f)
        // A0 on A4 paper is printed a quarter as wide, and rendered so.
        val a4Paper = PrintPaper(8_268, 11_693)
        val a0 = PageSize(2384f, 3370f)
        assertThat(PrintPlan.zoom(a0, a4Paper, dpi = 300) * a0.width / (300 / 72f)).isWithin(1f).of(595f)
        // A landscape page on portrait paper is not turned, as the print dialog shows it: it fits the paper's width.
        val landscape = PageSize(842f, 595f)
        assertThat(PrintPlan.zoom(landscape, a4Paper, dpi = 300)).isWithin(0.01f).of(8.268f * 72 / 842 * 300 / 72)
        // On paper the reader turned to landscape, it fills it.
        assertThat(PrintPlan.zoom(landscape, PrintPaper(11_693, 8_268), dpi = 300)).isWithin(0.01f).of(300 / 72f)
        // Never beyond what the engine renders.
        assertThat(PrintPlan.zoom(PageSize(3f, 3f), a4Paper, dpi = 300)).isEqualTo(RenderRequest.MAX_ZOOM)
    }

    @Test
    fun stripsCoverThePageEachSharingARowWithTheNext() {
        for ((width, height) in listOf(2550 to 3300, 1 to 1, 4000 to 1000, 4_000_001 to 3, 2480 to 1613)) {
            val strips = PrintPlan.strips(width, height)
            assertThat(strips.first().top).isEqualTo(0)
            assertThat(strips.last().let { it.top + it.height }).isEqualTo(height)
            for ((strip, next) in strips.zipWithNext()) assertThat(strip.top + strip.height).isEqualTo(next.top + 1)
            // A row wider than a strip may have makes a strip of its own, with the row it shares.
            val most = max(PrintPlan.STRIP_PIXELS.toLong(), width.toLong()) + width
            for (strip in strips) assertThat(width.toLong() * strip.height).isAtMost(most)
        }
        assertThat(PrintPlan.strips(2550, 3300)).hasSize(3)
    }

    @Test
    fun theOriginalFileGoesByteForByte() = runTest {
        val bytes = Random(7).nextBytes(200_000)
        val print = print(FakeDocument(List(3) { FakePage() }), original = { position, buffer -> read(bytes, position, buffer) })
        val out = ByteArrayOutputStream()
        val written = print.write(listOf(1..1), PrintPaper(8_500, 11_000), dpi = 300, out)
        assertThat(print.sendsOriginal).isTrue()
        assertThat(out.toByteArray()).isEqualTo(bytes)
        // The print dialog takes out the pages not chosen.
        assertThat(written).containsExactly(PrintPlan.ALL_PAGES)
        assertThat(engine.renderRequests).isEmpty()
    }

    @Test
    fun anOriginalThatCannotBeReadFails() = runTest {
        val print = print(FakeDocument(listOf(FakePage())), original = { _, _ -> throw IOException("Gone") })
        assertThat(
            failureOf { print.write(listOf(0..0), null, null, ByteArrayOutputStream()) }
        ).isInstanceOf(PrintFailure.Unreadable::class.java)
    }

    @Test
    fun onlyThePagesAskedForAreRenderedEachAtItsOwnSize() = runTest {
        val black = 0xFF000000.toInt()
        val pages = listOf(
            FakePage(size = PageSize(612f, 792f)),
            // The lower half is black.
            FakePage(size = PageSize(612f, 792f), boxes = listOf(FakeBox(Rect(0f, 396f, 612f, 792f), black))),
            FakePage(size = PageSize(842f, 595f)),
            FakePage(size = PageSize(612f, 792f)),
        )
        val print = print(FakeDocument(pages), original = null)
        val out = ByteArrayOutputStream()
        val written = print.write(listOf(1..2), PrintPaper(8_500, 11_000), dpi = 300, out)
        assertThat(written).containsExactly(1..2)
        assertThat(engine.renderRequests.map { it.page.value }.distinct()).containsExactly(1, 2).inOrder()

        val pdf = out.toString(Charsets.ISO_8859_1.name())
        assertThat(pdf).startsWith("%PDF-1.4")
        assertThat(Regex("/MediaBox \\[([^]]*)]").findAll(pdf).map { it.groupValues[1] }.toList())
            .containsExactly("0 0 612 792", "0 0 842 595").inOrder()
        assertThat(pdf).contains("/Count 2")
        // Letter at 300 dpi is 2550 by 3300 pixels, in three strips; the first is white, the last black.
        val images = Regex("stream\n(\\d+x\\d+ #[0-9a-f]{6})\nendstream").findAll(pdf).map { it.groupValues[1] }.toList()
        assertThat(images.take(3)).containsExactly("2550x1569 #ffffff", "2550x1569 #000000", "2550x164 #000000").inOrder()
    }

    @Test
    fun aDamagedPageSaysWhichItIs() = runTest {
        val print = print(FakeDocument(listOf(FakePage(), FakePage(damaged = true))), original = null)
        val failure = failureOf { print.write(listOf(PrintPlan.ALL_PAGES), null, null, ByteArrayOutputStream()) }
        assertThat((failure as PrintFailure.PageDamaged).number).isEqualTo(2)
    }

    @Test
    fun aWriteCancelledWhileAPageRendersIsCancelledNotFailed() = runTest {
        val rendering = CompletableDeferred<Unit>()
        engine.beforeRender = {
            rendering.complete(Unit)
            awaitCancellation()
        }
        val print = print(FakeDocument(listOf(FakePage())), original = null)
        var outcome: Throwable? = null
        val write = launch { outcome = failureOf { print.write(listOf(0..0), null, null, ByteArrayOutputStream()) } }
        rendering.await()
        write.cancel()
        write.join()
        // The print dialog cancels writes it no longer needs, as when the reader picks other paper: not a failure.
        assertThat(outcome).isInstanceOf(CancellationException::class.java)
        assertThat(outcome).isNotInstanceOf(PrintFailure::class.java)
    }

    @Test
    fun aMistakeOfTheAppIsNotReportedAsTheDocumentsFault() = runTest {
        session = engine.openOrFail(FakeDocument(listOf(FakePage())).asSource())
        val failing = StripEncoder { error("Cannot encode") }
        val print = DocumentPrint("fake.pdf", 1, session, original = null, failing)
        val failure = failureOf { print.write(listOf(0..0), null, null, ByteArrayOutputStream()) }
        assertThat(failure).isInstanceOf(IllegalStateException::class.java)
        assertThat(failure).isNotInstanceOf(PrintFailure::class.java)
    }

    @Test
    fun aDocumentClosedMeanwhileFails() = runTest {
        val print = print(FakeDocument(listOf(FakePage())), original = null)
        session.close()
        assertThat(
            failureOf { print.write(listOf(0..0), null, null, ByteArrayOutputStream()) }
        ).isInstanceOf(PrintFailure.Unreadable::class.java)
    }

    private suspend fun failureOf(block: suspend () -> Unit): Throwable? = try {
        block()
        null
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        e
    }

    private suspend fun print(document: FakeDocument, original: OriginalFile?): DocumentPrint {
        session = engine.openOrFail(document.asSource())
        return DocumentPrint("fake.pdf", document.pages.size, session, original, DescribingEncoder)
    }

    private fun read(bytes: ByteArray, position: Long, buffer: ByteArray): Int {
        if (position >= bytes.size) return -1
        // Short reads, as from a real file.
        val count = min(min(buffer.size, 1000), bytes.size - position.toInt())
        bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
        return count
    }

    /** "Encodes" a strip as its size and the color of its middle pixel. */
    private object DescribingEncoder : StripEncoder {
        override fun encode(pixels: RenderedPixels): ByteArray {
            val buffer = pixels.pixels
            val at = (pixels.height / 2) * pixels.rowBytes + (pixels.width / 2) * 4
            val color = (0..2).joinToString("") { "%02x".format(buffer.get(at + it).toInt() and 0xFF) }
            return "${pixels.width}x${pixels.height} #$color".toByteArray(Charsets.US_ASCII)
        }
    }
}
