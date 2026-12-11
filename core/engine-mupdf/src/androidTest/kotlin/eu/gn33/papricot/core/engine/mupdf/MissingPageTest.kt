// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document whose page tree promises more pages than it holds, as some files in the corpus do (for example
 * pdfium/named_dests_old_style.pdf): MuPDF counts the promised pages and fails to load the missing ones. A missing
 * page is damage in the file, not a mistake of the caller, so it must never surface as an argument error, which the
 * viewer treats as a bug.
 */
@RunWith(AndroidJUnit4::class)
class MissingPageTest {
    @Test
    fun aPageThePageTreeOnlyPromisesIsDamaged() = runTest {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("promises-two.pdf", PROMISES_TWO_PAGES)).use { session ->
            assertThat(session.info.pageCount).isEqualTo(2)
            val missing = PageIndex(1)

            assertThat(session.pageSizes(PageIndex(0), 2)).containsExactly(PageSize(200f, 300f), null).inOrder()
            assertThat(assertThrowsSuspending<DocumentDamagedException> { session.pageSize(missing) }.page).isEqualTo(missing)
            assertThrowsSuspending<DocumentDamagedException> {
                session.render(RenderRequest.wholePage(missing, PageSize(200f, 300f), 1f)).close()
            }
            assertThrowsSuspending<DocumentDamagedException> { session.text(missing) }
            // The page that exists is unaffected.
            session.render(RenderRequest.wholePage(PageIndex(0), PageSize(200f, 300f), 1f)).close()
        }
    }

    private companion object {
        /** One page object, but a page tree that counts two; MuPDF repairs the missing cross-reference table. */
        val PROMISES_TWO_PAGES = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R] /Count 2 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >> endobj
            trailer << /Root 1 0 R >>
            %%EOF
        """.trimIndent().encodeToByteArray()
    }
}
