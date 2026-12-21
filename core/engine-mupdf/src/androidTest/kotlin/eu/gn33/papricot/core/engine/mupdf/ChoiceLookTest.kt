// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * How the pages show what is chosen in combo and list boxes (docs/adr/0051-choices-and-dates.md): a combo box the text of
 * its choice, a list box its chosen rows marked, scrolled to the first of them.
 */
@RunWith(AndroidJUnit4::class)
class ChoiceLookTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun aComboBoxShowsTheTextOfItsChoiceAndKeepsItsValue() = runTest {
        savedAfter(DocumentEdit.FillField(PAGE, FormsDocument.COUNTRY.id, "il")) { widget ->
            assertThat(widget.get("V").asString()).isEqualTo("il")
            assertThat(appearanceOf(widget)).contains("(Israel) Tj")
        }
        // Text typed into an editable one shows as it is.
        savedAfter(DocumentEdit.FillField(PAGE, FormsDocument.COUNTRY.id, "Portugal")) { widget ->
            assertThat(widget.get("V").asString()).isEqualTo("Portugal")
            assertThat(appearanceOf(widget)).contains("(Portugal) Tj")
        }
    }

    @Test
    fun theChosenRowsOfAListAreMarked() = runTest {
        withForm { session ->
            val list = FormsDocument.TOPPINGS.bounds
            session.edit(DocumentEdit.ChooseOptions(PAGE, FormsDocument.TOPPINGS.id, listOf("Cheese")))
            val (top, bottom) = markedHalves(session, list)
            assertWithMessage("Marked share of the top row's half").that(top).isGreaterThan(MIN_MARKED)
            assertWithMessage("Marked share of the bottom row's half").that(bottom).isLessThan(NOT_MARKED)
            session.edit(DocumentEdit.ChooseOptions(PAGE, FormsDocument.TOPPINGS.id, listOf("Cheese", "Olives")))
            assertThat(markedHalves(session, list).second).isGreaterThan(MIN_MARKED)
            session.edit(DocumentEdit.ChooseOptions(PAGE, FormsDocument.TOPPINGS.id, emptyList()))
            assertThat(markedHalves(session, list).toList().max()).isLessThan(NOT_MARKED)
        }
    }

    @Test
    fun aChoiceBelowTheRowsShownScrollsTheListToIt() = runTest {
        savedAfter(DocumentEdit.ChooseOptions(PAGE, FormsDocument.TOPPINGS.id, listOf("Basil", "Onions"))) { widget ->
            val values = widget.get("V")
            assertThat((0 until values.size()).map { values.get(it).asString() }).containsExactly("Basil", "Onions").inOrder()
            val indices = widget.get("I")
            assertThat((0 until indices.size()).map { indices.get(it).asInteger() }).containsExactly(2, 4).inOrder()
            // Two rows show: the first chosen at the top.
            assertThat(widget.get("TI").asInteger()).isEqualTo(2)
            val shown = appearanceOf(widget)
            assertWithMessage(shown).that(shown).contains("(Basil)")
            assertWithMessage(shown).that(shown).doesNotContain("(Cheese)")
            assertWithMessage(shown).that(shown).contains(MARKED_RGB)
        }
    }

    /**
     * Runs [check] on the dictionary of the widget [edit] changed, in the document the engine saved after it, as another
     * reader opens it.
     */
    private suspend fun savedAfter(edit: DocumentEdit.FieldEdit, check: (PDFObject) -> Unit) {
        val saved = File.createTempFile("choice-", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            withForm { session ->
                session.edit(edit)
                val access = RandomAccessFile(saved, "rw")
                // The session owns the file it saved into, and closes it.
                val _ = session.save(FileDescriptorFile(saved.name, access.fd, access))
            }
            val document = PDFDocument.openDocument(saved.absolutePath) as PDFDocument
            try {
                val annots = document.findPage(PAGE.value).get("Annots")
                val widget = (0 until annots.size()).map(annots::get).single { it.asIndirect() == edit.widget.value }
                check(widget)
            } finally {
                document.destroy()
            }
        } finally {
            saved.delete()
        }
    }

    private fun appearanceOf(widget: PDFObject): String = String(widget.get("AP").get("N").readStream(), Charsets.ISO_8859_1)

    private suspend fun withForm(block: suspend (DocumentSession) -> Unit) =
        MuPdfDocumentEngine().openOrFail(context.assetSource(FormsDocument.ASSET)).use { block(it) }

    /** The shares of the upper and lower half of [bounds], inside the border, drawn in the chosen rows' color. */
    private suspend fun markedHalves(session: DocumentSession, bounds: Rect): Pair<Float, Float> =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = ZOOM)).use { rendered ->
            val bytes = rendered.bytes()
            val left = ((bounds.left + INSET) * ZOOM).toInt()
            val right = ((bounds.right - INSET) * ZOOM).toInt()
            val top = ((bounds.top + INSET) * ZOOM).toInt()
            val bottom = ((bounds.bottom - INSET) * ZOOM).toInt()
            val middle = (top + bottom) / 2
            val columns = left until right
            share(bytes, rendered.width, columns, top until middle) to share(bytes, rendered.width, columns, middle until bottom)
        }

    /** The share of the pixels in [columns] and [rows] of an image [width] wide drawn in the chosen rows' color. */
    private fun share(bytes: ByteArray, width: Int, columns: IntRange, rows: IntRange): Float {
        val pixels = rows.flatMap { y -> columns.map { x -> (y * width + x) * CHANNELS } }
        return pixels.count { isMarked(bytes, it) }.toFloat() / pixels.size
    }

    private fun isMarked(bytes: ByteArray, index: Int): Boolean = (0 until 3).all { channel ->
        val expected = MARKED shr ((2 - channel) * BITS) and BYTE
        abs((bytes[index + channel].toInt() and BYTE) - expected) <= TOLERANCE
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val ZOOM = 2f

        /** Inside the border and its padding, in points. */
        const val INSET = 3f

        /** Acrobat's color for chosen rows, 0.6 0.757 0.855. */
        const val MARKED = 0x99C1DA
        const val MARKED_RGB = "0.600006 0.756866 0.854904 rg"
        const val MIN_MARKED = 0.4f
        const val NOT_MARKED = 0.05f
        const val CHANNELS = 4
        const val BITS = 8
        const val BYTE = 0xFF
        const val TOLERANCE = 12
    }
}
