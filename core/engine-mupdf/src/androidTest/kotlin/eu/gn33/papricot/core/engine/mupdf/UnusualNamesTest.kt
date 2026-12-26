// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Documents with names whose bytes are no UTF-8, as older software in German or French writes them, and hostile files do:
 * MuPDF's binding ends the process when it makes a string of one, so none may be read that way.
 */
@RunWith(AndroidJUnit4::class)
class UnusualNamesTest {
    private suspend fun <T> opened(pdf: ByteArray, block: suspend (DocumentSession) -> T): T =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("names.pdf", pdf)).use { block(it) }

    /** A page with [annotations], numbered from 4 on, and those of them numbered [fields] in a form. */
    private fun page(
        annotations: List<String>,
        fields: List<Int> = emptyList(),
        catalog: String = "",
        more: List<String> = emptyList()
    ) = pdfOf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [${fields.joinToString(" ") { "$it 0 R" }}] >> $catalog >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] " +
                "/Annots [${annotations.indices.joinToString(" ") { "${it + 4} 0 R" }}] >>",
        ) + annotations + more,
    )

    @Test
    fun aFieldOfAnUnheardOfTypeDoesNotKeepADocumentFromOpening() = runTest {
        val field = "<< /Type /Annot /Subtype /Widget /FT /T#ff /T (odd) /F 4 /Rect [10 10 50 30] >>"
        opened(page(listOf(field), listOf(4))) { session ->
            assertThat(session.formWidgets(PAGE).filter { it.isFillable || it.isSignable }).isEmpty()
            assertThat(session.signatures()).isEmpty()
        }
    }

    @Test
    fun aSignatureThatNamesNothingKnownIsRead() = runTest {
        val value = "<< /SubFilter /x#ff /Contents <00> /ByteRange [0 1 5 6] " +
            "/Reference [<< /TransformMethod /#ff >> << /TransformMethod /FieldMDP /TransformParams << /Action /#ff >> >>] >>"
        val field = "<< /Type /Annot /Subtype /Widget /FT /Sig /T (S) /F 4 /Rect [10 10 50 30] /V $value >>"
        opened(page(listOf(field), listOf(4))) { session ->
            assertThat(session.signatures().single().format).isEqualTo(SignatureFormat.Other)
        }
    }

    @Test
    fun checkboxesKeepTheirMarkWhenTheFormIsResetOrFlattened() = runTest {
        val box = "<< /Type /Annot /Subtype /Widget /FT /Btn /T (box) /F 4 /Rect [10 10 30 30] /V /gew#e4hlt /DV /gew#e4hlt /AS /STATE " +
            "/AP << /N << /gew#e4hlt 5 0 R /Off 6 0 R >> >> >>"
        fun form(state: String) = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] >>",
                box.replace("STATE", state).replace("/V /gew#e4hlt", if (state == "Off") "/V /Off" else "/V /gew#e4hlt"),
                drawing("0 0 10 10 re f"),
                drawing(""),
            ),
        )
        val reset = savedAfter(form("Off")) { it.edit(DocumentEdit.ResetForm) }
        assertThat(reset.fields().getValue("box").lowercase()).contains("/as/gew#e4hlt")
        val flattened = savedAfter(form("gew#e4hlt")) { it.edit(DocumentEdit.FlattenForm) }
        assertThat(flattened.drawings()).hasSize(1)
    }

    @Test
    fun outlinesPageLabelsAndNotesWithSuchNamesAreRead() = runTest {
        val note = "<< /Type /Annot /Subtype /Text /Rect [10 10 26 26] /Contents (Hello) /State /#ff /StateModel /#fe >>"
        val catalog = "/PageLabels << /Nums [0 << /S /#ff /P (A-) >>] >> /Outlines 5 0 R"
        val outline = listOf(
            "<< /Type /Outlines /First 6 0 R /Last 6 0 R /Count 1 >>",
            "<< /Title (There) /Parent 5 0 R /A << /S /#ff /D [3 0 R /Fit] >> >>",
        )
        opened(page(listOf(note), catalog = catalog, more = outline)) { session ->
            assertThat(session.pageLabels().ranges.single().style).isEqualTo(PageLabelStyle.None)
            val _ = session.annotations(PAGE)
            val _ = session.edit(DocumentEdit.AddOutlineEntries("Mine", listOf(DocumentEdit.OutlineEntry("Here", PAGE))))
            assertThat(session.outline().map { it.title }).containsExactly("There", "Mine").inOrder()
        }
    }

    @Test
    fun pagesWithSuchNamesAreCopied() = runTest {
        // A font, a named place and the states of a button, and an entry of the page itself.
        val button = "<< /Type /Annot /Subtype /Widget /FT /Btn /T (box) /F 4 /Rect [10 10 30 30] /V /gew#e4hlt /AS /gew#e4hlt " +
            "/AP << /N << /gew#e4hlt 7 0 R /Off 8 0 R >> >> >>"
        val link = "<< /Type /Annot /Subtype /Link /Rect [50 50 80 80] /Dest /Stra#dfe >>"
        val source = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> " +
                    "/Dests << /Stra#dfe [3 0 R /Fit] /Stra#dee [3 0 R /Fit] >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R 5 0 R] /Contents 6 0 R /K#ff /L#fe " +
                    "/Resources << /Font << /F#fc << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>",
                button,
                link,
                drawing("BT /F#fc 20 Tf 20 100 Td (Hello) Tj ET"),
                drawing("0 0 10 10 re f"),
                drawing(""),
            ),
        )
        val file = File.createTempFile("names", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            opened(source) { session ->
                RandomAccessFile(file, "rw").use { session.extractPages(listOf(PAGE), FileDescriptorFile(file.name, it.fd, it)) }
                val _ = session.edit(DocumentEdit.DuplicatePages(listOf(PAGE)))
                val _ = session.edit(DocumentEdit.InsertPages(ByteArraySource("copy.pdf", file.readBytes()), count = 1, before = 0))
                for (page in 0..2) assertThat(session.text(PageIndex(page))).contains("Hello")
            }
            opened(file.readBytes()) { session ->
                assertThat(session.text(PAGE)).contains("Hello")
                assertThat(session.links(PAGE)).hasSize(1)
                assertThat(session.formWidgets(PAGE).single().isOn).isTrue()
            }
        } finally {
            val _ = file.delete()
        }
    }

    @Test
    fun whatChangesUnderSuchANameAfterASignatureIsFound() = runTest {
        // Two keys that are the same once read as text: a change under the second must not hide behind the first.
        fun pageWith(second: Int) = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] /K#ff 1 /K#fe $second >>"
        val unchanged = signed(pageWith(1), pageWith(1))
        val changed = signed(pageWith(1), pageWith(2))
        for ((file, expected) in listOf(unchanged to LaterChanges.None, changed to LaterChanges.Other)) {
            val found = opened(file) { it.signatures().single() }
            assertWithMessage("covered").that(found.covered).isNotNull()
            assertThat(found.later).isEqualTo(expected)
        }
    }

    /** A signed document with [page], object 3, and an update after the signature that writes [later] for it. */
    private fun signed(page: String, later: String): ByteArray {
        val range = "[0 AAAAAAAAAA BBBBBBBBBB CCCCCCCCCC]"
        val first = String(
            pdfOf(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /SigFlags 3 /Fields [4 0 R] >> >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    page,
                    "<< /Type /Annot /Subtype /Widget /FT /Sig /T (S) /F 4 /Rect [0 0 0 0] /V 5 0 R >>",
                    "<< /Type /Sig /SubFilter /ETSI.CAdES.detached /ByteRange $range /Contents <3080> >>",
                ),
            ),
            Charsets.ISO_8859_1,
        )
        val start = first.indexOf("<3080>")
        val end = start + "<3080>".length
        val whole = first
            .replace("AAAAAAAAAA", start.toString().padEnd(PLACE))
            .replace("BBBBBBBBBB", end.toString().padEnd(PLACE))
            .replace("CCCCCCCCCC", (first.length - end).toString().padEnd(PLACE))
        val table = Regex("startxref\n(\\d+)").findAll(whole).last().groupValues[1]
        val update = "3 0 obj\n$later\nendobj\n"
        val entry = whole.length.toString().padStart(PLACE, '0')
        return (
            whole + update + "xref\n3 1\n$entry 00000 n \ntrailer\n<< /Size 6 /Root 1 0 R /Prev $table >>\n" +
                "startxref\n${whole.length + update.length}\n%%EOF\n"
            ).toByteArray(Charsets.ISO_8859_1)
    }

    private fun drawing(content: String) =
        "<< /Type /XObject /Subtype /Form /BBox [0 0 20 20] /Length ${content.length} >>\nstream\n$content\nendstream"

    private companion object {
        val PAGE = PageIndex(0)

        /** How many digits an offset has room for. */
        const val PLACE = 10
    }
}
