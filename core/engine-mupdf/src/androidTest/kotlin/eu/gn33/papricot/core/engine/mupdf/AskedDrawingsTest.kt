// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What becomes of a form that asks readers to draw its fields (`/NeedAppearances`) once it is filled in
 * (docs/adr/0055-saving-filled-forms.md).
 */
@RunWith(AndroidJUnit4::class)
class AskedDrawingsTest {
    @Test
    fun oneFieldFilledInWritesTheDrawingsOfAll() = runTest {
        for (edit in listOf(FILL, DocumentEdit.ResetForm)) {
            val saved = savedAfter(form()) { it.edit(edit) }
            assertThat(saved.formKeys()).doesNotContain(ASKED)
            assertThat(saved.appearanceOf(FILLED)).contains(if (edit == FILL) "(new)" else "Tx")
            assertThat(saved.appearanceOf(STALE)).doesNotContain("(stale)")
            if (edit != FILL) continue
            assertThat(saved.appearanceOf(STALE)).contains("(right)")
            assertThat(saved.appearanceOf(COMBO)).contains("(France)")
            assertThat(saved.fields().getValue("combo")).contains("/V(fr)")
            // The row chosen is marked.
            assertThat(saved.appearanceOf(LIST)).contains("0.600006 0.756866 0.854904 rg")
        }
    }

    @Test
    fun aFormThatIsNotFilledInStillAsks() = runTest {
        val saved = savedAfter(form()) {
            it.edit(FILL)
            it.undo()
        }
        assertThat(saved.formKeys()).contains(ASKED)
    }

    @Test
    fun aSignedFormStaysAsItWasSigned() = runTest {
        val saved = savedAfter(form("/SigFlags 3")) { it.edit(FILL) }
        assertThat(saved.formKeys()).contains(ASKED)
        assertThat(saved.appearanceOf(FILLED)).contains("(new)")
        assertThat(saved.appearanceOf(STALE)).contains("(stale)")
    }

    /** The page is drawn as before once the fill is taken back, and as filled in once it is made again. */
    @Test
    fun undoAndRedoDrawTheFieldsAsTheyWere() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", form())).use { session ->
            val before = pixelsOf(session)
            val changed = session.edit(FILL).changes.single().areas.size
            assertThat(changed).isAtLeast(FIELDS)
            val filled = pixelsOf(session)
            assertThat(filled).isNotEqualTo(before)
            session.undo()
            assertThat(pixelsOf(session)).isEqualTo(before)
            session.redo()
            assertThat(pixelsOf(session)).isEqualTo(filled)
        }
    }

    private suspend fun pixelsOf(session: DocumentSession): ByteArray =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), 1f)).use { it.bytes() }

    private companion object {
        val PAGE = PageIndex(0)
        const val ASKED = "NeedAppearances"
        const val FILLED = 4
        const val STALE = 5
        const val COMBO = 6
        const val LIST = 7
        const val FIELDS = 4
        val FILL = DocumentEdit.FillField(PAGE, WidgetId(FILLED), "new")
        const val DRAWING = "/Tx BMC BT /Helv 12 Tf (stale) Tj ET EMC"

        fun widget(entries: String, row: Int) =
            "<< /Type /Annot /Subtype /Widget /P 3 0 R /F 4 /Rect [20 ${row * 40} 180 ${row * 40 + 30}] $entries >>"

        /** A form that asks for its drawings, with two texts, one with a drawing of another value, a combo box and a list box. */
        fun form(entries: String = ""): ByteArray = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R 6 0 R 7 0 R] /NeedAppearances true $entries " +
                    "/DA (/Helv 12 Tf 0 g) /DR << /Font << /Helv << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 400] /Annots [4 0 R 5 0 R 6 0 R 7 0 R] >>",
                widget("/FT /Tx /T (filled)", row = 0),
                widget("/FT /Tx /T (stale) /V (right) /AP << /N 8 0 R >>", row = 1),
                widget("/FT /Ch /Ff 131072 /T (combo) /Opt [[(fr) (France)] [(de) (Germany)]] /V (fr)", row = 2),
                widget("/FT /Ch /T (list) /Opt [(One) (Two)] /V (Two)", row = 3),
                "<< /Type /XObject /Subtype /Form /BBox [0 0 160 30] /Length ${DRAWING.length} >>\nstream\n$DRAWING\nendstream",
            ),
        )
    }
}
