// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** What copying pages between documents writes and leaves out (docs/adr/0067-copying-pages-between-documents.md). */
@RunWith(AndroidJUnit4::class)
class ForeignPagesTest {
    private val context = InstrumentationRegistry.getInstrumentation()

    private suspend fun open(pdf: ByteArray, password: String? = null): DocumentSession =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("test.pdf", pdf), password?.let(::DocumentPassword))

    private suspend fun written(write: suspend (FileDescriptorFile) -> Unit): ByteArray {
        val file = File.createTempFile("foreign", ".pdf", context.targetContext.cacheDir)
        try {
            RandomAccessFile(file, "rw").use { write(FileDescriptorFile(file.name, it.fd, it)) }
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private suspend fun extracted(pdf: ByteArray, vararg pages: Int, password: String? = null): ByteArray =
        open(pdf, password).use { session -> written { session.extractPages(pages.map(::PageIndex), it) } }

    private fun insert(pdf: ByteArray, count: Int = 1, before: Int = 0) =
        DocumentEdit.InsertPages(ByteArraySource("inserted.pdf", pdf), count, before)

    private fun <T> read(pdf: ByteArray, block: (PDFDocument) -> T): T {
        MuPdfDocumentEngine.loadNativeLibrary()
        val document = Document.openDocument(pdf, "application/pdf") as PDFDocument
        try {
            assertThat(document.wasRepaired()).isFalse()
            return block(document)
        } finally {
            document.destroy()
        }
    }

    private fun PDFObject.names(): List<String> = map { it.asName() }

    private fun PDFDocument.catalog(key: String): PDFObject = trailer.get("Root").get(key)

    /** The color in the middle of the box pages here draw. */
    private suspend fun colorOf(session: DocumentSession, page: Int): Int {
        val index = PageIndex(page)
        return session.render(RenderRequest.wholePage(index, session.pageSize(index), zoom = 1f)).use { it.argbAt(MIDDLE, MIDDLE) }
    }

    @Test
    fun nothingOfTheOtherPagesIsInTheFile() = runTest {
        // Both pages list the resources of both, as many programs write them.
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [(x) (SECRET-FILE)] >> >> " +
                    "/Outlines 12 0 R /AcroForm << /Fields [14 0 R] /DR << /Font << /F1 15 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /Resources 5 0 R >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 6 0 R /Annots [11 0 R] /PieceInfo << /A (SECRET-APP) >> >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 7 0 R /Annots [14 0 R] >>",
                "<< /XObject << /One 8 0 R /Two 9 0 R /In#6eer 10 0 R >> /Font << /F1 15 0 R >> >>",
                stream("/One Do"),
                stream("/Two Do % SECRET-PAGE"),
                // Without resources of its own, a form uses the page's.
                stream("1 0 0 rg 0 0 100 100 re f /Inner Do", "/Type /XObject /Subtype /Form /BBox [0 0 100 100]"),
                stream("0 0 1 rg 0 0 100 100 re f % SECRET-DRAWING", "/Type /XObject /Subtype /Form /BBox [0 0 100 100]"),
                stream("0 1 0 rg 30 30 40 40 re f", "/Type /XObject /Subtype /Form /BBox [0 0 100 100]"),
                "<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /P 3 0 R /A << /S /JavaScript /JS (SECRET-SCRIPT) >> >>",
                "<< /First 13 0 R /Last 13 0 R /Count 1 >>",
                "<< /Title (SECRET-TITLE) /Parent 12 0 R /Dest [4 0 R /Fit] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (SECRET-FIELD) /V (SECRET-VALUE) /DA (/F1 9 Tf) /Rect [0 0 9 9] /P 4 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Name /SECRET-FONT >>",
            ),
        )
        val file = extracted(source, 0)
        assertThat(file.toString(Charsets.ISO_8859_1)).doesNotContain("SECRET")
        open(file).use { assertThat(colorOf(it, 0)).isEqualTo(GREEN) }
        read(file) { document ->
            assertThat(document.findPage(0).get("Resources").get("XObject").names()).containsExactly("One", "Inner")
        }
    }

    @Test
    fun whatADrawingBorrowsFromTheOneAroundItComesAlong() = runTest {
        // The page draws /Outer, which draws the page's /Inner, which draws /Deep of /Outer: neither says so itself.
        val form = "/Type /XObject /Subtype /Form /BBox [0 0 100 100]"
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R " +
                    "/Resources << /XObject << /Outer 5 0 R /Inner 6 0 R /Other 8 0 R >> >> >>",
                stream("/Outer Do"),
                stream("1 0 0 rg 0 0 100 100 re f /Inner Do", "$form /Resources << /XObject << /Deep 7 0 R /Unused 8 0 R >> >>"),
                stream("0 0 1 rg 0 0 100 100 re f /Deep Do", "$form /Resources << /XObject << /Own 8 0 R >> >>"),
                stream("0 1 0 rg 30 30 40 40 re f", form),
                stream("0 0 1 rg 0 0 100 100 re f % SECRET-DRAWING", form),
            ),
        )
        val file = extracted(source, 0)
        open(file).use { assertThat(colorOf(it, 0)).isEqualTo(GREEN) }
        assertThat(file.toString(Charsets.ISO_8859_1)).doesNotContain("SECRET")
    }

    @Test
    fun streamsOfAnyLengthAreWrittenWhole() = runTest {
        // Around the size of the pieces the file is written in, and several of them.
        val lengths = listOf(262_000, 262_143, 262_144, 262_145, 600_000)
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R /Resources << /XObject << " +
                    lengths.indices.joinToString(" ") { "/F$it ${it + 5} 0 R" } + " >> >> >>",
                stream(lengths.indices.joinToString(" ") { "/F$it Do" }),
            ) + lengths.mapIndexed { index, length ->
                val drawing = if (index == lengths.lastIndex) "0 1 0 rg 0 0 100 100 re f" else "1 0 0 rg 0 0 100 100 re f"
                stream(" ".repeat(length - drawing.length) + drawing, "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Resources << >>")
            },
        )
        val file = extracted(source, 0)
        open(file).use { assertThat(colorOf(it, 0)).isEqualTo(GREEN) }
        read(file) { document ->
            val drawings = document.findPage(0).get("Resources").get("XObject")
            assertThat(lengths.indices.map { drawings.get("F$it").readRawStream().size }).isEqualTo(lengths)
        }
    }

    @Test
    fun hiddenLayersStayHidden() = runTest {
        // In its own document, in a file, in another one, and there after undo, redo and a save.
        open(LAYERED).use { assertThat(colorOf(it, 0)).isEqualTo(WHITE) }
        val file = extracted(LAYERED, 0)
        open(file).use { assertThat(colorOf(it, 0)).isEqualTo(WHITE) }
        for (target in listOf(PLAIN, LAYERED)) {
            open(target).use { session ->
                val own = colorOf(session, 0)
                session.edit(insert(file, before = 1))
                assertThat(listOf(colorOf(session, 0), colorOf(session, 1))).containsExactly(own, WHITE).inOrder()
                session.undo()
                assertThat(colorOf(session, 0)).isEqualTo(own)
                session.redo()
                assertThat(listOf(colorOf(session, 0), colorOf(session, 1))).containsExactly(own, WHITE).inOrder()
                val saved = written(session::save)
                open(saved).use { assertThat(listOf(colorOf(it, 0), colorOf(it, 1))).containsExactly(own, WHITE).inOrder() }
            }
        }
    }

    @Test
    fun pagesOfAProtectedDocumentAreWrittenPlain() = runTest {
        val source = context.context.assets.open("papricot-fixtures/smoke-protected.pdf").use { it.readBytes() }
        val text = open(source, PASSWORD).use { it.text(PageIndex(0)) }
        val file = extracted(source, 0, password = PASSWORD)
        read(file) { assertThat(it.trailer.get("Encrypt").isNull).isTrue() }
        assertThat(text.trim()).isNotEmpty()
        open(file).use { assertThat(it.text(PageIndex(0))).isEqualTo(text) }
        // One that asks for its password cannot be put in as it is.
        open(PLAIN).use { session ->
            assertThrowsSuspending<DocumentDamagedException> { session.edit(insert(source)) }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun whatPagesShareIsWrittenOnce() = runTest {
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /Font << /F 5 0 R >> >> /Contents 6 0 R >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /Font << /G 5 0 R >> >> /Contents 7 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>",
                stream("BT /F 20 Tf 10 10 Td (one) Tj ET"),
                stream("BT /G 20 Tf 10 10 Td (two) Tj ET"),
            ),
        )
        val file = extracted(source, 1, 0)
        assertThat(Regex("/Courier").findAll(file.toString(Charsets.ISO_8859_1)).count()).isEqualTo(1)
        open(PLAIN).use { session ->
            session.edit(insert(file, count = 2))
            assertThat(List(2) { session.text(PageIndex(it)).trim() }).containsExactly("two", "one").inOrder()
            read(written(session::save)) { document ->
                val fonts = List(2) { index ->
                    val listed = document.findPage(index).get("Resources").get("Font")
                    listed.get(listed.names().single()).asIndirect()
                }
                assertThat(fonts[0]).isEqualTo(fonts[1])
            }
        }
    }

    @Test
    fun aLongChainOfObjectsIsCopied() = runTest {
        val first = 5
        val chain = List(CHAIN) { index -> if (index == CHAIN - 1) "(end)" else "<< /Next ${first + index + 1} 0 R >>" }
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R /Mine $first 0 R >>",
                stream("1 0 0 rg 0 0 100 100 re f"),
            ) + chain,
        )
        val file = extracted(source, 0)
        read(file) { assertThat(it.countObjects()).isAtLeast(CHAIN) }
        open(PLAIN).use { session ->
            session.edit(insert(file))
            assertThat(colorOf(session, 0)).isEqualTo(RED)
        }
    }

    @Test
    fun fieldsLeftToTheReaderToDrawAreDrawn() = runTest {
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [5 0 R] /NeedAppearances true /DA (/Mine 12 Tf 0 g) " +
                    "/DR << /Font << /Mine 6 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 100] /Contents 4 0 R /Annots [5 0 R] >>",
                stream(""),
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (town) /V (Cluj) /F 4 /P 3 0 R /Rect [10 10 150 30] >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>",
            ),
        )
        val file = extracted(source, 0)
        read(file) { assertThat(it.catalog("AcroForm").get("NeedAppearances").asBoolean()).isTrue() }
        open(PLAIN).use { session ->
            session.edit(insert(file))
            read(written(session::save)) { document ->
                val form = document.catalog("AcroForm")
                assertThat(form.get("NeedAppearances").isNull).isTrue()
                val field = form.get("Fields").get(0)
                val look = field.get("AP").get("N")
                assertWithMessage("the drawing").that(look.isStream).isTrue()
                assertThat(look.readStream().toString(Charsets.ISO_8859_1)).contains("Cluj")
                // The form's own font and look came along.
                val font = Regex("/(\\S+) 12 Tf").find(field.getInheritable("DA").asString())!!.groupValues[1]
                assertThat(form.get("DR").get("Font").get(font).get("BaseFont").text()).isEqualTo("/Courier")
            }
        }
    }

    @Test
    fun treesThatGoInCirclesEnd() = runTest {
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R /AcroForm << /Fields [5 0 R] >> /Names << /Dests 8 0 R >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R /Annots [5 0 R 9 0 R 5 0 R] >>",
                stream("1 0 0 rg 0 0 100 100 re f"),
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (a) /Rect [1 1 9 9] /Parent 10 0 R /Kids [5 0 R 10 0 R] >>",
                "<< /Type /Outlines /First 7 0 R /Last 7 0 R >>",
                "<< /Title (Round) /Parent 6 0 R /First 7 0 R /Last 7 0 R /Next 7 0 R /Dest (none) >>",
                "<< /Kids [8 0 R 8 0 R] >>",
                "<< /Type /Annot /Subtype /Link /Rect [1 1 9 9] /Dest (none) >>",
                "<< /T (b) /Parent 5 0 R /Kids [5 0 R] >>",
            ),
        )
        val file = extracted(source, 0)
        for (pdf in listOf(source, file)) {
            open(PLAIN).use { session ->
                session.edit(insert(pdf))
                assertThat(colorOf(session, 0)).isEqualTo(RED)
                val saved = written(session::save)
                open(saved).use { assertThat(it.pageCount).isEqualTo(2) }
            }
        }
    }

    private companion object {
        const val PASSWORD = SmokeDocument.PASSWORD
        const val MIDDLE = 50
        const val CHAIN = 60_000
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()

        fun stream(content: String, dictionary: String = "") = "<< $dictionary /Length ${content.length} >>\nstream\n$content\nendstream"

        val PLAIN = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R >>",
                stream("0 0 1 rg 0 0 100 100 re f"),
            ),
        )

        /** A page with a box on a layer that is off. */
        val LAYERED = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [5 0 R] /D << /Order [5 0 R] /OFF [5 0 R] >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R " +
                    "/Resources << /Properties << /L 5 0 R >> >> >>",
                stream("/OC /L BDC 1 0 0 rg 0 0 100 100 re f EMC"),
                "<< /Type /OCG /Name (Hidden) >>",
            ),
        )
    }
}
