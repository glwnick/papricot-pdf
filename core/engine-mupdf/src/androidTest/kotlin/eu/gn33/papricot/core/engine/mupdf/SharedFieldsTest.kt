// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * A form whose fields each list their one child twice, as qpdf's `shared-unnamed-field.pdf` does: a tree with two to the
 * power of its depth paths to its one signature field. MuPDF's own count of signatures walks each path, and took half a
 * minute to open that file; [SignatureFields] visits each field once.
 */
@RunWith(AndroidJUnit4::class)
class SharedFieldsTest {
    @Test
    fun aFieldReachedByManyPathsOpensQuicklyAndCountsOnce() = runTest {
        val took = measureTime {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("shared.pdf", sharedFields())).use { session ->
                assertThat(session.info.signatureCount).isEqualTo(1)
            }
        }
        assertThat(took).isLessThan(QUICK)
    }

    private companion object {
        /** Two to the 26th paths: minutes for a walk along every one. */
        const val DEPTH = 26
        val QUICK = 2.seconds

        /**
         * A page with a signature widget, under [DEPTH] fields that each list the next twice. Without a cross-reference
         * table, which MuPDF builds again.
         */
        fun sharedFields(): ByteArray {
            val first = 5
            val widget = first + DEPTH
            val pdf = StringBuilder()
            pdf.append("%PDF-1.7\n")
            pdf.append("1 0 obj << /Type /Catalog /Pages 2 0 R /AcroForm 4 0 R >> endobj\n")
            pdf.append("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
            pdf.append("3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [$widget 0 R] >> endobj\n")
            pdf.append("4 0 obj << /Fields [$first 0 R] >> endobj\n")
            for (number in first until widget) {
                val type = if (number == first) "/FT /Sig /T (Signature)" else ""
                pdf.append("$number 0 obj << $type /Kids [${number + 1} 0 R ${number + 1} 0 R] >> endobj\n")
            }
            pdf.append(
                "$widget 0 obj << /Type /Annot /Subtype /Widget /Parent ${widget - 1} 0 R /P 3 0 R /Rect [20 20 120 60] >> endobj\n",
            )
            pdf.append("trailer << /Root 1 0 R >>\n%%EOF\n")
            return pdf.toString().encodeToByteArray()
        }
    }
}
