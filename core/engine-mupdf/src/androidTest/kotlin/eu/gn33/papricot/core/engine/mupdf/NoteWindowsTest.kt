// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * What other readers find of a note in the saved file (docs/adr/0043-notes.md): a pop-up window beside the note, on the
 * side of the page with room for it, and none for a reply or a status, which is hidden.
 */
@RunWith(AndroidJUnit4::class)
class NoteWindowsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val saved = File.createTempFile("notes-", ".pdf", instrumentation.targetContext.cacheDir)

    @After
    fun deleteSaved() {
        val _ = saved.delete()
    }

    @Test
    fun aNoteHasAWindowBesideItAndItsRepliesHaveNone() = runTest {
        MuPdfDocumentEngine().openOrFail(instrumentation.context.assetSource(SmokeDocument.ASSET)).use { session ->
            val left = AnnotationContent(kind = AnnotationKind.Text, bounds = LEFT_NOTE, text = "Left")
            val right = left.copy(bounds = RIGHT_NOTE, text = "Right")
            val leftId = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, left)).added)
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, right))
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, left.copy(text = "Reply", inReplyTo = leftId)))
            val status = left.copy(text = "Accepted", inReplyTo = leftId, state = NoteState.Accepted)
            val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, status))
            val access = RandomAccessFile(saved, "rw")
            val _ = session.save(FileDescriptorFile(saved.name, access.fd, access))
        }

        withSavedPage { page, notes ->
            val leftNote = notes[0]
            val rightNote = notes[1]
            val (reply, accepted) = notes.drop(2)
            val width = page.bounds.x1 - page.bounds.x0
            val leftWindow = leftNote.popup
            assertThat(leftWindow.x0).isAtLeast(LEFT_NOTE.right)
            assertThat(leftWindow.y0).isWithin(TOLERANCE).of(LEFT_NOTE.top)
            val rightWindow = rightNote.popup
            assertThat(rightWindow.x1).isAtMost(RIGHT_NOTE.left)
            assertThat(rightWindow.x0).isAtLeast(0f)
            assertThat(rightWindow.x1).isAtMost(width)
            for (answer in listOf(reply, accepted)) assertThat(answer.hasPopupObject()).isFalse()
            assertThat(accepted.flags and PDFAnnotation.IS_HIDDEN).isNotEqualTo(0)
            assertThat(reply.flags and PDFAnnotation.IS_HIDDEN).isEqualTo(0)
            // Windows only for the two notes: the ones MuPDF made for the replies are gone from the page.
            assertThat(page.windows()).isEqualTo(2)
            for (note in listOf(leftNote, rightNote)) assertThat(note.windowFlags()).isEqualTo(PDFAnnotation.IS_PRINT)
        }
    }

    /** Runs [check] with the saved page and its notes, in the order they were made. */
    private fun withSavedPage(check: (PDFPage, List<PDFAnnotation>) -> Unit) {
        val document = Document.openDocument(saved.absolutePath) as PDFDocument
        try {
            val page = document.loadPage(PAGE.value) as PDFPage
            try {
                check(page, page.annotations.filter { it.type == PDFAnnotation.TYPE_TEXT })
            } finally {
                page.destroy()
            }
        } finally {
            document.destroy()
        }
    }

    /** How many pop-up windows [this] page lists in `/Annots`, where MuPDF keeps them, not among its annotations. */
    private fun PDFPage.windows(): Int {
        val page = getObject()
        val annotations = page.get("Annots")
        try {
            return (0 until annotations.size()).count { index ->
                val entry = annotations.get(index)
                val subtype = entry.get("Subtype")
                try {
                    subtype.isName && subtype.asName() == "Popup"
                } finally {
                    subtype.destroy()
                    entry.destroy()
                }
            }
        } finally {
            annotations.destroy()
            page.destroy()
        }
    }

    private fun PDFAnnotation.windowFlags(): Int = getObject().using { note ->
        note.get("Popup").using { window -> window.get("F").using { it.asInteger() } }
    }

    private fun PDFAnnotation.hasPopupObject(): Boolean {
        val dictionary = getObject()
        try {
            return !dictionary.get("Popup").isNull
        } finally {
            dictionary.destroy()
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        val LEFT_NOTE = Rect(72f, 100f, 92f, 120f)
        val RIGHT_NOTE = Rect(500f, 300f, 520f, 320f)
        const val TOLERANCE = 0.01f
    }
}
