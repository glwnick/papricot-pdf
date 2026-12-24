// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/** Checkboxes and radio buttons whose files draw them wrongly or not at all (docs/adr/0055-saving-filled-forms.md). */
@RunWith(AndroidJUnit4::class)
class ButtonDrawingsTest {
    /** As in several of qpdf's files: the group holds one value, and each of its buttons is drawn as on. */
    @Test
    fun aRadioButtonOfAGroupDrawnAllOnTurnsOnAlone() = runTest {
        val saved = savedAfter(pdfOf(GROUP)) { session ->
            assertThat(session.isOn()).containsExactly(FIRST, false, SECOND, true).inOrder()
            assertThat(session.edit(DocumentEdit.ToggleField(PAGE, WidgetId(FIRST))).changedAnything).isTrue()
            assertThat(session.isOn()).containsExactly(FIRST, true, SECOND, false).inOrder()
        }
        assertThat(saved.fields().getValue("group")).contains("/V/a")
        assertThat(saved.pages()).contains("/AS/a")
        assertThat(saved.pages()).doesNotContain("/AS/b")
    }

    /** Readers draw only what the file has, but for MuPDF and PDFium, which draw their own. */
    @Test
    fun aButtonTheFileDoesNotDrawIsDrawnIntoIt() = runTest {
        for (type in listOf("", "/Ff 49152")) {
            val saved = savedAfter(pdfOf(checkbox(type))) { session ->
                assertThat(session.isOn()).containsExactly(FIRST, false)
                session.edit(DocumentEdit.ToggleField(PAGE, WidgetId(FIRST)))
                assertThat(session.isOn()).containsExactly(FIRST, true)
            }
            val field = saved.fields().getValue("box")
            assertThat(field).contains("/AS/Yes")
            assertThat(field).containsMatch("/AP<</N<</Off \\d+ 0 R/Yes \\d+ 0 R>>")
        }
    }

    /** Without a drawing there is no name for its on state, which is then Yes, as MuPDF takes it when it draws the button. */
    @Test
    fun aButtonThatIsOnWithoutADrawingIsOn() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("form.pdf", pdfOf(checkbox("/V /Yes /AS /Yes")))).use { session ->
            assertThat(session.isOn()).containsExactly(FIRST, true)
            session.edit(DocumentEdit.ToggleField(PAGE, WidgetId(FIRST)))
            assertThat(session.isOn()).containsExactly(FIRST, false)
        }
    }

    /** As in a file of the Isartor suite, which would look the same on and off. */
    @Test
    fun aButtonWithOneDrawingForBothStatesGetsOneForEach() = runTest {
        val saved = savedAfter(pdfOf(checkbox("/AS /Off /AP << /N 5 0 R >>") + DRAWING)) { session ->
            session.edit(DocumentEdit.ToggleField(PAGE, WidgetId(FIRST)))
            assertThat(session.isOn()).containsExactly(FIRST, true)
        }
        assertThat(saved.fields().getValue("box")).containsMatch("/AP<</N<</Off \\d+ 0 R/Yes \\d+ 0 R>>")
    }

    private suspend fun DocumentSession.isOn(): Map<Int, Boolean> = formWidgets(PAGE).associate { it.id.value to it.isOn }

    private companion object {
        val PAGE = PageIndex(0)
        const val FIRST = 4
        const val SECOND = 5
        const val DRAWING = "<< /Type /XObject /Subtype /Form /BBox [0 0 20 20] /Length 0 >>\nstream\n\nendstream"

        fun button(state: String, place: String) =
            "<< /Type /Annot /Subtype /Widget /F 4 /Parent 6 0 R /P 3 0 R /Rect [$place] /AS /$state " +
                "/AP << /N << /$state 7 0 R /Off 7 0 R >> >> >>"

        val GROUP = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R 5 0 R] >>",
            button("a", "20 20 40 40"),
            button("b", "60 20 80 40"),
            "<< /FT /Btn /Ff 49152 /T (group) /V /b /Kids [4 0 R 5 0 R] >>",
            DRAWING,
        )

        fun checkbox(more: String) = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Btn /T (box) /F 4 /P 3 0 R /Rect [20 20 40 40] $more >>",
        )
    }
}
