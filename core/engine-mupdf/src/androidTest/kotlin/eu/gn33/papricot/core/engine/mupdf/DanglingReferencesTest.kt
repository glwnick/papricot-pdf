// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Annotations of another app that refer to appearances the file does not have, which mean nothing, keep meaning nothing
 * once the app added an annotation and saved: MuPDF numbers new objects at the end of the file's table, where those
 * references point (docs/adr/0047-interoperability.md). Seen in the corpus's `pdfium/launch_action.pdf`, whose link
 * Poppler then drew with the added square's appearance, over the whole page; MuPDF draws no links, so the test reads
 * what the saved file says.
 */
@RunWith(AndroidJUnit4::class)
class DanglingReferencesTest {
    @Test
    fun linksWithMissingAppearancesKeepThemMissingAfterASquareIsAddedAndSaved() = runTest {
        val saved = File.createTempFile("dangling-", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("dangling.pdf", danglingLinks())).use { session ->
                assertThat(redPixels(session)).isEmpty()
                session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
                val access = RandomAccessFile(saved, "rw")
                // The session owns the file it saved into, and closes it.
                val _ = session.save(FileDescriptorFile(saved.name, access.fd, access))
            }
            MuPdfDocumentEngine().openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
                val red = redPixels(session)
                assertThat(red).isNotEmpty()
                for ((x, y) in red) assertWithMessage("red at ($x, $y)").that(SQUARE_PIXELS.contains(x, y)).isTrue()
            }
            val document = PDFDocument.openDocument(saved.absolutePath) as PDFDocument
            try {
                val annots = document.findPage(0).get("Annots")
                val looks = (0 until annots.size()).mapNotNull { index ->
                    annots.get(index).takeIf { it.get("Subtype").asName() == "Link" }?.get("AP")?.get("N")
                }
                assertThat(looks).hasSize(LINKS)
                // An appearance is a stream: anything else is none. MuPDF tells a stream by its reference.
                for (look in looks) assertWithMessage("a link's appearance, $look").that(look.isStream).isFalse()
            } finally {
                document.destroy()
            }
        } finally {
            saved.delete()
        }
    }

    /** The numbers kept free are objects that were never written, which MuPDF looks for in the file once an edit is made again. */
    @Test
    fun anEditTakenBackAndMadeAgainIsSaved() = runTest {
        val saved = File.createTempFile("dangling-", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("dangling.pdf", danglingLinks())).use { session ->
                val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
                repeat(2) {
                    val _ = session.undo()
                    val _ = session.redo()
                }
                val access = RandomAccessFile(saved, "rw")
                val _ = session.save(FileDescriptorFile(saved.name, access.fd, access))
                assertThat(redPixels(session)).isNotEmpty()
            }
            MuPdfDocumentEngine().openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
                assertThat(session.info.repaired).isFalse()
                assertThat(redPixels(session)).isNotEmpty()
            }
        } finally {
            val _ = saved.delete()
        }
    }

    /**
     * Only objects a reader reaches are read: one nothing refers to, whose place in the table is wrong, would make MuPDF
     * repair the whole file in the middle of the first edit.
     */
    @Test
    fun objectsNothingReachesAreNotReadAtTheFirstEdit() {
        MuPdfDocumentEngine.loadNativeLibrary()
        val document = PDFDocument.openDocument(unreachableBrokenObject(), "application/pdf") as PDFDocument
        try {
            val count = document.countObjects()
            document.enableJournal()
            document.beginOperation("Reserve")
            DanglingReferences(document).reserve()
            document.endOperation()

            assertThat(document.wasRepaired()).isFalse()
            assertThat(document.countObjects()).isEqualTo(count)
        } finally {
            document.destroy()
        }
    }

    /**
     * Written in full, every object of the file is read, also those nothing refers to; if MuPDF repaired the file over such a one
     * then, it would lose every edit and write the document as it was. Seen in the corpus's `pdfium/bug_757705.pdf`.
     */
    @Test
    fun editsSurviveABrokenObjectNothingReachesWhenWrittenInFull() = runTest {
        val saved = File.createTempFile("broken-", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(ByteArraySource("broken.pdf", unreachableBrokenObject())).use { session ->
                val outline = DocumentEdit.OutlineEntry("Added", PAGE)
                val _ = session.edit(DocumentEdit.AddOutlineEntries("Notes", listOf(outline)))
                val _ = session.edit(DocumentEdit.InsertBlankPage(before = 1, PageSize(100f, 100f)))
                val _ = session.edit(DocumentEdit.InsertBlankPage(before = 1, PageSize(100f, 100f)))
                val _ = session.edit(DocumentEdit.DeletePages(listOf(PageIndex(1))))
                val access = RandomAccessFile(saved, "rw")
                assertThat(session.save(FileDescriptorFile(saved.name, access.fd, access)).incremental).isFalse()
                assertThat(session.outline()).hasSize(1)
            }
            MuPdfDocumentEngine().openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
                assertThat(session.outline()).hasSize(1)
                assertThat(session.info.pageCount).isEqualTo(2)
            }
        } finally {
            val _ = saved.delete()
        }
    }

    /** Where the page shows red, as (x, y) in pixels from its top left. */
    private suspend fun redPixels(session: DocumentSession): List<Pair<Int, Int>> =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { rendered ->
            val bytes = rendered.bytes()
            (0 until rendered.width * rendered.height).mapNotNull { pixel ->
                val index = pixel * CHANNELS
                val (red, green, blue) = (0..2).map { bytes[index + it].toInt() and BYTE }
                (pixel % rendered.width to pixel / rendered.width).takeIf { red > BRIGHT && green < DARK && blue < DARK }
            }
        }

    private companion object {
        val PAGE = PageIndex(0)
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(4f, 4f, 20f, 20f), color = 0xFF0000, borderWidth = 1f)

        /** The square's pixels, and a pixel around them for anti-aliasing. */
        val SQUARE_PIXELS = android.graphics.Rect(3, 3, 21, 21)
        const val CHANNELS = 4
        const val BYTE = 0xFF
        const val BRIGHT = 200
        const val DARK = 60

        /** Links over the whole page, as many as the objects an edit may add. */
        const val LINKS = 7
        const val FIRST_MISSING = 5 + LINKS

        /** A blank page whose file also holds object 5, which nothing refers to, listed in its table at a wrong place. */
        fun unreachableBrokenObject(): ByteArray = pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R >>",
                "<< /Length 0 >> stream\n\nendstream",
                "<< /Unused 99 0 R >>",
            ),
            misplaced = 5,
        )

        /**
         * A blank 200-point page, with a correct cross-reference table, whose links cover it and each give as their
         * appearance an object the file does not have: the numbers just past its last object.
         */
        fun danglingLinks(): ByteArray {
            val links = (0 until LINKS).map { 5 + it }
            val objects = listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R " +
                    "/Annots [${links.joinToString(" ") { "$it 0 R" }}] >>",
                "<< /Length 0 >> stream\n\nendstream",
            ) + links.mapIndexed { index, _ ->
                "<< /Type /Annot /Subtype /Link /Rect [1 1 199 199] /F 4 /AP << /N ${FIRST_MISSING + index} 0 R >> >>"
            }
            return pdfOf(objects)
        }
    }
}
