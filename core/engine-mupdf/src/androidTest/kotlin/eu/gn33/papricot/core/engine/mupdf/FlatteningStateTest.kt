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
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A page whose content changes the graphics state outside any `q`, as many writers turn the page upside down with a `cm`
 * before drawing it: the state left after that content is not how the page starts, though its `q` and `Q` balance, so
 * annotations flattened after it would be drawn mirrored or in its colors (docs/adr/0046-outline-stamps-flattening.md).
 */
@RunWith(AndroidJUnit4::class)
class FlatteningStateTest {
    @Test
    fun annotationsAreFlattenedWhereTheyWereAfterContentThatLeftTheStateChanged() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("flipped.pdf", flippedPage())).use { session ->
            val before = redPixels(session)
            assertThat(before).isNotEmpty()

            session.edit(DocumentEdit.FlattenAllAnnotations)

            assertThat(session.annotations(PAGE)).isEmpty()
            val after = redPixels(session)
            assertThat(after.size.toFloat()).isWithin(before.size * SHARE).of(before.size.toFloat())
            assertThat(after.minOf { it.second }).isWithin(PIXELS).of(before.minOf { it.second })
            assertThat(after.maxOf { it.second }).isWithin(PIXELS).of(before.maxOf { it.second })
        }
    }

    /** MuPDF draws such a stamp on screen, as "DRAFT" or with its name, but did not write that into a file. */
    @Test
    fun aStampWithoutALookOrAStandardNameIsFlattenedAsShown() = runTest {
        for (name in listOf("", "/Name /Paid")) {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("stamp.pdf", stampedPage(name))).use { session ->
                val before = redPixels(session)
                assertThat(before).isNotEmpty()
                session.edit(DocumentEdit.FlattenAllAnnotations)
                assertThat(session.annotations(PAGE)).isEmpty()
                assertThat(redPixels(session)).isEqualTo(before)
            }
        }
    }

    /** Where the page shows red, as (x, y) in pixels from its top left. */
    private suspend fun redPixels(session: DocumentSession): List<Pair<Int, Int>> =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { rendered ->
            val bytes = rendered.bytes()
            buildList {
                for (y in 0 until rendered.height) {
                    for (x in 0 until rendered.width) {
                        val index = (y * rendered.width + x) * CHANNELS
                        val red = bytes[index].toInt() and BYTE
                        val green = bytes[index + 1].toInt() and BYTE
                        val blue = bytes[index + 2].toInt() and BYTE
                        if (red > BRIGHT && green < DARK && blue < DARK) add(x to y)
                    }
                }
            }
        }

    private companion object {
        val PAGE = PageIndex(0)
        const val CHANNELS = 4
        const val BYTE = 0xFF
        const val BRIGHT = 200
        const val DARK = 60
        const val SHARE = 0.05f
        const val PIXELS = 2

        /** A 200-point page with a red stamp without an appearance stream, called [name]. */
        fun stampedPage(name: String): ByteArray = buildString {
            append("%PDF-1.7\n")
            append("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
            append("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
            append("3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] >> endobj\n")
            append("4 0 obj << /Type /Annot /Subtype /Stamp $name /Rect [10 100 190 160] /C [1 0 0] >> endobj\n")
            append("trailer << /Root 1 0 R >>\n%%EOF\n")
        }.encodeToByteArray()

        /**
         * A 200-point page whose content turns it upside down outside any `q` and paints blue, with a red square near its
         * top, without an appearance stream (MuPDF draws one), and a red ink line near its top with one.
         */
        fun flippedPage(): ByteArray {
            val content = "1 0 0 -1 0 200 cm 0 0 1 rg 10 10 30 30 re f\n"
            val look = "1 0 0 RG 4 w 0 0 m 40 0 l S\n"
            val pdf = StringBuilder()
            pdf.append("%PDF-1.7\n")
            pdf.append("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
            pdf.append("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
            pdf.append("3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Annots [5 0 R 6 0 R] >> endobj\n")
            pdf.append("4 0 obj << /Length ${content.length} >> stream\n${content}endstream endobj\n")
            pdf.append("5 0 obj << /Type /Annot /Subtype /Square /Rect [120 150 180 190] /C [1 0 0] /IC [1 0 0] >> endobj\n")
            pdf.append(
                "6 0 obj << /Type /Annot /Subtype /Ink /Rect [50 160 100 180] /C [1 0 0] /InkList [[52 170 92 170]] " +
                    "/AP << /N 7 0 R >> >> endobj\n",
            )
            pdf.append("7 0 obj << /Type /XObject /Subtype /Form /BBox [-2 -2 42 2] /Matrix [1 0 0 1 0 0] ")
            pdf.append("/Length ${look.length} >> stream\n")
            pdf.append("${look}endstream endobj\n")
            pdf.append("trailer << /Root 1 0 R >>\n%%EOF\n")
            return pdf.toString().encodeToByteArray()
        }
    }
}
