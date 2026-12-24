// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Bookmarks go into the contents of a file whose outline is written in its catalog rather than as an object of its own
 * (docs/adr/0046-outline-stamps-flattening.md), which PDF does not allow but readers read: finding what is there already
 * changes nothing, as it runs outside the edit's operation, where MuPDF's journal takes no change.
 */
@RunWith(AndroidJUnit4::class)
class DirectOutlineTest {
    @Test
    fun entriesGoIntoAnOutlineWrittenInTheCatalogAfterAnEarlierEdit() = runTest {
        val saved = File.createTempFile("direct-outline-", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("direct-outline.pdf", directOutline())).use { session ->
                assertThat(session.outline().map { it.title }).containsExactly(CHAPTER)
                // The journal is on from the first edit.
                session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
                val result = session.edit(DocumentEdit.AddOutlineEntries(HEADING, listOf(DocumentEdit.OutlineEntry(ENTRY, PAGE))))
                assertThat(result.outlineChanged).isTrue()
                assertThat(session.outline().map { it.title }).containsExactly(CHAPTER, HEADING).inOrder()
                // Adding the same entry again finds it there.
                val again = session.edit(DocumentEdit.AddOutlineEntries(HEADING, listOf(DocumentEdit.OutlineEntry(ENTRY, PAGE))))
                assertThat(again.changedAnything).isFalse()

                val access = RandomAccessFile(saved, "rw")
                // The session owns the file it saved into, and closes it.
                val _ = session.save(FileDescriptorFile(saved.name, access.fd, access))
            }
            MuPdfDocumentEngine().openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
                val outline = session.outline()
                assertThat(outline.map { it.title }).containsExactly(CHAPTER, HEADING).inOrder()
                assertThat(outline.last().children.map { it.title }).containsExactly(ENTRY)
            }
        } finally {
            saved.delete()
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(4f, 4f, 20f, 20f), color = 0xFF0000, borderWidth = 1f)
        const val CHAPTER = "Chapter"
        const val HEADING = "Bookmarks"
        const val ENTRY = "Page 1"

        /** A blank page, and an outline of one entry written in the catalog itself. */
        fun directOutline(): ByteArray = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /Outlines << /Type /Outlines /First 5 0 R /Last 5 0 R /Count 1 >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R >>",
                "<< /Length 0 >> stream\n\nendstream",
                "<< /Title ($CHAPTER) /Dest [3 0 R /XYZ null 200 null] >>",
            ),
        )
    }
}
