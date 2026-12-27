// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.DocumentPrintingContract
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The printing contract against MuPDF running in the test process, and what only a real file has. */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentPrintingTest : DocumentPrintingContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun source(asset: String, fake: FakeDocument): DocumentSource = context.assetSource(asset)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @Test
    fun aSignatureThatIsSeenIsPrintedAndAnEmptyPlaceToSignIsNot() = runTest {
        val seen = printed(page("/FT /Sig /T (signed) /V << /Type /Sig >> /F 132 $LOOK"))
        assertWithMessage("dark pixels of the signature").that(seen).isGreaterThan(SEEN)
        assertThat(printed(page("/FT /Sig /T (empty) /F 4"))).isEqualTo(0)
    }

    @Test
    fun onlyAButtonThatIsForPaperIsPrinted() = runTest {
        val button = "/FT /Btn /T (send) /Ff 65536 $LOOK"
        assertThat(printed(page("$button /F 4"))).isGreaterThan(SEEN)
        assertThat(printed(page(button))).isEqualTo(0)
    }

    /** No comment, so the reader is not asked about it, but a printer's reader may leave it out like one. */
    @Test
    fun aWatermarkIsMoreThanThePageAndALinkIsNot() = runTest {
        for ((kind, isMore) in listOf("/Watermark" to true, "/Link" to false)) {
            val pdf = page(LOOK).decodeToString().replace("/Widget", kind).encodeToByteArray()
            MuPdfDocumentEngine().openOrFail(ByteArraySource("page.pdf", pdf)).use { session ->
                assertThat(session.hasMoreThanPages()).isEqualTo(isMore)
            }
        }
    }

    /** Written for a printer, a signed document must still be saved by adding to it, or its signatures would break. */
    @Test
    fun aDocumentIsStillAppendedToAfterwards() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", page("/FT /Tx /T (name) /V (Sam) /F 4"))).use { session ->
            val _ = darkPixels(session)
            session.edit(DocumentEdit.AddAnnotation(PAGE, AnnotationContent(AnnotationKind.Square, Rect(10f, 10f, 40f, 40f))))
            assertThat(darkPixels(session)).isGreaterThan(0)
            withFile { file -> assertThat(session.save(file).incremental).isTrue() }
        }
    }

    private suspend fun printed(pdf: ByteArray): Int =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", pdf)).use { darkPixels(it) }

    /** How many pixels are dark on the page of what [session] writes for a printer. */
    private suspend fun darkPixels(session: DocumentSession): Int = withFile { work ->
        withFile { target ->
            session.writeForPrint(work, target, annotations = true)
            MuPdfDocumentEngine().openOrFail(target).use { printed ->
                assertThat(printed.formWidgets(PAGE)).isEmpty()
                printed.render(RenderRequest.wholePage(PAGE, printed.pageSize(PAGE), zoom = 1f)).use { rendered ->
                    val bytes = rendered.bytes()
                    (bytes.indices step CHANNELS).count { (bytes[it].toInt() and BYTE) < DARK }
                }
            }
        }
    }

    private suspend fun <T> withFile(block: suspend (FileDescriptorFile) -> T): T {
        val path = File.createTempFile("print", ".pdf", scratchDirectory())
        try {
            val access = RandomAccessFile(path, "rw")
            return FileDescriptorFile(path.name, access.fd, access).use { block(it) }
        } finally {
            path.delete()
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val CHANNELS = 4
        const val BYTE = 0xFF
        const val DARK = 100
        const val SEEN = 1_000

        /** A black box as large as the widget. */
        const val LOOK = "/AP << /N 6 0 R >>"

        /** A 200-point page with one [widget] of 100 by 50 points, as a file with a cross-reference table. */
        fun page(widget: String): ByteArray {
            val look = "0 g 0 0 100 50 re f\n"
            val objects = listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [5 0 R] /DA (/Helv 12 Tf 0 g) >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Annots [5 0 R] >>",
                "<< /Length 0 >> stream\n\nendstream",
                "<< /Type /Annot /Subtype /Widget /Rect [50 50 150 100] $widget >>",
                "<< /Type /XObject /Subtype /Form /BBox [0 0 100 50] /Length ${look.length} >> stream\n${look}endstream",
            )
            val pdf = StringBuilder("%PDF-1.7\n")
            val places = objects.mapIndexed { index, text ->
                pdf.length.also { pdf.append("${index + 1} 0 obj\n$text\nendobj\n") }
            }
            val table = pdf.length
            pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
            for (place in places) pdf.append(place.toString().padStart(PLACE_DIGITS, '0')).append(" 00000 n \n")
            pdf.append("trailer << /Root 1 0 R /Size ${objects.size + 1} >>\nstartxref\n$table\n%%EOF\n")
            return pdf.toString().encodeToByteArray()
        }

        const val PLACE_DIGITS = 10
    }
}
