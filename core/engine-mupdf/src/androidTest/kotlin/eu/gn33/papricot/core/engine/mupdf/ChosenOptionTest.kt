// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Which option a combo box had chosen (`/I`), which pdf.js shows rather than the value, goes with the value it was for,
 * from the field and from its widget, where some files keep it (docs/adr/0055-saving-filled-forms.md).
 */
@RunWith(AndroidJUnit4::class)
class ChosenOptionTest {
    @Test
    fun anotherValueForgetsWhichOptionWasChosen() = runTest {
        for (edit in listOf(DocumentEdit.FillField(PageIndex(0), WidgetId(4), "over"), DocumentEdit.ResetForm)) {
            val saved = savedAfter(pdfOf(FORM)) { it.edit(edit) }
            assertThat(saved.fields().getValue("age")).doesNotContain("/I[")
            assertThat(saved.pages()).doesNotContain("/I[")
        }
    }

    private companion object {
        val FORM = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [5 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /F 4 /Parent 5 0 R /P 3 0 R /Rect [20 20 120 40] /I [0] >>",
            "<< /FT /Ch /Ff 131072 /T (age) /V (under) /I [0] /Opt [(under) (over)] /DA (/Helv 9 Tf 0 g) /Kids [4 0 R] >>",
        )
    }
}
