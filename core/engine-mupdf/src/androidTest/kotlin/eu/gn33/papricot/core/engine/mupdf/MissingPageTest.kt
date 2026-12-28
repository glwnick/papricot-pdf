// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.RandomAccessFile

/**
 * A document whose page tree promises more pages than it holds, as some files in the corpus do (for example
 * pdfium/named_dests_old_style.pdf): MuPDF counts the promised pages and fails to load the missing ones. A missing
 * page is damage in the file, not a mistake of the caller, so it must never surface as an argument error, which the
 * viewer treats as a bug.
 */
@RunWith(AndroidJUnit4::class)
class MissingPageTest {
    @get:Rule
    val folder = TemporaryFolder()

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

    /** Written in full, the page tree would no longer list it, and what a better reader finds in it would be gone. */
    @Test
    fun aPageThatCannotBeReadKeepsTheDocumentFromBeingWrittenAnew() = runTest {
        keepsItsPages(BROKEN_PAGE)
        // The same page further down in the tree.
        keepsItsPages(BROKEN_PAGE.replaced("/Kids [3 0 R 4 0 R]", "/Kids [3 0 R 5 0 R]").replaced("trailer", "$DEEPER trailer"))
    }

    private fun ByteArray.replaced(old: String, new: String) = decodeToString().replace(old, new).encodeToByteArray()

    private suspend fun keepsItsPages(document: ByteArray) {
        MuPdfDocumentEngine().openOrFail(ByteArraySource("broken-page.pdf", document)).use { session ->
            val broken = PageIndex(1)
            val whole = RenderRequest.wholePage(broken, session.pageSize(broken), 1f)
            session.render(whole).close()
            val note = AnnotationContent(AnnotationKind.Square, Rect(20f, 20f, 60f, 60f), color = 0)
            val _ = session.edit(DocumentEdit.AddAnnotation(PageIndex(0), note))
            assertThat(session.editState().savesInFull).isTrue()

            assertThrowsSuspending<DocumentDamagedException> { session.save(emptyFile()) }
            assertThrowsSuspending<DocumentDamagedException> { session.startCompressing(emptyFile()) }
            assertThrowsSuspending<DocumentDamagedException> { session.protect(Protection.None, emptyFile(), owner = null) }
            // The open document still has both, and its edit.
            session.render(whole).close()
            assertThat(session.annotations(PageIndex(0))).hasSize(1)
            assertThat(session.editState().hasUnsavedChanges).isTrue()
        }
    }

    private fun emptyFile(): FileDescriptorFile {
        val access = RandomAccessFile(folder.newFile(), "rw")
        return FileDescriptorFile("written.pdf", access.fd, access)
    }

    private companion object {
        /** Two pages, the second with its content written into it, which no object may be (as pdfium/pixel/direct_content_stream.pdf). */
        val BROKEN_PAGE = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >> endobj
            4 0 obj << /Type /Page /Contents << /Length 9 >>
            stream
            0 0 9 9 re f
            endstream
            /Parent 2 0 R /MediaBox [0 0 200 300] >> endobj
            trailer << /Root 1 0 R >>
            %%EOF
        """.trimIndent().encodeToByteArray()

        const val DEEPER = "5 0 obj << /Type /Pages /Parent 2 0 R /Kids [4 0 R] /Count 1 >> endobj"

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
