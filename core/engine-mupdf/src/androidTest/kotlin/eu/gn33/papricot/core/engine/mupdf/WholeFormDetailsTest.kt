// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** What resetting and flattening a form write into the file, and what becomes of an XFA form (docs/adr/0054-reset-flatten-xfa.md). */
@RunWith(AndroidJUnit4::class)
class WholeFormDetailsTest {
    @Test
    fun aResetReachesHiddenAndReadOnlyFieldsAndTurnsOffAButtonWithoutAValue() = runTest {
        val saved = editing(FORM) { it.edit(DocumentEdit.ResetForm) }
        val texts = saved.fields()
        assertThat(texts.getValue("hidden")).doesNotContain("/V")
        assertThat(texts.getValue("total")).doesNotContain("/V")
        assertThat(texts.getValue("box")).contains("/AS/Off")
        assertThat(texts.getValue("deep")).contains("/V(from above)")
    }

    @Test
    fun aComboBoxResetShowsTheTextOfItsDefaultAndHoldsItsValue() = runTest {
        val saved = editing(FORM) { it.edit(DocumentEdit.ResetForm) }
        assertThat(saved.fields().getValue("combo")).contains("/V(fr)")
        assertThat(saved.appearanceOf(COMBO)).contains("(France)")
        assertThat(saved.fields().getValue("list")).contains("/I[1]")
        assertThat(saved.appearanceOf(LIST)).contains("0.600006 0.756866 0.854904 rg")
    }

    @Test
    fun aResetWritesValuesAsTheFormsScriptsFormatThem() = runTest {
        val scripted = editing(FORM) { it.edit(DocumentEdit.ResetForm, FormScripts.On()) }
        assertThat(scripted.appearanceOf(AMOUNT)).contains("(7.00)")
        val plain = editing(FORM) { it.edit(DocumentEdit.ResetForm) }
        assertThat(plain.appearanceOf(AMOUNT)).contains("(7)")
    }

    @Test
    fun aFlattenedFormLeavesNoFormBehind() = runTest {
        val saved = editing(FORM) { it.edit(DocumentEdit.FlattenForm) }
        assertThat(saved.catalog()).doesNotContain("AcroForm")
        assertThat(saved.pages()).doesNotContain("Widget")
    }

    @Test
    fun aWidgetThatIsNoFieldGoesUndrawn() = runTest {
        // MuPDF draws no widget without a type or a name, so it must not cover the field below it once flattened.
        val saved = editing(COVERED) { it.edit(DocumentEdit.FlattenForm) }
        assertThat(saved.pages()).isEmpty()
        assertThat(saved.drawings()).containsExactly("Flattened4")
    }

    @Test
    fun countsEachRequiredFieldAReaderSeesOnce() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("required.pdf", REQUIRED)).use { session ->
            // The empty text shown twice, the empty choice and the button that is off.
            assertThat(session.countMissingFields()).isEqualTo(3)
        }
    }

    @Test
    fun aFlattenedFormKeepsSignaturesAndFieldsForPrintingWithTheirParents() = runTest {
        val saved = editing(MIXED) { it.edit(DocumentEdit.FlattenForm) }
        val form = saved.form()
        assertThat(form.getValue("names")).containsExactly("family", "sign").inOrder()
        assertThat(form.getValue("keys")).containsNoneOf("XFA", "NeedAppearances")
        assertThat(form.getValue("calculated")).containsExactly("$PRINTED")
    }

    @Test
    fun aFormFlattenedByManyPathsThroughItsFieldsTakesNoTime() = runTest {
        val took = measureTime {
            val saved = editing(shared()) { it.edit(DocumentEdit.FlattenForm) }
            assertThat(saved.form().getValue("names")).containsExactly("Signature")
        }
        assertThat(took).isLessThan(5.seconds)
    }

    @Test
    fun saysWhichXfaFormADocumentHas() = runTest {
        assertThat(xfaOf(FORM)).isEqualTo(XfaForm.None)
        assertThat(xfaOf(xfa())).isEqualTo(XfaForm.Static)
        // A form that says it must be drawn anew, and yet has its fields on its pages, can be filled in there.
        assertThat(xfaOf(xfa(catalog = "/NeedsRendering true"))).isEqualTo(XfaForm.Static)
        assertThat(xfaOf(xfa(catalog = "/NeedsRendering true", field = "/F 2"))).isEqualTo(XfaForm.Dynamic)
        assertThat(xfaOf(xfa(field = null))).isEqualTo(XfaForm.Dynamic)
    }

    @Test
    fun fillingAFieldTakesTheXfaFormOutUnlessTheDocumentIsSigned() = runTest {
        val fill = DocumentEdit.FillField(PAGE, WidgetId(XFA_FIELD), "new")
        assertThat(editing(xfa()) { it.edit(fill) }.formKeys()).doesNotContain("XFA")
        assertThat(editing(xfa()) { it.edit(DocumentEdit.ResetForm) }.formKeys()).doesNotContain("XFA")
        assertThat(editing(xfa(form = "/SigFlags 3")) { it.edit(fill) }.formKeys()).contains("XFA")
        // Taking the fill back brings it back.
        val undone = editing(xfa()) {
            it.edit(fill)
            it.undo()
        }
        assertThat(undone.formKeys()).contains("XFA")
    }

    private suspend fun xfaOf(pdf: ByteArray): XfaForm =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("xfa.pdf", pdf)).use { it.info.xfa }

    /** The file [pdf] is once [edit] is made and saved. */
    private suspend fun editing(pdf: ByteArray, edit: suspend (DocumentSession) -> Unit): Saved {
        val file = File.createTempFile("whole-form", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", pdf)).use { session ->
                edit(session)
                val access = RandomAccessFile(file, "rw")
                session.save(FileDescriptorFile(file.name, access.fd, access))
            }
            return Saved(file.readBytes())
        } finally {
            file.delete()
        }
    }

    /** A saved file, read with MuPDF itself. */
    private class Saved(private val bytes: ByteArray) {
        private fun <T> read(block: (PDFDocument) -> T): T {
            val document = Document.openDocument(bytes, "application/pdf") as PDFDocument
            try {
                return block(document)
            } finally {
                document.destroy()
            }
        }

        private fun <T> readForm(block: (PDFObject) -> T): T = read { block(it.trailer.get("Root").get("AcroForm")) }

        fun catalog(): String = read { it.trailer.get("Root").toString(true, true) }

        /** The annotations of the first page, printed. */
        fun pages(): String = read { document ->
            document.findPage(
                0
            ).get("Annots").all().joinToString { it.resolve().toString(true, true) }
        }

        /** The names of what the first page draws. */
        fun drawings(): List<String> = read { document -> document.findPage(0).get("Resources").get("XObject").keys() }

        /** Every field and widget with a name, printed, by name. */
        fun fields(): Map<String, String> = readForm { form ->
            fun under(fields: PDFObject): List<PDFObject> = fields.all().flatMap { listOf(it) + under(it.get("Kids")) }
            under(
                form.get("Fields")
            ).filter { it.get("T").isString }.associate { it.get("T").asString() to it.resolve().toString(true, true) }
        }

        fun formKeys(): List<String> = readForm { form -> form.keys() }

        /** The names of the form's top fields, its keys, and the numbers of the fields calculated. */
        fun form(): Map<String, List<String>> = readForm { form ->
            mapOf(
                "names" to form.get("Fields").all().map { it.get("T").asString() },
                "keys" to form.keys(),
                "calculated" to form.get("CO").all().map { "${it.asIndirect()}" },
            )
        }

        fun appearanceOf(number: Int): String =
            read { it.newIndirect(number, 0).get("AP").get("N").readStream().toString(Charsets.ISO_8859_1) }

        private fun PDFObject.keys(): List<String> = iterator().asSequence().map { it.asName() }.toList()

        private fun PDFObject.all(): List<PDFObject> = if (isArray) (0 until size()).map { get(it) } else emptyList()
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val COMBO = 9
        const val LIST = 10
        const val AMOUNT = 11
        const val PRINTED = 6
        const val XFA_FIELD = 4
        const val FONT = "/DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>"

        fun widget(entries: String, row: Int) =
            "<< /Type /Annot /Subtype /Widget /P 3 0 R /Rect [20 ${row * 40} 180 ${row * 40 + 30}] $entries >>"

        fun page(widgets: IntRange) =
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 400] /Annots [${widgets.joinToString(" ") { "$it 0 R" }}] >>"

        /** A form of a hidden, a read-only, an inheriting and a formatted text field, a button without a value, and choices. */
        val FORM = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R 6 0 R 7 0 R 9 0 R 10 0 R 11 0 R] $FONT >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page(4..6).replace("6 0 R]", "6 0 R 8 0 R 9 0 R 10 0 R 11 0 R]"),
                widget("/FT /Tx /T (hidden) /F 2 /V (old)", row = 0),
                widget("/FT /Tx /T (total) /Ff 1 /F 4 /V (12)", row = 1),
                widget("/FT /Btn /T (box) /F 4 /AS /On /AP << /N << /On 12 0 R /Off 12 0 R >> >>", row = 2),
                "<< /FT /Tx /T (top) /DV (from above) /Kids [8 0 R] >>",
                widget("/Parent 7 0 R /T (deep) /F 4 /V (old)", row = 3),
                widget("/FT /Ch /Ff 131072 /T (combo) /F 4 /Opt [[(fr) (France)] [(de) (Germany)]] /V (de) /DV (fr)", row = 4),
                widget("/FT /Ch /T (list) /F 4 /Opt [(One) (Two)] /V (One) /DV (Two)", row = 5),
                widget(
                    "/FT /Tx /T (amount) /F 4 /V (3) /DV (7) " +
                        "/AA << /F << /S /JavaScript /JS (AFNumber_Format\\(2, 0, 0, 0, \"\", true\\);) >> >>",
                    row = 6
                ),
                "<< /Type /XObject /Subtype /Form /BBox [0 0 10 10] /Length 0 >>\nstream\n\nendstream",
            ),
        )

        /** A text field, and over it a widget with an appearance but no type. */
        val COVERED = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] $FONT >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page(4..5),
                widget("/FT /Tx /T (text) /F 4 /V (Text)", row = 1),
                widget("/T (text) /F 4 /AP << /N 6 0 R >>", row = 1),
                "<< /Type /XObject /Subtype /Form /BBox [0 0 10 10] /Length 0 >>\nstream\n\nendstream",
            ),
        )

        /** Required fields: a text shown twice, one filled in, one hidden, one read-only, a choice, a button, a signature. */
        val REQUIRED = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 7 0 R 8 0 R 9 0 R 10 0 R 11 0 R 12 0 R] $FONT >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page(5..12),
                "<< /FT /Tx /Ff 2 /T (twice) /Kids [5 0 R 6 0 R] >>",
                widget("/Parent 4 0 R /F 4", row = 0),
                widget("/Parent 4 0 R /F 4", row = 1),
                widget("/FT /Tx /Ff 2 /T (filled) /F 4 /V (Text)", row = 2),
                widget("/FT /Tx /Ff 2 /T (hidden) /F 2", row = 3),
                widget("/FT /Tx /Ff 3 /T (fixed) /F 4", row = 4),
                widget("/FT /Ch /Ff 2 /T (choice) /F 4 /Opt [(One)] /V []", row = 5),
                widget("/FT /Btn /Ff 2 /T (button) /F 4 /V /Off", row = 6),
                widget("/FT /Sig /Ff 2 /T (sign) /F 4", row = 7),
            ),
        )

        /** Two fields of one parent, one only for printing, with a signature field, drawn anew by whoever opens it. */
        val MIXED = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 7 0 R] " +
                    "/CO [5 0 R 6 0 R] /XFA (x) /NeedAppearances true $FONT >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page(5..7),
                "<< /FT /Tx /T (family) /Kids [5 0 R 6 0 R] >>",
                widget("/Parent 4 0 R /T (seen) /F 4 /V (Seen)", row = 1),
                widget("/Parent 4 0 R /T (printed) /F 36 /V (Printed)", row = 2),
                widget("/FT /Sig /T (sign) /F 4", row = 3),
            ),
        )

        /** A signature field under 26 fields that each list the next twice, and a text field of its own. */
        fun shared(): ByteArray {
            val depth = 26
            val last = 5 + depth
            val chain = (0 until depth).map { step ->
                "<< ${if (step == 0) "/FT /Sig /T (Signature)" else ""} /Kids [${6 + step} 0 R ${6 + step} 0 R] >>"
            }
            return pdfOf(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] $FONT >> >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 400] /Annots [4 0 R $last 0 R] >>",
                    widget("/FT /Tx /T (text) /F 4 /V (Text)", row = 1),
                ) + chain + widget("/Parent ${last - 1} 0 R /F 4", row = 2),
            )
        }

        /** A form with an XFA form, more [catalog] and [form] entries, and a text field with [field] entries, or none. */
        fun xfa(catalog: String = "", form: String = "", field: String? = "/F 4"): ByteArray = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R $catalog " +
                    "/AcroForm << /Fields [${if (field == null) "" else "4 0 R"}] /XFA (x) $form $FONT >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                if (field == null) "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 400] >>" else page(XFA_FIELD..XFA_FIELD),
                widget("/FT /Tx /T (text) /V (old) ${field.orEmpty()}", row = 1),
            ),
        )
    }
}
