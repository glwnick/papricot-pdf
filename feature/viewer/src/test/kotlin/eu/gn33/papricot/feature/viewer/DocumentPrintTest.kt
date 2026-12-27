// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PdfVersion
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeBox
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class DocumentPrintTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeDocumentEngine()
    private lateinit var session: DocumentSession

    @After
    fun closeAndCheck() {
        if (::session.isInitialized) session.close()
        engine.assertNoLeaks()
        assertWithMessage("private files left behind").that(folder.root.list()).isEmpty()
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
        assertThat(print.dependsOnPaper).isFalse()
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
        val print = print(noPdf(pages), original = null)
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
        val print = print(noPdf(listOf(FakePage(), FakePage(damaged = true))), original = null)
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
        val print = print(noPdf(listOf(FakePage())), original = null)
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
        val print = prints(noPdf(listOf(FakePage())), original = null, encoder = { error("Cannot encode") }).job()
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

    @Test
    fun whatIsOverThePagesGoesAsPartOfThemInACopy() = runTest {
        val prints = prints(FakeDocument(listOf(MARKED)), original = { _, _ -> error("Other readers may leave the mark out") })
        assertThat(prints.hasAnnotations()).isTrue()
        assertThat(copyOf(prints.job())).isEqualTo(Copy(pages = 1, overPages = 0, middle = "#00ff00"))
    }

    @Test
    fun annotationsAreLeftOutIfTheReaderSaysSo() = runTest {
        val copy = copyOf(prints(FakeDocument(listOf(MARKED)), original = null).job(annotations = false))
        assertThat(copy).isEqualTo(Copy(pages = 1, overPages = 0, middle = "#ffffff"))
    }

    @Test
    fun aFormAndAnEditedDocumentGoAsACopyToo() = runTest {
        val unread = PrintableFile { _, _ -> error("The file does not show what is printed") }
        val form = prints(FormsDocument.fake, original = unread)
        assertThat(form.hasAnnotations()).isFalse()
        assertThat(copyOf(form.job()).overPages).isEqualTo(0)
        session.close()
        assertThat(copyOf(prints(FakeDocument(listOf(FakePage())), original = unread, isOriginal = false).job()).pages).isEqualTo(1)
    }

    @Test
    fun aDocumentThatCannotBeCopiedIsRenderedWithItsAnnotationsOnly() = runTest {
        val prints = prints(FakeDocument(listOf(FakePage(), MARKED.copy(damaged = true))), original = null)
        val out = ByteArrayOutputStream()
        val print = prints.job()
        assertThat(print.write(listOf(0..0), null, null, out)).containsExactly(0..0)
        assertThat(print.dependsOnPaper).isTrue()
        print.close()
        assertThat(out.toString(Charsets.ISO_8859_1.name())).contains("/Count 1")

        val without = prints.job(annotations = false)
        assertThat(
            failureOf { without.write(listOf(0..0), null, null, ByteArrayOutputStream()) }
        ).isInstanceOf(PrintFailure.AnnotationsKept::class.java)
        without.close()
    }

    @Test
    fun aCopyIsMadeOnceAndGoesWithThePrintJob() = runTest {
        val print = prints(FakeDocument(listOf(MARKED)), original = null).job()
        assertThat(print.dependsOnPaper).isTrue()
        val (first, second) = List(2) { ByteArrayOutputStream().also { print.write(listOf(PrintPlan.ALL_PAGES), null, null, it) } }
        assertThat(second.toByteArray()).isEqualTo(first.toByteArray())
        assertThat(print.dependsOnPaper).isFalse()
        assertThat(folder.root.list()).hasLength(1)
        print.close()
        assertThat(folder.root.list()).isEmpty()
        // One the print dialog still asks for is not kept either.
        val _ = failureOf { print.write(listOf(PrintPlan.ALL_PAGES), null, null, ByteArrayOutputStream()) }
    }

    /** A copy sent to a printer: how many annotations and fields are over its pages, and the color of the middle of page one. */
    private data class Copy(val pages: Int, val overPages: Int, val middle: String)

    /** The document [print] sends, whose files are gone afterwards. */
    private suspend fun copyOf(print: DocumentPrint): Copy {
        val out = ByteArrayOutputStream()
        assertThat(print.write(listOf(0..0), PrintPaper(8_500, 11_000), dpi = 300, out)).containsExactly(PrintPlan.ALL_PAGES)
        print.close()
        return engine.openOrFail(ByteArraySource("copy.pdf", out.toByteArray())).use { copy ->
            val pages = (0 until copy.pageCount).map(::PageIndex)
            val request = RenderRequest.wholePage(pages.first(), copy.pageSize(pages.first()), zoom = 1f)
            Copy(
                pages.size,
                pages.sumOf { copy.annotations(it).size + copy.formWidgets(it).size },
                copy.render(request).use { DescribingEncoder.encode(it) }.decodeToString().substringAfter(' '),
            )
        }
    }

    /** What is no PDF, which is rendered. */
    private fun noPdf(pages: List<FakePage>) = FakeDocument(pages, version = null)

    private suspend fun failureOf(block: suspend () -> Unit): Throwable? = try {
        block()
        null
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        e
    }

    private suspend fun print(document: FakeDocument, original: PrintableFile?) = prints(document, original).job()

    private suspend fun prints(
        document: FakeDocument,
        original: PrintableFile?,
        isOriginal: Boolean = true,
        encoder: StripEncoder = DescribingEncoder,
    ): DocumentPrints {
        session = engine.openOrFail(document.asSource())
        val files = PrintFiles(MemoryFiles(folder.root), Dispatchers.Unconfined)
        return DocumentPrints("fake.pdf", session, original, files, encoder) { isOriginal }
    }

    private fun read(bytes: ByteArray, position: Long, buffer: ByteArray): Int {
        if (position >= bytes.size) return -1
        // Short reads, as from a real file.
        val count = min(min(buffer.size, 1000), bytes.size - position.toInt())
        bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
        return count
    }

    private companion object {
        val MARKED = FakePage(
            annotations = listOf(
                Annotation(
                    AnnotationId(7),
                    AnnotationContent(AnnotationKind.Square, Rect(10f, 10f, 600f, 780f), color = 0xFF0000, interiorColor = 0x00FF00),
                )
            )
        )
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
