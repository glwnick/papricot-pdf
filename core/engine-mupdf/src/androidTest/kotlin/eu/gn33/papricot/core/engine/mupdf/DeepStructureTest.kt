// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A tagged page whose element has a chain of parents far deeper than any real structure tree, as a hostile file can have.
 * Neither the check of the elements' names ([StructureNames]) nor MuPDF, which nests the page's text as deep as its
 * structure, may run out of stack on it, which would end the engine's process: such a page is read without its structure.
 */
@RunWith(AndroidJUnit4::class)
class DeepStructureTest {
    @Test
    fun aDeepChainOfParentsIsReadWithoutRunningOutOfStack() = runTest {
        for (depth in listOf(StructureNames.MAX_ELEMENT_DEPTH, DEEP)) {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("deep.pdf", deepStructure(depth))).use { session ->
                assertThat(session.textLayout(PageIndex(0)).text.trim()).isEqualTo("Deep")
            }
        }
    }

    private companion object {
        /** Far deeper than MuPDF's text can nest. */
        const val DEEP = 50_000

        /**
         * A page with one element, [depth] elements from the root, the root itself included. Without a cross-reference table,
         * which MuPDF builds again.
         */
        fun deepStructure(depth: Int): ByteArray {
            // The element on the page, those above it, then the root.
            val elements = depth - 1
            val content = "/P << /MCID 0 >> BDC BT /F1 12 Tf 20 100 Td (Deep) Tj ET EMC"
            val first = 6
            val pdf = StringBuilder()
            pdf.append("%PDF-1.7\n")
            pdf.append("1 0 obj << /Type /Catalog /Pages 2 0 R /StructTreeRoot 5 0 R /MarkInfo << /Marked true >> >> endobj\n")
            pdf.append("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
            pdf.append(
                "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /StructParents 0 /Contents 4 0 R " +
                    "/Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >> endobj\n",
            )
            pdf.append("4 0 obj << /Length ${content.length} >> stream\n$content\nendstream endobj\n")
            val top = first + elements - 1
            pdf.append("5 0 obj << /Type /StructTreeRoot /K $top 0 R /ParentTree << /Nums [0 [$first 0 R]] >> >> endobj\n")
            pdf.append("$first 0 obj << /Type /StructElem /S /P /P ${first + 1} 0 R /Pg 3 0 R /K 0 >> endobj\n")
            for (number in first + 1 until top) {
                pdf.append("$number 0 obj << /Type /StructElem /S /Div /P ${number + 1} 0 R >> endobj\n")
            }
            pdf.append("$top 0 obj << /Type /StructElem /S /Document /P 5 0 R >> endobj\n")
            pdf.append("trailer << /Root 1 0 R >>\n%%EOF\n")
            return pdf.toString().encodeToByteArray()
        }
    }
}
