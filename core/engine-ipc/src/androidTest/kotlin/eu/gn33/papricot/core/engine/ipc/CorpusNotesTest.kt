// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * A note written by another app, in a corpus file (tools/corpus), reads with its author, text, color, icon and date,
 * and can be answered and given a status, which read back from the saved file as its thread (docs/adr/0043-notes.md).
 */
@RunWith(AndroidJUnit4::class)
class CorpusNotesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = RemoteDocumentEngine(context)
    private val saved = File(context.cacheDir, "corpus-notes.pdf")

    @After
    fun cleanUp() {
        engine.close()
        val _ = saved.delete()
    }

    @Test
    fun aNoteFromAnotherAppReadsAndTakesAThread() = runTest {
        val file = File("/data/local/tmp/papricot-corpus", NOTED)
        if (!file.canRead()) fail("No $file; run tools/corpus/push.sh first")
        val note = engine.openOrFail(ByteArraySource(file.name, file.readBytes())).use { session ->
            // The file's note and the copy qpdf made of it, each with its own window.
            val notes = notesOf(session.annotations(PAGE))
            assertThat(notes).hasSize(2)
            for (note in notes) {
                assertThat(note.created).isEqualTo(Instant.parse("2018-12-31T23:54:55Z"))
                with(note.content) {
                    assertThat(author).isEqualTo("Jay Berkenbilt")
                    assertThat(text).isEqualTo("Salad")
                    assertThat(color).isEqualTo(YELLOW)
                    assertThat(icon).isEqualTo(NoteIcon.Comment)
                    assertThat(inReplyTo).isNull()
                    assertThat(state).isNull()
                }
            }
            val note = notes.first()
            for (answer in listOf(reply(note, "Fresh, please", null), reply(note, "Accepted set by Ana", NoteState.Accepted))) {
                val _ = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, answer)).added)
            }
            val descriptor = ParcelFileDescriptor.open(
                saved,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
            // The session owns the file it saved into, and closes it.
            val _ = session.save(FileDescriptorFile(saved.name, descriptor.fileDescriptor, descriptor))
            note
        }

        engine.openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
            val notes = notesOf(session.annotations(PAGE))
            val again = notes.first { it.content.inReplyTo == null }
            assertThat(notes.count { it.content.inReplyTo == null }).isEqualTo(2)
            assertThat(again.content).isEqualTo(note.content)
            assertThat(again.created).isEqualTo(note.created)
            val (reply, status) = notes.filter { it.content.inReplyTo == again.id }.partition { it.content.state == null }
            assertThat(reply.single().content.text).isEqualTo("Fresh, please")
            assertThat(reply.single().content.icon).isEqualTo(NoteIcon.Comment)
            assertThat(status.single().content.state).isEqualTo(NoteState.Accepted)
        }
    }

    private fun notesOf(annotations: List<Annotation>) = annotations.filter { it.content.kind == AnnotationKind.Text }

    /** A reply to [note] in its look, as the app writes one. */
    private fun reply(note: Annotation, text: String, state: NoteState?) = note.content.copy(
        text = text,
        author = "Ana",
        inReplyTo = note.id,
        state = state,
    )

    private companion object {
        /** One page with two notes, made in another app (qpdf's tests). */
        const val NOTED = "qpdf/qpdf/test80a1.pdf"
        val PAGE = PageIndex(0)
        const val YELLOW = 0xFFFF00
    }
}
